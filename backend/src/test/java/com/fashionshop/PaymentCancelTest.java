package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.order.AdminPaymentCancelService;
import com.fashionshop.order.OrderService;

/**
 * 관리자 결제 전액 취소(출고 전) + 결제 확인 화면(확인 필요 결제·실패한 취소).
 * 결제 후 취소 클레임(자동 승인) → 환불 → 토스 취소 → 결제 취소·환불 완료(T8) → 주문 상품 취소(T21) → 재고 예약 해제.
 */
class PaymentCancelTest extends AdminOrderTestBase {

    @Autowired AdminPaymentCancelService cancels;
    @Autowired OrderService orderService;
    @Autowired com.fashionshop.order.AdminClaimService claims;

    private Map<String, Object> payment(String orderNo) {
        return jdbc.queryForMap("SELECT p.* FROM payment p JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY p.payment_id DESC LIMIT 1", orderNo);
    }

    private Map<String, Object> lastCancel(String orderNo) {
        return jdbc.queryForMap("""
                SELECT c.* FROM payment_cancel c JOIN payment p USING (payment_id) JOIN orders o ON o.order_id = p.order_id
                 WHERE o.order_no = ? ORDER BY c.cancel_seq DESC LIMIT 1""", orderNo);
    }

    private Map<String, Object> refund(String refundNo) {
        return jdbc.queryForMap("SELECT * FROM refund WHERE refund_no = ?", refundNo);
    }

    private List<String> claimItemStatuses(String claimNo) {
        return jdbc.queryForList("SELECT ci.status FROM claim_item ci JOIN claim c USING (claim_id) WHERE c.claim_no = ? ORDER BY ci.claim_item_seq",
                String.class, claimNo);
    }

