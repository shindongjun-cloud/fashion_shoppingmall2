package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.payment.PaymentReconciler;
import com.fashionshop.payment.PaymentService.Actor;
import com.fashionshop.payment.TossWebhookService;

/** 결제 대사(PM-34·78)와 토스 웹훅: 토스에 다시 물어 비교하고, 안전한 것만 정정하고, 돈 차이는 메모로 남겨요 */
class PaymentReconcileTest extends AdminOrderTestBase {

    @Autowired PaymentReconciler reconciler;
    @Autowired TossWebhookService webhooks;

    @BeforeEach
    void 가짜_토스_초기화() {
        toss.reset();
    }

    @Test
    void 같은_결제는_차이가_없고_토스에서_따로_취소되면_메모를_한_번만_남긴다() throws Exception {
        String orderNo = order(1, true);
        long pid = paymentId(orderNo);
        var r = reconciler.reconcile(pid, Actor.reconcile());
        assertThat(r.diff()).isNull();
        assertThat(jdbc.queryForObject("SELECT pg_status FROM payment WHERE payment_id = ?", String.class, pid)).isEqualTo("DONE");

        toss.setStatus(key(pid), "CANCELED", 0);   // 누가 토스 콘솔에서 취소함
        var d = reconciler.reconcile(pid, Actor.reconcile()).diff();
        assertThat(d).isNotNull();
        assertThat(d.kind()).isEqualTo("MISMATCH");
        assertThat(d.fresh()).isTrue();
        assertThat(d.note()).contains("CANCELED").contains("DONE");
        assertThat(jdbc.queryForObject("SELECT status FROM payment WHERE payment_id = ?", String.class, pid))
                .as("돈 차이는 자동으로 바꾸지 않아요").isEqualTo("PAYMENT_STATUS.DONE");
        assertThat(reconciler.reconcile(pid, Actor.reconcile()).diff().fresh()).as("같은 차이는 메모를 다시 쓰지 않아요").isFalse();
        assertThat(jdbc.queryForList("""
                SELECT m.status FROM order_admin_memo m JOIN orders o USING (order_id) WHERE o.order_no = ? AND m.memo_content LIKE '[대사]%'""",
                String.class, orderNo)).containsExactly("MEMO_STATUS.NEEDED");
    }

    @Test
    void 관리자_부분_취소_뒤에도_잔액이_맞으면_차이가_없다() throws Exception {
        String orderNo = order(2, true);
        long pid = paymentId(orderNo);
        // 토스 잔액이 우리 취소 가능 금액과 같게 (부분 취소 흉내)
        long cancelable = jdbc.queryForObject("SELECT cancelable_amount FROM payment WHERE payment_id = ?", Long.class, pid);
        toss.setStatus(key(pid), "DONE", cancelable);
        assertThat(reconciler.reconcile(pid, Actor.reconcile()).diff()).isNull();
        toss.setStatus(key(pid), "PARTIAL_CANCELED", cancelable - 1000);
        assertThat(reconciler.reconcile(pid, Actor.reconcile()).diff().note()).contains("잔액");
    }

    @Test
    void 확인_필요_결제는_대사가_토스_답으로_정정한다() throws Exception {
        String orderNo = order(1, false);
        String pg = unknownPayment(orderNo);
        long pid = jdbc.queryForObject("SELECT payment_id FROM payment WHERE pg_order_no = ?", Long.class, pg);
        var r = reconciler.reconcile(pid, Actor.reconcile());
        assertThat(r.fixed()).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM payment WHERE payment_id = ?", String.class, pid)).isEqualTo("PAYMENT_STATUS.DONE");
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_no = ?", String.class, orderNo)).isEqualTo("ORDER_STATUS.PAID");
        assertThat(jdbc.queryForList("""
                SELECT CONCAT(change_reason_type, '|', changed_by_type) FROM payment_status_history WHERE payment_id = ? ORDER BY history_seq DESC LIMIT 1""",
                String.class, pid)).containsExactly("PAYMENT_STATUS_REASON_TYPE.RECONCILE_FIX|PAYMENT_ACTOR_TYPE.RECONCILE");

        var rep = reconciler.runDaily();
        assertThat(rep.checked()).isGreaterThanOrEqualTo(1);
        assertThat(reconciler.last()).isSameAs(rep);
    }

    @Test
    void 웹훅은_기록하고_토스에_다시_물어_반영한다() throws Exception {
        String orderNo = order(1, false);
        String pg = unknownPayment(orderNo);
        long pid = jdbc.queryForObject("SELECT payment_id FROM payment WHERE pg_order_no = ?", Long.class, pg);
        String body = webhook("PAYMENT_STATUS_CHANGED", key(pid), "DONE", "카드 1234567812345678");
        var res = postRaw(body);
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.body()).contains("DONE");
        assertThat(jdbc.queryForObject("SELECT status FROM payment WHERE payment_id = ?", String.class, pid)).isEqualTo("PAYMENT_STATUS.DONE");
        var row = jdbc.queryForMap("SELECT status, payment_id, body_masked, process_attempt_count, delete_scheduled_at = created_at + INTERVAL 1 YEAR AS y FROM pg_webhook_event WHERE pg_payment_key = ?", key(pid));
        assertThat(row).containsEntry("status", "WEBHOOK_STATUS.DONE").containsEntry("process_attempt_count", 1);
        assertThat(((Number) row.get("payment_id")).longValue()).isEqualTo(pid);
        assertThat((String) row.get("body_masked")).doesNotContain("1234567812345678").contains("********");
        assertThat(jdbc.queryForList("SELECT change_reason_type FROM payment_status_history WHERE payment_id = ? ORDER BY history_seq DESC LIMIT 1", String.class, pid))
                .containsExactly("PAYMENT_STATUS_REASON_TYPE.PG_QUERY");

