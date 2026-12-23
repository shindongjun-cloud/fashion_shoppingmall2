package com.fashionshop.demo;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import com.fashionshop.payment.TossClient;
import com.fashionshop.payment.TossGateway;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 데모 프로필 전용 토스 창구: 평소에는 진짜 {@link TossClient}(토스 테스트 키)에 그대로 넘겨요.
 * 데모 리뷰용 과거 주문을 만들 때만(서버 안의 {@link DemoReviewSeeder}가 {@link #seeding}을 켠 동안, 같은 스레드에서만)
 * 결제 승인을 토스에 보내지 않고 "승인됨"으로 답해요. 화면·API로는 켤 수 없어요(HTTP 요청은 다른 스레드라 꺼져 있음).
 * 그렇게 만든 결제(결제 키가 "demo-seed-"로 시작)의 조회·취소도 토스에 보내지 않아요 — 토스에는 없는 결제라서요.
 * 조회는 끝난 결제면 우리 기록과 같은 값으로 답해요(매일 대사용, {@link #mirror}).
 */
@Component
@Primary
@Profile("demo")
public class DemoTossGateway implements TossGateway {

    static final String KEY_PREFIX = "demo-seed-";
    /** 데모 리뷰 주문을 만드는 동안만 true (이 스레드에서만) */
    static final ThreadLocal<Boolean> seeding = ThreadLocal.withInitial(() -> false);

    private final TossClient real;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final JsonMapper json = JsonMapper.builder().build();

    public DemoTossGateway(TossClient real, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.real = real;
        this.jdbc = jdbc;
    }

    private static boolean local(String paymentKey) {
        return paymentKey != null && paymentKey.startsWith(KEY_PREFIX);
    }

    @Override
    public Result confirm(Long paymentId, String paymentKey, String pgOrderNo, long amount, String idempotencyKey) {
        if (seeding.get() && local(paymentKey)) return new Result(Outcome.OK, 200, payment(paymentKey, pgOrderNo, amount, "DONE"), null, null);
        return real.confirm(paymentId, paymentKey, pgOrderNo, amount, idempotencyKey);
    }

    @Override
    public Result query(Long paymentId, String paymentKey) {
        if (local(paymentKey)) return mirror(paymentId, paymentKey);
        return real.query(paymentId, paymentKey);
    }

    @Override
    public Result cancel(Long paymentId, int cancelSeq, String paymentKey, Long amount, String reason, String idempotencyKey) {
        // 데모 데이터를 만드는 동안(같은 스레드)에는 데모 결제의 취소를 "취소됨"으로 답해요 (1년치 운영 기록의 취소·반품 환불)
        if (seeding.get() && local(paymentKey)) {
            var p = jdbc.queryForMap("SELECT request_amount, canceled_total_amount FROM payment WHERE payment_id = ?", paymentId);
            long left = ((Number) p.get("request_amount")).longValue() - ((Number) p.get("canceled_total_amount")).longValue();
            long balance = Math.max(0, amount == null ? 0 : left - amount);
            return new Result(Outcome.OK, 200, json.readTree("""
                    {"status":"%s","balanceAmount":%d,"cancels":[{"transactionKey":"%s","cancelAmount":%d}]}"""
                    .formatted(balance == 0 ? "CANCELED" : "PARTIAL_CANCELED", balance, KEY_PREFIX + "cancel-" + paymentId + "-" + cancelSeq,
                            amount == null ? left : amount)), null, null);
        }
        // 그 밖에는 토스에 없는 결제라 보내지 않고 거절해요
        if (local(paymentKey)) return new Result(Outcome.FAIL, 400, null, "NOT_CANCELABLE_PAYMENT", "데모 데이터용 결제는 취소할 수 없어요");
        return real.cancel(paymentId, cancelSeq, paymentKey, amount, reason, idempotencyKey);
    }

    @Override
    public String clientKey() {
        return real.clientKey();
    }

    @Override
    public String configProblem() {
        return real.configProblem();
    }

    /**
     * 데모 기록용 결제의 조회: 토스에는 없어서, 끝난 결제는 "토스도 우리 기록과 같다"고 답해요(매일 대사가 2천여 건을 "토스에 없음"으로 잡지 않게).
     * 잔액 = 취소 가능 금액 + 완료된 직접 송금(대사식 PM-78). 진행 중·확인 필요 결제는 예전처럼 "없음"으로 답해요
     */
    private Result mirror(Long paymentId, String paymentKey) {
        var rows = jdbc.queryForList("""
                SELECT p.status, p.pg_order_no, p.request_amount, p.cancelable_amount,
                       (SELECT IFNULL(SUM(c.cancel_amount), 0) FROM payment_cancel c WHERE c.payment_id = p.payment_id
                           AND c.refund_method_type = 'REFUND_METHOD_TYPE.DIRECT_TRANSFER' AND c.status = 'CANCEL_STATUS.DONE') AS direct
                  FROM payment p WHERE p.pg_payment_key = ?""", paymentKey);
        if (rows.isEmpty() || !java.util.List.of("PAYMENT_STATUS.DONE", "PAYMENT_STATUS.PARTIAL_CANCELED", "PAYMENT_STATUS.CANCELED").contains(rows.get(0).get("status"))) {
            return new Result(Outcome.FAIL, 404, null, "NOT_FOUND_PAYMENT", "데모 리뷰용 결제라 토스에는 없어요");
        }
        var r = rows.get(0);
        long request = ((Number) r.get("request_amount")).longValue();
        long balance = ((Number) r.get("cancelable_amount")).longValue() + ((Number) r.get("direct")).longValue();
        String st = balance == request ? "DONE" : balance == 0 ? "CANCELED" : "PARTIAL_CANCELED";
        return new Result(Outcome.OK, 200, json.readTree("""
                {"paymentKey":"%s","orderId":"%s","status":"%s","totalAmount":%d,"balanceAmount":%d,"method":"카드"}"""
                .formatted(paymentKey, r.get("pg_order_no"), st, request, balance)), null, null);
    }

    /** 토스 결제 객체와 같은 모양 (카드 결제) */
    private JsonNode payment(String paymentKey, String orderId, long amount, String status) {
        // 승인 시각 = DB 시계(데모 데이터는 그날로 돌려 둔 시각)
        java.time.LocalDateTime now = jdbc.queryForObject("SELECT NOW(3)", java.time.LocalDateTime.class);
        String at = now.atOffset(ZoneOffset.ofHours(9)).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        return json.readTree("""
                {"paymentKey":"%s","orderId":"%s","status":"%s","totalAmount":%d,"method":"카드","approvedAt":"%s",
                 "isPartialCancelable":true,"receipt":{"url":"https://example.com/receipt"},
                 "card":{"issuerCode":"41","number":"12345678****123*","cardType":"신용","approveNo":"00000000"}}"""
                .formatted(paymentKey, orderId, status, amount, at));
    }
}