    @Test
    void 시나리오1_결제_완료_주문을_전액_취소하면_환불되고_상품이_취소되고_재고_예약이_풀린다() throws Exception {
        String no = order(2, true);   // 58,000원 (무료배송)
        Member owner = lastMember;
        long[] before = balance();
        assertThat(reservedCount(no)).isEqualTo(2);

        // 단계 1: 물류센터 역할은 못 해요, 사유 필수
        assertThatThrownBy(() -> cancels.cancelPaidOrder(wh, no, "CUSTOMER_CANCEL", "고객 변심")).hasMessageContaining("최고 관리자·고객센터");
        assertThatThrownBy(() -> cancels.cancelPaidOrder(cs, no, "CUSTOMER_CANCEL", " ")).hasMessageContaining("취소 사유");

        // 단계 2: 고객센터가 취소 → 토스 취소 1번
        var r = cancels.cancelPaidOrder(cs, no, "CUSTOMER_CANCEL", "고객 전화: 단순 변심");
        assertThat(r.result()).as(r.message()).isEqualTo("DONE");
        assertThat(r.amount()).isEqualTo(58000);
        assertThat(toss.cancelCalls.get()).isEqualTo(1);

        // 단계 3: 결제 취소 완료, 결제 "취소", 취소 가능 0원
        assertThat(lastCancel(no)).containsEntry("status", "CANCEL_STATUS.DONE").containsEntry("cancel_reason_type", "CANCEL_REASON_TYPE.ADMIN")
                .containsEntry("requested_by_type", "PAYMENT_ACTOR_TYPE.ADMIN");
        assertThat(payment(no)).containsEntry("status", "PAYMENT_STATUS.CANCELED");
        assertThat(((Number) payment(no).get("cancelable_amount")).longValue()).isZero();
        assertThat(((Number) payment(no).get("canceled_total_amount")).longValue()).isEqualTo(58000);

        // 단계 4: 환불 완료(총액 = 결제 금액, 상품 금액 2줄), 클레임 완료, 클레임 상품 환불 완료
        var rf = refund(r.refundNo());
        assertThat(rf).containsEntry("status", "REFUND_STATUS.COMPLETED").containsEntry("refund_type", "REFUND_TYPE.CLAIM_REFUND");
        assertThat(((Number) rf.get("refund_total_amount")).longValue()).isEqualTo(58000);
        assertThat(jdbc.queryForList("SELECT refund_item_type FROM refund_item WHERE refund_id = ?", String.class, rf.get("refund_id")))
                .containsExactly("REFUND_ITEM_TYPE.PRODUCT", "REFUND_ITEM_TYPE.PRODUCT");
        assertThat(jdbc.queryForMap("SELECT claim_type, requester_type, channel_type, status FROM claim WHERE claim_no = ?", r.claimNo()))
                .containsEntry("claim_type", "CLAIM_TYPE.PAID_CANCEL").containsEntry("requester_type", "CLAIM_REQUESTER_TYPE.ADMIN_PROXY")
                .containsEntry("channel_type", "CLAIM_CHANNEL_TYPE.CS").containsEntry("status", "CLAIM_STATUS.COMPLETED");
        assertThat(claimItemStatuses(r.claimNo())).containsOnly("CLAIM_ITEM_STATUS.REFUNDED");

        // 단계 5: 주문 상품 "취소"(사유 클레임 취소), 주문 상태는 돈의 상태라 결제 완료 그대로, 고객 화면은 "결제 취소"
        assertThat(itemStatuses(no)).containsOnly("ORDER_ITEM_STATUS.CANCELED");
        assertThat(itemReasons(no)).endsWith("ORDER_ITEM_STATUS_REASON_TYPE.CLAIM_CANCEL");
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_no = ?", String.class, no)).isEqualTo("ORDER_STATUS.PAID");
        assertThat(orderService.detail(owner.id(), no).status()).isEqualTo("PAID_CANCELED");
        assertThat(owner.b().get("/api/orders").body()).contains("\"status\":\"PAID_CANCELED\"");
        // A3: 고객 화면에 환불 금액·완료, 관리자 취소·환불 목록에 클레임·환불 번호
        assertThat(orderService.detail(owner.id(), no).shipDueDate()).isNull();   // 취소된 주문은 출고 예정 없음
        var refunds = orderService.detail(owner.id(), no).refunds();
        assertThat(refunds).hasSize(1);
        assertThat(refunds.getFirst().amount()).isEqualTo(58000);
        assertThat(refunds.getFirst().status()).isEqualTo("COMPLETED");
        assertThat(refunds.getFirst().completedAt()).isNotNull();
        // 검색어 없이 (화면 처음 열 때)
        assertThat(claims.list(cs, new com.fashionshop.order.AdminOrderService.Search(null, null, "ANY", "", "", 1, 20)).items())
                .extracting(c -> c.refundNo()).contains(r.refundNo());
        for (String key : List.of(r.claimNo(), no, r.refundNo())) {
            var rows = claims.list(cs, new com.fashionshop.order.AdminOrderService.Search(null, null, "ANY", key, "", 1, 20)).items();
            assertThat(rows).as(key).hasSize(1);
            var c = rows.getFirst();
            assertThat(c.claimNo()).isEqualTo(r.claimNo());
            assertThat(c.claimType()).isEqualTo("PAID_CANCEL");
            assertThat(c.claimStatus()).isEqualTo("COMPLETED");
            assertThat(c.refundNo()).isEqualTo(r.refundNo());
            assertThat(c.refundStatus()).isEqualTo("COMPLETED");
            assertThat(c.refundAmount()).isEqualTo(58000L);
            assertThat(c.reasonName()).isEqualTo("고객 요청으로 취소");
            assertThat(c.detail()).contains("단순 변심");
            assertThat(c.requesterName()).isNotBlank();
        }

        // 단계 6: 재고 예약 2개 해제 (실재고는 그대로)
        assertThat(reservedCount(no)).isZero();
        assertThat(jdbc.queryForList("SELECT release_reason_type FROM stock_reservation r JOIN orders o USING (order_id) WHERE o.order_no = ?",
                String.class, no)).containsOnly("RESERVATION_RELEASE_REASON_TYPE.ITEM_CANCELED");
        assertThat(balance()).containsExactly(before[0], before[1] - 2);

        // 단계 7: 다시 누르면 거절, 배송 준비 목록에서도 빠져요
        assertThatThrownBy(() -> cancels.cancelPaidOrder(cs, no, "CUSTOMER_CANCEL", "다시")).hasMessageContaining("이미 취소된 주문");
        assertThat(adminOrders.prepareList(cs, "ALL", byNo(no)).items()).isEmpty();
    }

