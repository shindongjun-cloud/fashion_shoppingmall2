package com.fashionshop.payment;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.admin.AdminAccountService;
import com.fashionshop.customer.ShopMailer;
import com.fashionshop.payment.PaymentService.Actor;

import tools.jackson.databind.JsonNode;

/**
 * 결제 대사 (PM-34, PM-78): 결제 1건을 토스에 다시 물어 우리 기록과 비교해요. 매일 대사 작업과 토스 웹훅이 같이 써요.
 * <ul>
 * <li>우리가 "진행 중·확인 필요"인데 토스가 답을 알면 → 그 답으로 정정 (상태 이력 사유 "대사로 정정"/"결제사 조회로 확인")</li>
 * <li>돈이 다른 경우(토스 잔액·상태가 우리 기록과 다름) → 돈은 자동으로 움직이지 않고 주문 관리자 메모(처리 필요) + 최고 관리자 메일</li>
 * <li>대사식(PM-78): 토스 잔액 = 우리 취소 가능 금액 + 완료된 직접 송금 합 (직접 송금은 토스 밖에서 돌려준 돈이라 토스 잔액에 남아요)</li>
 * <li>취소가 진행 중(취소 대기 금액 &gt; 0)이면 아직 비교하지 않아요</li>
 * </ul>
 */
@Service
public class PaymentReconciler {

    static final Logger log = LoggerFactory.getLogger(PaymentReconciler.class);
    /** 매일 대사가 보는 범위: 최근 3일 안에 승인·변경된 결제 + 확인 필요 결제 */
    static final int WINDOW_DAYS = 3;
    static final int MAX_PER_RUN = 3000;

    /** 토스가 응답하지 않아 다음에 다시 해야 해요 (웹훅 재시도용) */
    public static class RetryLater extends RuntimeException {
        public RetryLater(String message) {
            super(message);
        }
    }

    public record Diff(long paymentId, String pgOrderNo, String orderNo, String ourStatus, String pgStatus, long expectedBalance, Long pgBalance,
                       String kind, String note, boolean fresh) {
    }

    public record Report(LocalDateTime startedAt, LocalDateTime finishedAt, int checked, int fixed, int noResponse, List<Diff> diffs) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final TossGateway toss;
    private final PaymentService payments;
    private final AdminAccountService admins;
    private final ShopMailer mailer;
    private final AtomicReference<Report> last = new AtomicReference<>();

