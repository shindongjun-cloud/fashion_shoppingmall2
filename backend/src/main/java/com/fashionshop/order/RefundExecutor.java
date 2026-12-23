package com.fashionshop.order;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.payment.TossGateway;

import tools.jackson.databind.JsonNode;

/**
 * 환불 실행 (관리자 전액 취소·고객 취소·반품 환불이 같이 써요).
 *
 * 순서: ① 거래 안에서 {@link #requestCancel}: 환불을 "실행 중"으로, 결제 취소 요청 행을 만들어요(T8이 취소 진행 금액을 잡아요)
 *       ② 거래가 끝난 뒤 {@link #send}: 토스에 취소를 보내고(부분 취소면 금액을 넣어요) 결과를 짧은 거래로 반영해요
 *       ③ 토스가 취소하면 T8이 결제·환불을 완료로 → 여기서 클레임 상품 "환불 완료"(T21이 주문 상품을 취소·반품 완료로) → 클레임 완료
 * 토스 호출을 거래 밖에서 하는 까닭: 응답이 늦어도 DB 연결·행 잠금을 붙잡지 않게. 응답이 없으면 "확인 필요"로 남기고
 * 결제 확인 화면에서 같은 멱등키로 다시 보내요(토스는 같은 키에 같은 결과).
 */
@Component
public class RefundExecutor {

    private final JdbcClient jdbc;
    private final DbSession session;
    private final TossGateway toss;
    private final com.fashionshop.benefit.BenefitService benefits;
    private final com.fashionshop.review.ReviewService reviews;
    private final TransactionTemplate tx;
    private final RefundTransferService transfers;
    private final SecureRandom random = new SecureRandom();

    public RefundExecutor(JdbcClient jdbc, DbSession session, TossGateway toss, PlatformTransactionManager txm,
                          com.fashionshop.benefit.BenefitService benefits, com.fashionshop.review.ReviewService reviews,
                          RefundTransferService transfers) {
        this.transfers = transfers;
        this.benefits = benefits;
        this.reviews = reviews;
        this.jdbc = jdbc;
        this.session = session;
        this.toss = toss;
        this.tx = new TransactionTemplate(txm);
    }

    /**
     * 토스에 보낼 준비가 된 결제 취소. done = 0원 환불이라 보낼 게 없이 바로 끝남.
     * direct = 토스로 취소할 수 없어 직접 송금(계좌 대기)으로 보냄(PM-68·142) → send가 ACCOUNT_WAIT를 돌려줘요
     */
    public record Prepared(long orderId, String orderNo, long paymentId, int cancelSeq, String paymentKey, String key, long amount,
                           String claimNo, String refundNo, long refundId, String reason, String actorType, boolean full, boolean done, boolean direct) {
        public Prepared(long orderId, String orderNo, long paymentId, int cancelSeq, String paymentKey, String key, long amount,
                        String claimNo, String refundNo, long refundId, String reason, String actorType, boolean full, boolean done) {
            this(orderId, orderNo, paymentId, cancelSeq, paymentKey, key, amount, claimNo, refundNo, refundId, reason, actorType, full, done, false);
        }
    }

    /** result: DONE(취소 완료) / FAILED(토스가 거절, 다시 시도 가능) / UNKNOWN(응답 없음, 확인 필요 화면에서 정리) / ACCOUNT_WAIT(직접 송금, 고객 계좌 기다림) */
    public record Outcome(String result, String tossMessage) {
    }