    @Test
    void 시나리오2_출고_지시된_주문은_출고를_먼저_취소하고_집하된_주문은_거절한다() throws Exception {
        // 포장 완료까지 → 출고 취소 + 결제 취소, 배송비 3,000원도 환불
        String packed = order(1, true);   // 29,000 + 3,000
        assertThat(adminOrders.instruct(wh, List.of(packed)).failed()).isEmpty();
        String s = (String) shipments(packed).getFirst().get("shipment_no");
        pickAndPack(s, 1);
        var r = cancels.cancelPaidOrder(superA, packed, "SELLER_CANCEL", "검수 중 오염 발견");
        assertThat(r.result()).isEqualTo("DONE");
        assertThat(r.amount()).isEqualTo(32000);
        assertThat(shipmentStatus(s)).isEqualTo("SHIPMENT_STATUS.CANCELED");
        assertThat((String) shipments(packed).getFirst().get("cancel_reason")).contains("결제 취소: 검수 중 오염 발견");
        assertThat(jdbc.queryForList("SELECT refund_item_type FROM refund_item ri JOIN refund r USING (refund_id) WHERE r.refund_no = ? ORDER BY ri.refund_item_seq",
                String.class, r.refundNo())).containsExactly("REFUND_ITEM_TYPE.PRODUCT", "REFUND_ITEM_TYPE.SHIPPING_FEE_REFUND");
        assertThat(itemStatuses(packed)).containsOnly("ORDER_ITEM_STATUS.CANCELED");
        assertThat(reservedCount(packed)).isZero();

        // 집하된 주문은 반품으로
        String shipped = pickedUp(1);
        int calls = toss.cancelCalls.get();
        assertThatThrownBy(() -> cancels.cancelPaidOrder(cs, shipped, "CUSTOMER_CANCEL", "변심")).hasMessageContaining("출고 전 주문만");
        assertThat(toss.cancelCalls.get()).isEqualTo(calls);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM claim WHERE order_id = ?", Long.class, orderIdOf(shipped))).isZero();
    }