        assertThat(postRaw(body).body()).as("같은 알림은 1행만").contains("DUPLICATE");
        assertThat(postRaw(webhook("PAYMENT_STATUS_CHANGED", "pk-없는-" + UUID.randomUUID(), "DONE", "")).body()).contains("IGNORED");
        assertThat(postRaw("{\"eventType\":\"PAYOUT_STATUS_CHANGED\",\"data\":{}}").body()).contains("IGNORED_TYPE");
        assertThat(postRaw("이건 JSON이 아님").statusCode()).isEqualTo(400);
    }

    @Test
    void 토스가_응답하지_않으면_재시도하고_10번_넘으면_실패() throws Exception {
        String orderNo = order(1, true);
        long pid = paymentId(orderNo);
        toss.queryNoResponse.set(1);
        String k = key(pid);
        assertThat(postRaw(webhook("CANCEL_STATUS_CHANGED", k, "DONE", "")).body()).contains("RETRY_WAIT");
        var row = jdbc.queryForMap("SELECT webhook_event_id, status, process_attempt_count, next_retry_at > NOW(3) AS later FROM pg_webhook_event WHERE pg_payment_key = ?", k);
        assertThat(row).containsEntry("status", "WEBHOOK_STATUS.RETRY_WAIT").containsEntry("process_attempt_count", 1);
        long id = ((Number) row.get("webhook_event_id")).longValue();

        jdbc.update("UPDATE pg_webhook_event SET process_attempt_count = 9, next_retry_at = NOW(3) - INTERVAL 1 SECOND WHERE webhook_event_id = ?", id);
        toss.queryNoResponse.set(1);
        webhooks.processDue();
        assertThat(jdbc.queryForMap("SELECT status, process_attempt_count, last_error_message IS NOT NULL AS msg FROM pg_webhook_event WHERE webhook_event_id = ?", id))
                .containsEntry("status", "WEBHOOK_STATUS.FAILED").containsEntry("process_attempt_count", 10);
    }

    @Test
    void 관리자_대사_API() throws Exception {
        var sup = loggedInAdmin("SUPER");
        assertThat(sup.post("/api/admin/payments/reconcile/run", "{}").statusCode()).isEqualTo(200);
        var get = sup.get("/api/admin/payments/reconcile");
        assertThat(get.statusCode()).isEqualTo(200);
        assertThat(get.body()).contains("\"checked\"");
        assertThat(loggedInAdmin("MARKETING").get("/api/admin/payments/reconcile").statusCode()).isBetween(400, 403);
    }

    // ================================================================ 도우미

    private long paymentId(String orderNo) {
        return jdbc.queryForObject("""
                SELECT p.payment_id FROM payment p JOIN orders o USING (order_id) WHERE o.order_no = ? AND p.status = 'PAYMENT_STATUS.DONE'""", Long.class, orderNo);
    }

    private String key(long pid) {
        return jdbc.queryForObject("SELECT pg_payment_key FROM payment WHERE payment_id = ?", String.class, pid);
    }

    /** 토스에서는 결제됐는데 응답을 못 받아 "확인 필요"가 된 결제 */
    private String unknownPayment(String orderNo) throws Exception {
        long amount = jdbc.queryForObject("SELECT final_payment_amount FROM orders WHERE order_no = ?", Long.class, orderNo);
        var p = lastMember.b().post("/api/orders/" + orderNo + "/payment", "{\"method\":\"CARD\",\"termsAgreed\":true}");
        String pg = field(p.body(), "pgOrderNo");
        toss.script.add(FakeToss.Next.NO_RESPONSE_APPLIED);
        assertThat(lastMember.b().post("/api/payments/confirm", "{\"paymentKey\":\"pk-" + UUID.randomUUID() + "\",\"orderId\":\"" + pg
                + "\",\"amount\":" + amount + "}").body()).contains("PROCESSING");
        assertThat(jdbc.queryForObject("SELECT status FROM payment WHERE pg_order_no = ?", String.class, pg)).isEqualTo("PAYMENT_STATUS.UNKNOWN");
        return pg;
    }

    private static String webhook(String type, String paymentKey, String status, String extra) {
        String field = type.equals("CANCEL_STATUS_CHANGED") ? "cancelStatus" : "status";
        return """
                {"eventType":"%s","createdAt":"2026-12-23T10:00:00.000000","data":{"paymentKey":"%s","%s":"%s","memo":"%s"}}"""
                .formatted(type, paymentKey, field, status, extra);
    }

    /** 토스 서버처럼: 쿠키·CSRF 없이 */
    private HttpResponse<String> postRaw(String body) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/payments/toss/webhook"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