    /**
     * 환불 1건을 실행 대기 → 실행 중으로 바꾸고 결제 취소 요청을 만들어요 (호출하는 쪽 거래 안).
     * 환불 총액이 0원이면(차감이 상품 금액과 같을 때) 결제 취소 없이 바로 완료하고 클레임을 끝내요.
     *
     * @param actorType ADMIN / CUSTOMER (결제 취소 요청자, 결제 이력의 처리자)
     */
    public Prepared requestCancel(long orderId, long refundId, String claimNo, String reasonText, String cancelReasonType, String actorType,
                                  long actorId, String by) {
        Map<String, Object> r = jdbc.sql("SELECT refund_no, refund_total_amount, status FROM refund WHERE refund_id = ? FOR UPDATE")
                .param(refundId).query().singleRow();
        String refundNo = (String) r.get("refund_no");
        long amount = ((Number) r.get("refund_total_amount")).longValue();
        String orderNo = jdbc.sql("SELECT order_no FROM orders WHERE order_id = ?").param(orderId).query(String.class).single();
        if (amount == 0) {
            jdbc.sql("UPDATE refund SET status = 'REFUND_STATUS.COMPLETED', updated_by = ? WHERE refund_id = ?").params(by, refundId).update();
            finishClaims(refundId, orderId, by);
            return new Prepared(orderId, orderNo, 0, 0, null, null, 0, claimNo, refundNo, refundId, reasonText, actorType, false, true);
        }
        Map<String, Object> pay = jdbc.sql("""
                SELECT payment_id, status, pg_payment_key, cancelable_amount FROM payment
                 WHERE order_id = ? AND status IN ('PAYMENT_STATUS.DONE', 'PAYMENT_STATUS.PARTIAL_CANCELED') FOR UPDATE""")
                .param(orderId).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("환불할 완료 결제가 없어요"));
        long paymentId = ((Number) pay.get("payment_id")).longValue();
        long cancelable = ((Number) pay.get("cancelable_amount")).longValue();
        if (amount > cancelable) throw new BusinessRuleException("환불 금액(" + amount + "원)이 취소 가능 금액(" + cancelable + "원)보다 커요");
        // 토스로 취소할 수 없으면(부분 취소 불가 결제의 일부·직접 송금한 결제) 직접 송금: 계좌 대기 + 고객에게 계좌 요청
        if ("REFUND_STATUS.CALCULATING".equals(r.get("status")) && transfers.needsDirect(paymentId, amount)) {
            transfers.toAccountWait(refundId, by);
            return new Prepared(orderId, orderNo, paymentId, 0, null, null, amount, claimNo, refundNo, refundId, reasonText, actorType, false, false, true);
        }
        if ("REFUND_STATUS.CALCULATING".equals(r.get("status"))) {
            jdbc.sql("UPDATE refund SET status = 'REFUND_STATUS.EXECUTE_WAIT', updated_by = ? WHERE refund_id = ?").params(by, refundId).update();
        }
        jdbc.sql("UPDATE refund SET status = 'REFUND_STATUS.EXECUTING', updated_by = ? WHERE refund_id = ?").params(by, refundId).update();
        String key = "cancel-" + refundNo;
        jdbc.sql("""
                INSERT INTO payment_cancel (payment_id, cancel_seq, cancel_idempotency_key, refund_method_type, cancel_amount, cancel_reason_type,
                                            cancel_reason, refund_id, requested_by_type, requested_by_id, created_by, updated_by)
                VALUES (?, 0, ?, 'REFUND_METHOD_TYPE.PG_CANCEL', ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(paymentId, key, amount, cancelReasonType, cut(reasonText, 200), refundId, "PAYMENT_ACTOR_TYPE." + actorType, actorId, by, by)
                .update();
        int seq = jdbc.sql("SELECT cancel_seq FROM payment_cancel WHERE cancel_idempotency_key = ?").param(key).query(Integer.class).single();
        return new Prepared(orderId, orderNo, paymentId, seq, (String) pay.get("pg_payment_key"), key, amount, claimNo, refundNo, refundId,
                reasonText, actorType, amount == cancelable, false);
    }

    /** 토스 취소를 보내고(거래 밖) 결과를 반영해요(짧은 거래) */
    public Outcome send(Prepared p, String by) {
        if (p.done()) return new Outcome("DONE", null);
        if (p.direct()) return new Outcome("ACCOUNT_WAIT", null);
        // 남은 금액 전부면 금액 없이(전액 취소), 아니면 부분 취소 금액
        TossGateway.Result r = toss.cancel(p.paymentId(), p.cancelSeq(), p.paymentKey(), p.full() ? null : p.amount(), p.reason(), p.key());
        String result = tx.execute(st -> apply(p.paymentId(), p.cancelSeq(), r, p.actorType(), by));
        return new Outcome(result, r.errorMessage() == null ? r.errorCode() : r.errorMessage());
    }

    /**
     * 토스 취소 결과 반영 (거래 안). DONE이면 T8이 결제·환불을 끝내고, 여기서 클레임을 끝내요.
     * 돌려준 값: DONE / FAILED / UNKNOWN
     */
    String apply(long paymentId, int cancelSeq, TossGateway.Result r, String actorType, String by) {
        Map<String, Object> c = jdbc.sql("""
                SELECT c.status, c.refund_id, c.cancel_reason, p.order_id FROM payment_cancel c JOIN payment p ON p.payment_id = c.payment_id
                 WHERE c.payment_id = ? AND c.cancel_seq = ? FOR UPDATE""").params(paymentId, cancelSeq).query().singleRow();
        String status = (String) c.get("status");
        if ("CANCEL_STATUS.DONE".equals(status)) return "DONE";
        if (r.outcome() == TossGateway.Outcome.OK) {
            JsonNode cancels = r.body().get("cancels");
            String txKey = cancels != null && cancels.size() > 0 ? text(cancels.get(cancels.size() - 1), "transactionKey") : null;
            session.set(DbSession.PAYMENT_ACTOR_TYPE, actorType);
            // 관리자 변경은 결제 이력 사유 필수(PM-62). 고객 취소도 사유를 남겨요
            session.set(DbSession.PAYMENT_REASON, cut("결제 취소: " + c.get("cancel_reason"), 500));
            jdbc.sql("""
                    UPDATE payment_cancel SET status = 'CANCEL_STATUS.DONE', canceled_at = NOW(3), pg_cancel_key = ?, pg_balance_after_amount = ?,
                           updated_by = ? WHERE payment_id = ? AND cancel_seq = ?""")
                    .params(txKey == null ? "cancel-" + paymentId + "-" + cancelSeq : txKey,
                            r.body().hasNonNull("balanceAmount") ? r.body().get("balanceAmount").asLong() : 0L, by, paymentId, cancelSeq).update();
            if (c.get("refund_id") != null) finishClaims(((Number) c.get("refund_id")).longValue(), ((Number) c.get("order_id")).longValue(), by);
            return "DONE";
        }
        boolean unknown = r.outcome() == TossGateway.Outcome.NO_RESPONSE;
        if (unknown && "CANCEL_STATUS.UNKNOWN".equals(status)) return "UNKNOWN";
        jdbc.sql("""
                UPDATE payment_cancel SET status = ?, fail_code = ?, fail_message = ?, updated_by = ? WHERE payment_id = ? AND cancel_seq = ?""")
                .params(unknown ? "CANCEL_STATUS.UNKNOWN" : "CANCEL_STATUS.FAILED", r.errorCode() == null ? "NO_RESPONSE" : r.errorCode(),
                        cut(r.errorMessage(), 500), by, paymentId, cancelSeq).update();
        if (!unknown && c.get("refund_id") != null) {
            jdbc.sql("UPDATE refund SET status = 'REFUND_STATUS.FAILED', updated_by = ? WHERE refund_id = ? AND status = 'REFUND_STATUS.EXECUTING'")
                    .params(by, c.get("refund_id")).update();
        }
        return unknown ? "UNKNOWN" : "FAILED";
    }

    /**
     * 환불이 끝났으면: 승인된 클레임 상품 → 환불 완료(T21이 주문 상품을 취소·반품 완료로), 취소면 재고 예약 해제,
     * 클레임의 물건이 모두 끝났으면 클레임 완료
     */
    void finishClaims(long refundId, long orderId, String by) {
        String refundStatus = jdbc.sql("SELECT status FROM refund WHERE refund_id = ?").param(refundId).query(String.class).single();
        if (!"REFUND_STATUS.COMPLETED".equals(refundStatus)) return;
        List<Map<String, Object>> cis = jdbc.sql("""
                SELECT DISTINCT ri.claim_id, ri.claim_item_seq, ci.order_item_seq, ci.item_action_type,
                       (SELECT cr.fault_type FROM claim_reason cr WHERE cr.claim_reason_id = COALESCE(ci.confirmed_reason_id, ci.request_reason_id)) AS fault
                  FROM refund_item ri
                  JOIN claim_item ci ON ci.claim_id = ri.claim_id AND ci.claim_item_seq = ri.claim_item_seq
                 WHERE ri.refund_id = ? AND ci.status = 'CLAIM_ITEM_STATUS.APPROVED'""").param(refundId).query().listOfRows();
        List<Long> claims = new ArrayList<>();
        List<Integer> seqs = new ArrayList<>();
        boolean seller = false;
        // 리뷰 대표 줄 옮기기는 반품 완료(T21 → T3이 적립 예정 취소) 전에 해야 해요
        reviews.beforeItemsReturned(orderId, cis.stream().filter(ci -> ci.get("order_item_seq") != null)
                .map(ci -> ((Number) ci.get("order_item_seq")).intValue()).toList(), by);
        for (var ci : cis) {
            if (ci.get("order_item_seq") != null) seqs.add(((Number) ci.get("order_item_seq")).intValue());
            if (!"FAULT_TYPE.CUSTOMER".equals(ci.get("fault"))) seller = true;
            session.set(DbSession.CLAIM_REASON, "환불 완료");
            jdbc.sql("UPDATE claim_item SET status = 'CLAIM_ITEM_STATUS.REFUNDED', updated_by = ? WHERE claim_id = ? AND claim_item_seq = ?")
                    .params(by, ci.get("claim_id"), ci.get("claim_item_seq")).update();
            if ("CLAIM_ITEM_ACTION_TYPE.CANCEL".equals(ci.get("item_action_type"))) {
                // 출고 전 취소: 재고 예약 해제 (결제 완료 주문은 T1이 풀지 않아요)
                jdbc.sql("""
                        UPDATE stock_reservation SET status = 'RESERVATION_STATUS.RELEASED', release_reason_type = 'RESERVATION_RELEASE_REASON_TYPE.ITEM_CANCELED',
                               updated_by = ? WHERE order_id = ? AND order_item_seq = ? AND status = 'RESERVATION_STATUS.RESERVED'
                           AND reservation_purpose_type = 'RESERVATION_PURPOSE_TYPE.ORDER'""")
                        .params(by, orderId, ci.get("order_item_seq")).update();
            }
            long id = ((Number) ci.get("claim_id")).longValue();
            if (!claims.contains(id)) claims.add(id);
        }
        // 혜택 되돌리기 (BN-113: 환불 완료 때 한 번에): 포인트 몫 환원, 물건이 모두 끝났으면 쿠폰 복원
        benefits.onItemsRefunded(orderId, refundId, seqs, seller, by);
        // 그 주문의 그 상품 줄이 모두 반품 완료면 리뷰 숨김 (RV-12)
        reviews.onItemsReturned(orderId, by);
        for (long id : claims) closeClaimIfDone(id, by, "환불 완료");
        // 환급 기한보다 늦게 끝났으면 지연배상금 환불 (RF-69)
        transfers.afterCompleted(refundId, by);
    }

    /** 클레임의 물건이 모두 끝났으면(환불 완료·교환 완료·철회·반송 완료) 클레임 완료. 모두 철회면 클레임 철회 */
    public void closeClaimIfDone(long claimId, String by, String reason) {
        Map<String, Object> c = jdbc.sql("""
                SELECT SUM(status NOT IN ('CLAIM_ITEM_STATUS.REFUNDED', 'CLAIM_ITEM_STATUS.WITHDRAWN', 'CLAIM_ITEM_STATUS.EXCHANGED', 'CLAIM_ITEM_STATUS.SENT_BACK')) AS open,
                       SUM(status <> 'CLAIM_ITEM_STATUS.WITHDRAWN') AS live
                  FROM claim_item WHERE claim_id = ?""").param(claimId).query().singleRow();
        if (((Number) c.get("open")).longValue() > 0) return;
        String status = jdbc.sql("SELECT status FROM claim WHERE claim_id = ?").param(claimId).query(String.class).single();
        if (status.equals("CLAIM_STATUS.COMPLETED") || status.equals("CLAIM_STATUS.WITHDRAWN")) return;
        session.set(DbSession.CLAIM_REASON, reason);
        jdbc.sql("UPDATE claim SET status = ?, updated_by = ? WHERE claim_id = ?")
                .params(((Number) c.get("live")).longValue() == 0 ? "CLAIM_STATUS.WITHDRAWN" : "CLAIM_STATUS.COMPLETED", by, claimId).update();
    }

    // ================================================================ 번호·날짜 도우미 (클레임·환불이 같이 써요)

    /** 환급 기한 = 기준일 + 3법정영업일 (⚠️ 검증 필요: 달력이 "예정" 상태) */
    public String refundDueDate(String baseDateExpr) {
        return jdbc.sql("""
                SELECT DATE_FORMAT(MIN(c2.calendar_date), '%Y-%m-%d') FROM business_calendar c2
                 WHERE c2.is_legal_business_day = 1
                   AND c2.legal_business_day_seq = (SELECT MAX(c1.legal_business_day_seq) FROM business_calendar c1 WHERE c1.calendar_date <= """
                + baseDateExpr + ") + 3")
                .query(String.class).optional().orElseThrow(() -> new IllegalStateException("영업일 달력에 그 날짜가 없어요"));
    }

    /** 번호 = 머리글자 + 날짜 + 무작위 8자리. 겹치면 다시 뽑아요 */
    public String insertNumbered(String prefix, java.util.function.Consumer<String> insert) {
        String day = jdbc.sql("SELECT DATE_FORMAT(NOW(), '%Y%m%d')").query(String.class).single();
        for (int attempt = 0; attempt < 5; attempt++) {
            String no = prefix + day + "-" + String.format("%08d", random.nextInt(100_000_000));
            try {
                insert.accept(no);
                return no;
            } catch (DuplicateKeyException e) {
                // 번호가 겹쳤어요 → 다시 뽑기
            }
        }
        throw new IllegalStateException(prefix + " 번호를 만들지 못했어요");
    }

    static String text(JsonNode n, String field) {
        return n != null && n.hasNonNull(field) ? n.get(field).asString() : null;
    }

    static String cut(String s, int max) {
        return s == null ? null : s.length() <= max ? s : s.substring(0, max);
    }
}