    @Test
    void 시나리오3_토스가_거절하거나_응답이_없으면_결제_확인_화면에서_다시_보낸다() throws Exception {
        // 거절 → FAILED, 클레임은 승인 상태로 남고 결제는 그대로
        String a = order(1, true);
        toss.cancelScript.add(FakeToss.Next.REJECT);
        var r1 = cancels.cancelPaidOrder(cs, a, "CUSTOMER_CANCEL", "고객 요청");
        assertThat(r1.result()).isEqualTo("FAILED");
        assertThat(lastCancel(a)).containsEntry("status", "CANCEL_STATUS.FAILED").containsEntry("fail_code", "NOT_CANCELABLE_PAYMENT");
        assertThat(payment(a)).containsEntry("status", "PAYMENT_STATUS.DONE");
        assertThat(((Number) payment(a).get("cancelable_amount")).longValue()).isEqualTo(32000);   // 실패하면 잡아 둔 금액을 풀어요(T8)
        assertThat(refund(r1.refundNo())).containsEntry("status", "REFUND_STATUS.FAILED");
        assertThat(itemStatuses(a)).containsOnly("ORDER_ITEM_STATUS.PAID");
        // 같은 주문을 다시 전액 취소하려 하면 "진행 중인 취소" 안내
        assertThatThrownBy(() -> cancels.cancelPaidOrder(cs, a, "CUSTOMER_CANCEL", "또")).hasMessageContaining("진행 중인 취소·환불");

        // 결제 확인 화면에 보이고, 다시 시도(새 키 -r1) → 완료
        var issues = cancels.issues(cs);
        var c = issues.cancels().stream().filter(x -> x.orderNo().equals(a)).findFirst().orElseThrow();
        assertThat(c.status()).isEqualTo("FAILED");
        var retry = cancels.retryCancel(cs, c.paymentId(), c.cancelSeq());
        assertThat(retry.result()).isEqualTo("DONE");
        assertThat((String) lastCancel(a).get("cancel_idempotency_key")).endsWith("-r1");
        assertThat(((Number) lastCancel(a).get("cancel_retry_count")).intValue()).isEqualTo(1);
        assertThat(itemStatuses(a)).containsOnly("ORDER_ITEM_STATUS.CANCELED");
        assertThat(refund(r1.refundNo())).containsEntry("status", "REFUND_STATUS.COMPLETED");
        assertThat(cancels.issues(cs).cancels().stream().noneMatch(x -> x.orderNo().equals(a))).isTrue();

        // 응답 없음(토스에선 취소됨) → UNKNOWN, 같은 키로 다시 보내면 토스가 같은 결과 → 완료 (두 번 취소 안 돼요)
        String b = order(1, true);
        toss.cancelScript.add(FakeToss.Next.NO_RESPONSE_APPLIED);
        var r2 = cancels.cancelPaidOrder(cs, b, "CUSTOMER_CANCEL", "고객 요청");
        assertThat(r2.result()).isEqualTo("UNKNOWN");
        assertThat(lastCancel(b)).containsEntry("status", "CANCEL_STATUS.UNKNOWN");
        assertThat(((Number) payment(b).get("cancel_pending_amount")).longValue()).isEqualTo(32000);
        String key = (String) lastCancel(b).get("cancel_idempotency_key");
        var c2 = cancels.issues(cs).cancels().stream().filter(x -> x.orderNo().equals(b)).findFirst().orElseThrow();
        assertThat(cancels.retryCancel(cs, c2.paymentId(), c2.cancelSeq()).result()).isEqualTo("DONE");
        assertThat(lastCancel(b)).containsEntry("cancel_idempotency_key", key).containsEntry("status", "CANCEL_STATUS.DONE");
        assertThat(payment(b)).containsEntry("status", "PAYMENT_STATUS.CANCELED");
        assertThatThrownBy(() -> cancels.retryCancel(cs, c2.paymentId(), c2.cancelSeq())).hasMessageContaining("이미 취소 완료");
    }

    @Test
    void 시나리오4_확인_필요_결제를_관리자가_다시_조회해서_정리한다() throws Exception {
        Member m = member();
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":1}");
        Matcher t = Pattern.compile("\"purchaseTerms\":\\{\"termsId\":(\\d+)").matcher(m.b().get("/api/checkout").body());
        assertThat(t.find()).isTrue();
        String no = field(m.b().post("/api/orders", "{\"requestKey\":\"" + UUID.randomUUID() + "\",\"addressSeq\":1,\"purchaseTermsId\":" + t.group(1)
                + ",\"purchaseAgreed\":true,\"expectedAmount\":32000}").body(), "orderNo");
        String pg = field(m.b().post("/api/orders/" + no + "/payment", "{\"method\":\"CARD\",\"termsAgreed\":true}").body(), "pgOrderNo");
        toss.script.add(FakeToss.Next.NO_RESPONSE_APPLIED);   // 돈은 빠졌는데 응답이 없음
        assertThat(m.b().post("/api/payments/confirm", "{\"paymentKey\":\"pk-" + UUID.randomUUID() + "\",\"orderId\":\"" + pg + "\",\"amount\":32000}").body())
                .contains("PROCESSING");
        assertThat(payment(no)).containsEntry("status", "PAYMENT_STATUS.UNKNOWN");