    public PaymentReconciler(JdbcClient jdbc, TransactionTemplate tx, TossGateway toss, PaymentService payments, AdminAccountService admins,
                             ShopMailer mailer) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.toss = toss;
        this.payments = payments;
        this.admins = admins;
        this.mailer = mailer;
    }

    public Report last() {
        return last.get();
    }

    /** 매일 대사: 범위 안의 결제를 하나씩 비교. 차이는 메모·메일로 남기고, 결과는 화면에서 봐요 */
    public Report runDaily() {
        LocalDateTime started = now();
        List<Long> ids = jdbc.sql("""
                SELECT payment_id FROM payment
                 WHERE pg_payment_key IS NOT NULL
                   AND (status = 'PAYMENT_STATUS.UNKNOWN' OR approved_at >= NOW(3) - INTERVAL ? DAY OR updated_at >= NOW(3) - INTERVAL ? DAY)
                 ORDER BY payment_id LIMIT ?""").params(WINDOW_DAYS, WINDOW_DAYS, MAX_PER_RUN).query(Long.class).list();
        int fixed = 0, noResponse = 0;
        List<Diff> diffs = new ArrayList<>();
        for (long id : ids) {
            try {
                Result r = reconcile(id, Actor.reconcile());
                if (r.fixed()) fixed++;
                if (r.diff() != null) diffs.add(r.diff());
            } catch (RetryLater e) {
                noResponse++;
            } catch (RuntimeException e) {
                log.warn("대사 실패 (payment {}): {}", id, e.getMessage());
                diffs.add(new Diff(id, null, null, null, null, 0, null, "ERROR", "대사 중 오류: " + cut(e.getMessage(), 200), true));
            }
        }
        Report rep = new Report(started, now(), ids.size(), fixed, noResponse, List.copyOf(diffs));
        last.set(rep);
        List<Diff> fresh = diffs.stream().filter(Diff::fresh).toList();   // 이미 메모가 있는 차이는 다시 메일하지 않아요
        if (!fresh.isEmpty()) mailAdmins("[대사] 토스와 다른 결제 " + fresh.size() + "건", summary(fresh));
        return rep;
    }

    public record Result(boolean fixed, Diff diff) {
    }

    /** 결제 1건 대사. 토스가 응답하지 않으면 RetryLater */
    public Result reconcile(long paymentId, Actor actor) {
        Map<String, Object> p = jdbc.sql("""
                SELECT p.payment_id, p.pg_order_no, p.pg_payment_key, p.status, p.request_amount, p.cancelable_amount, p.cancel_pending_amount, o.order_no,
                       (SELECT IFNULL(SUM(c.cancel_amount), 0) FROM payment_cancel c
                         WHERE c.payment_id = p.payment_id AND c.refund_method_type = 'REFUND_METHOD_TYPE.DIRECT_TRANSFER' AND c.status = 'CANCEL_STATUS.DONE') AS direct
                  FROM payment p JOIN orders o ON o.order_id = p.order_id WHERE p.payment_id = ?""")
                .param(paymentId).query().singleRow();
        String key = (String) p.get("pg_payment_key");
        if (key == null) return new Result(false, null);
        TossGateway.Result q = toss.query(paymentId, key);
        if (q.outcome() == TossGateway.Outcome.NO_RESPONSE) throw new RetryLater("토스가 응답하지 않았어요");
        String ours = code((String) p.get("status"));
        if (!q.ok()) {
            touch(paymentId, null);
            if ("IN_PROGRESS".equals(ours) || "UNKNOWN".equals(ours)) {   // 토스에도 없는 진행 중 결제는 기존 정리 규칙(확인 필요 10분)에 맡겨요
                return new Result(false, null);
            }
            return new Result(false, note(p, ours, null, expected(p), null, "PG_MISSING",
                    "토스 조회 실패(" + q.errorCode() + "): 토스에 이 결제가 없거나 조회할 수 없어요"));
        }
        JsonNode body = q.body();
        String st = PaymentService.text(body, "status");
        Long balance = body.hasNonNull("balanceAmount") ? body.get("balanceAmount").asLong() : null;

        if ("IN_PROGRESS".equals(ours) || "UNKNOWN".equals(ours)) {
            if (st == null || "READY".equals(st) || "IN_PROGRESS".equals(st) || "WAITING_FOR_DEPOSIT".equals(st)) return new Result(false, null);
            payments.applyTossPayment(paymentId, body, actor);   // 완료면 주문까지, 중단·만료면 실패로
            touch(paymentId, st);
            return new Result(true, null);
        }
        touch(paymentId, st);
        if (!List.of("DONE", "PARTIAL_CANCELED", "CANCELED").contains(ours)) {
            // 우리는 실패·중단·만료인데 토스는 돈을 받았다면 큰일: 메모 + 메일 (자동 정정 안 함)
            if ("DONE".equals(st) || "PARTIAL_CANCELED".equals(st)) {
                return new Result(false, note(p, ours, st, 0, balance, "PG_PAID_OURS_NOT", "우리는 " + ours + "인데 토스는 돈을 받은 상태(" + st + ")예요. 확인 후 취소가 필요해요"));
            }
            return new Result(false, null);
        }
        if (((Number) p.get("cancel_pending_amount")).longValue() > 0) return new Result(false, null);   // 취소 진행 중
        long exp = expected(p);
        String expStatus = exp == ((Number) p.get("request_amount")).longValue() ? "DONE" : exp == 0 ? "CANCELED" : "PARTIAL_CANCELED";
        boolean balanceOk = balance == null || balance == exp;
        if (expStatus.equals(st) && balanceOk) return new Result(false, null);
        return new Result(false, note(p, ours, st, exp, balance, "MISMATCH",
                "토스 상태 " + st + (balance == null ? "" : String.format(" · 잔액 %,d원", balance)) + ", 우리 기록으로 기대한 값은 " + expStatus
                        + String.format(" · 잔액 %,d원(취소 가능 %,d + 직접 송금 %,d)", exp, ((Number) p.get("cancelable_amount")).longValue(),
                        ((Number) p.get("direct")).longValue())));
    }

    // ================================================================ 도우미

    /** 대사식 기대 잔액 = 취소 가능 금액 + 완료된 직접 송금 합 (PM-78) */
    private static long expected(Map<String, Object> p) {
        return ((Number) p.get("cancelable_amount")).longValue() + ((Number) p.get("direct")).longValue();
    }

    private void touch(long paymentId, String pgStatus) {
        jdbc.sql("UPDATE payment SET pg_status = COALESCE(?, pg_status), last_pg_checked_at = NOW(3) WHERE payment_id = ?").params(pgStatus, paymentId).update();
    }

    /**
     * 차이 기록: 주문 관리자 메모(구분 기타, 처리 필요, 작성 = 시스템 계정). 같은 결제에 같은 내용의 처리 필요 메모가 있으면 다시 쓰지 않아요
     */
    private Diff note(Map<String, Object> p, String ours, String st, long exp, Long balance, String kind, String text) {
        long paymentId = ((Number) p.get("payment_id")).longValue();
        String content = "[대사] 결제 " + p.get("pg_order_no") + ": " + text;
        Boolean fresh = tx.execute(s -> {
            long orderId = jdbc.sql("SELECT order_id FROM payment WHERE payment_id = ?").param(paymentId).query(Long.class).single();
            boolean dup = jdbc.sql("""
                    SELECT COUNT(*) FROM order_admin_memo WHERE order_id = ? AND status = 'MEMO_STATUS.NEEDED' AND memo_content = ?""")
                    .params(orderId, cut(content, 2000)).query(Long.class).single() > 0;
            if (dup) return false;
            long sys = admins.systemAdminId();
            jdbc.sql("""
                    INSERT INTO order_admin_memo (order_id, memo_seq, memo_type, memo_content, written_by_admin_id, destroy_scheduled_at, created_by, updated_by)
                    SELECT ?, IFNULL(MAX(memo_seq), 0) + 1, 'MEMO_TYPE.ETC', ?, ?, NOW(3) + INTERVAL 3 YEAR, 'SYSTEM:RECONCILE', 'SYSTEM:RECONCILE'
                      FROM order_admin_memo WHERE order_id = ?""").params(orderId, cut(content, 2000), sys, orderId).update();
            return true;
        });
        return new Diff(paymentId, (String) p.get("pg_order_no"), (String) p.get("order_no"), ours, st, exp, balance, kind, text, Boolean.TRUE.equals(fresh));
    }

    /** 사용 중인 최고 관리자에게 메일 (데모는 Mailpit 메일함) */
    void mailAdmins(String subject, String body) {
        try {
            for (String email : jdbc.sql("""
                    SELECT a.login_email FROM admin a JOIN admin_role r ON r.role_id = a.role_id
                     WHERE a.status = 'ADMIN_STATUS.ACTIVE' AND r.is_super_admin = 1 AND a.login_email IS NOT NULL""").query(String.class).list()) {
                mailer.sendOrderNotice(email, subject, body);
            }
        } catch (RuntimeException e) {
            log.warn("관리자 알림 메일 실패: {}", e.getMessage());
        }
    }

    private static String summary(List<Diff> diffs) {
        StringBuilder b = new StringBuilder("매일 대사에서 토스와 다른 결제를 찾았어요. 관리자 화면 > 결제 확인에서 볼 수 있고, 주문마다 관리자 메모(처리 필요)를 남겼어요.\n\n");
        diffs.stream().limit(30).forEach(d -> b.append("- 주문 ").append(d.orderNo() == null ? "-" : d.orderNo()).append(": ").append(d.note()).append('\n'));
        if (diffs.size() > 30) b.append("… 외 ").append(diffs.size() - 30).append("건\n");
        return b.toString();
    }

    private LocalDateTime now() {
        return jdbc.sql("SELECT NOW(3)").query(LocalDateTime.class).single();
    }

    private static String code(String id) {
        return id == null ? null : id.substring(id.indexOf('.') + 1);
    }

    private static String cut(String s, int max) {
        return s == null ? null : s.length() <= max ? s : s.substring(0, max);
    }
}