        // 결제 확인 화면에 보여요 + 대시보드 숫자
        assertThat(cancels.issues(cs).payments().stream().anyMatch(p -> p.orderNo().equals(no))).isTrue();
        assertThat(adminOrders.dashboard(cs).paymentUnknown()).isGreaterThanOrEqualTo(1);
        // 물류센터는 못 눌러요
        assertThatThrownBy(() -> cancels.recheckPayment(wh, pg)).hasMessageContaining("최고 관리자·고객센터");
        jdbc.update("UPDATE payment SET last_pg_checked_at = NOW(3) - INTERVAL 1 MINUTE, updated_by = 'TEST' WHERE pg_order_no = ?", pg);
        assertThat(cancels.recheckPayment(cs, pg)).isEqualTo("DONE");
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_no = ?", String.class, no)).isEqualTo("ORDER_STATUS.PAID");
        assertThat(jdbc.queryForObject("""
                SELECT h.changed_by_type FROM payment_status_history h JOIN payment p USING (payment_id) WHERE p.pg_order_no = ?
                 ORDER BY h.history_seq DESC LIMIT 1""", String.class, pg)).isEqualTo("PAYMENT_ACTOR_TYPE.ADMIN");
        assertThat(cancels.issues(cs).payments().stream().noneMatch(p -> p.orderNo().equals(no))).isTrue();
    }

    @Test
    void HTTP_결제_취소와_결제_확인_주소() throws Exception {
        String no = order(1, true);
        TestBrowser admin = loggedInAdmin("CS");
        var r = admin.post("/api/admin/orders/" + no + "/cancel-payment", "{\"reasonCode\":\"CUSTOMER_CANCEL\",\"reason\":\"고객 요청\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        assertThat(r.body()).contains("\"result\":\"DONE\"");
        assertThat(admin.get("/api/admin/payments/issues").statusCode()).isEqualTo(200);
        TestBrowser warehouse = loggedInAdmin("WAREHOUSE");
        assertThat(warehouse.post("/api/admin/orders/" + order(1, true) + "/cancel-payment", "{\"reasonCode\":\"CUSTOMER_CANCEL\",\"reason\":\"x\"}").statusCode())
                .isEqualTo(400);
        assertThat(new TestBrowser(port).get("/api/admin/payments/issues").statusCode()).isEqualTo(401);
        assertThat(admin.get("/api/admin/claims").body()).contains("\"claimType\":\"PAID_CANCEL\"");
        assertThat(new TestBrowser(port).get("/api/admin/claims").statusCode()).isEqualTo(401);

        // 환불 관리 · 결제 취소 조회 (읽기 화면): 방금 취소한 주문이 보이고, 결제 키는 가려져요
        var refunds = admin.get("/api/admin/refunds?keyword=" + no);
        assertThat(refunds.statusCode()).as(refunds.body()).isEqualTo(200);
        assertThat(refunds.body()).contains("\"orderNo\":\"" + no + "\"").contains("\"method\":\"결제 취소\"").contains("\"done\":1");
        assertThat(admin.get("/api/admin/refunds?keyword=" + no + "&tab=BEFORE").body()).contains("\"total\":0");
        var pc = admin.get("/api/admin/payment-cancels?keyword=" + no);
        assertThat(pc.statusCode()).as(pc.body()).isEqualTo(200);
        assertThat(pc.body()).contains("\"orderNo\":\"" + no + "\"").contains("\"total\":1").contains("…");
        assertThat(new TestBrowser(port).get("/api/admin/refunds").statusCode()).isEqualTo(401);
        assertThat(loggedInAdmin("MARKETING").get("/api/admin/refunds").statusCode()).isEqualTo(400);
    }
}
