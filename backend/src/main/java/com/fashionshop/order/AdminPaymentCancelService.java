package com.fashionshop.order;

import static com.fashionshop.order.AdminOrderService.requiredReason;
import static com.fashionshop.order.AdminOrderService.require;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.payment.TossGateway;

import tools.jackson.databind.JsonNode;

/**
 * 관리자 결제 전액 취소 (출고 전 주문만) + 확인 필요 결제·취소 처리 화면.
 *
 * 결제 완료 주문은 주문 상태를 "취소"로 바꿀 수 없어요(주문 상태 = 돈의 상태, T1). 그래서 설계대로
 * "결제 후 취소" 클레임(자동 승인, RF-34) → 환불(상품 금액 + 배송비) → 결제 취소(토스) 순서로 처리해요.
 * 토스 취소가 끝나면 T8이 결제를 "취소"로, 환불을 "완료"로 바꾸고, 클레임 상품을 "환불 완료"로 바꾸면
 * T21이 주문 상품을 "취소"로 바꿔요. 재고 예약은 여기서 풀어요.
 *
 * 토스 호출은 트랜잭션 밖에서 해요. 응답이 없으면 결제 취소를 "확인 필요"로 남기고, 같은 멱등키로 다시 보내서 정리해요
 * (토스는 같은 키에 같은 결과를 줘서 두 번 취소되지 않아요).
 *
 * 지금 안 되는 것: 쿠폰·포인트를 쓴 주문(되돌리기 미구현), 출고 완료(집하)된 주문(반품으로), 부분 취소
 */
@Service
public class AdminPaymentCancelService {

    static final Logger log = LoggerFactory.getLogger(AdminPaymentCancelService.class);
    /** 돈을 돌려주는 일: 최고 관리자·고객센터 */
    public static final Set<String> CANCEL_ROLES = Set.of("SUPER", "CS");
    public static final Set<String> REASONS = Set.of("CUSTOMER_CANCEL", "SELLER_CANCEL");

    private final JdbcClient jdbc;
    private final DbSession session;
    private final AdminOrderService orders;
    private final TossGateway toss;
    private final com.fashionshop.payment.PaymentService payments;
    private final TransactionTemplate tx;
    private final SecureRandom random = new SecureRandom();

    public AdminPaymentCancelService(JdbcClient jdbc, DbSession session, AdminOrderService orders, TossGateway toss,
                                     com.fashionshop.payment.PaymentService payments, PlatformTransactionManager txm) {
        this.payments = payments;
        this.jdbc = jdbc;
        this.session = session;
        this.orders = orders;
        this.toss = toss;
        this.tx = new TransactionTemplate(txm);
    }

    /** result: DONE(취소 완료) / FAILED(토스가 거절, 다시 시도 가능) / UNKNOWN(응답 없음, 확인 필요 화면에서 정리) */
    public record CancelResult(String orderNo, String claimNo, String refundNo, long amount, String result, String message) {
    }

    /** 결제 전액 취소 (관리자). reasonCode: CUSTOMER_CANCEL(고객 요청) / SELLER_CANCEL(판매자 사정) */
    public CancelResult cancelPaidOrder(ActiveAdmin admin, String orderNo, String reasonCode, String reason) {
        require(admin, CANCEL_ROLES, "결제 취소는 최고 관리자·고객센터 역할만 할 수 있어요");
        if (reasonCode == null || !REASONS.contains(reasonCode)) throw new BusinessRuleException("취소 사유 구분을 골라 주세요");
        String why = requiredReason(reason, "취소 사유");
        // A) 클레임·환불·결제 취소 요청을 한 번에 저장 (DB)
        Prepared p;
        try {
            p = tx.execute(st -> prepare(admin, orderNo, reasonCode, why));
        } catch (DataAccessException e) {
            throw new BusinessRuleException(AdminOrderService.dbMessage(e, "결제 취소를 저장하지 못했어요"));
        }
        // B) 토스 취소 (트랜잭션 밖)
        return send(p, admin.adminId());
    }

    private record Prepared(long orderId, String orderNo, long paymentId, int cancelSeq, String paymentKey, String key, long amount,
                            String claimNo, String refundNo, long refundId, String reason) {
    }

    private Prepared prepare(ActiveAdmin admin, String orderNo, String reasonCode, String why) {
        String by = "ADMIN:" + admin.adminId();
        session.set(DbSession.ADMIN_ID, admin.adminId());
        Map<String, Object> o = jdbc.sql("""
                SELECT order_id, status, final_payment_amount, coupon_discount_amount, point_used_amount,
                       base_shipping_fee + surcharge_shipping_fee - shipping_discount_amount AS shipping
                  FROM orders WHERE order_no = ? FOR UPDATE""").param(orderNo).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("주문을 찾을 수 없어요"));
        long orderId = ((Number) o.get("order_id")).longValue();
        if (!"ORDER_STATUS.PAID".equals(o.get("status"))) throw new BusinessRuleException("결제 완료된 주문만 결제 취소할 수 있어요");
        if (((Number) o.get("coupon_discount_amount")).longValue() > 0 || ((Number) o.get("point_used_amount")).longValue() > 0) {
            throw new BusinessRuleException("쿠폰·적립금을 쓴 주문은 아직 여기서 취소할 수 없어요 (되돌리기는 혜택 단계에서 만들어요)");
        }
        // 물건: 모두 결제 완료 또는 상품 준비 중이어야 해요 (출고 완료면 반품으로)
        List<Map<String, Object>> items = jdbc.sql("SELECT order_item_seq, status, payment_amount FROM order_item WHERE order_id = ? ORDER BY order_item_seq")
                .param(orderId).query().listOfRows();
        long live = items.stream().filter(i -> !"ORDER_ITEM_STATUS.CANCELED".equals(i.get("status"))).count();
        if (live == 0) throw new BusinessRuleException("이미 취소된 주문이에요");
        if (items.stream().anyMatch(i -> !List.of("ORDER_ITEM_STATUS.PAID", "ORDER_ITEM_STATUS.PREPARING").contains(i.get("status")))) {
            throw new BusinessRuleException("이미 출고됐거나 취소된 상품이 있어요. 전액 취소는 출고 전 주문만 돼요(출고 뒤에는 반품으로)");
        }
        long activeClaims = jdbc.sql("""
                SELECT COUNT(*) FROM claim_item WHERE order_id = ?
                   AND status NOT IN ('CLAIM_ITEM_STATUS.REFUNDED', 'CLAIM_ITEM_STATUS.EXCHANGED', 'CLAIM_ITEM_STATUS.WITHDRAWN', 'CLAIM_ITEM_STATUS.SENT_BACK')""")
                .param(orderId).query(Long.class).single();
        if (activeClaims > 0) throw new BusinessRuleException("진행 중인 취소·환불이 있어요. 결제 취소 확인 화면에서 먼저 정리해 주세요");
        List<Map<String, Object>> pays = jdbc.sql("""
                SELECT payment_id, status, pg_payment_key, cancelable_amount FROM payment
                 WHERE order_id = ? AND status IN ('PAYMENT_STATUS.DONE', 'PAYMENT_STATUS.IN_PROGRESS', 'PAYMENT_STATUS.UNKNOWN') FOR UPDATE""")
                .param(orderId).query().listOfRows();
        if (pays.stream().anyMatch(r -> !"PAYMENT_STATUS.DONE".equals(r.get("status")))) {
            throw new BusinessRuleException("진행 중이거나 확인 필요인 결제가 있어요. 결제 확인 화면에서 먼저 정리해 주세요");
        }
        Map<String, Object> pay = pays.stream().findFirst().orElseThrow(() -> new BusinessRuleException("취소할 완료 결제가 없어요"));
        long paymentId = ((Number) pay.get("payment_id")).longValue();
        long total = ((Number) o.get("final_payment_amount")).longValue();
        if (((Number) pay.get("cancelable_amount")).longValue() != total) {
            throw new BusinessRuleException("이미 일부 취소된 결제예요. 결제 취소 확인 화면에서 확인해 주세요");
        }

        // 출고 지시된 상자는 먼저 출고 취소 (포장 완료까지만 돼요. 집하됐으면 cancelOne이 거절)
        for (String s : jdbc.sql("""
                SELECT shipment_no FROM shipment WHERE order_id = ? AND shipment_type = 'DELIVERY_TYPE.NORMAL'
                   AND status IN ('SHIPMENT_STATUS.INSTRUCTED', 'SHIPMENT_STATUS.PICKING', 'SHIPMENT_STATUS.PACKED')""")
                .param(orderId).query(String.class).list()) {
            orders.cancelOne(admin, s, "결제 취소: " + why);
        }

        long reasonId = jdbc.sql("SELECT claim_reason_id FROM claim_reason WHERE claim_reason_code = ?").param(reasonCode).query(Long.class).single();
        long systemAdmin = jdbc.sql("SELECT admin_id FROM admin WHERE system_job_code = 'SYSTEM'").query(Long.class).single();
        String dueDate = refundDueDate();
        // 클레임 (결제 후 취소, 관리자 대리, 고객센터)
        String claimNo = insertNumbered("C", no -> jdbc.sql("""
                INSERT INTO claim (claim_no, order_id, claim_type, requester_type, requester_id, channel_type, request_detail, quoted_refund_amount,
                                   requested_at, created_by, updated_by)
                VALUES (?, ?, 'CLAIM_TYPE.PAID_CANCEL', 'CLAIM_REQUESTER_TYPE.ADMIN_PROXY', ?, 'CLAIM_CHANNEL_TYPE.CS', ?, ?, NOW(3), ?, ?)""")
                .params(no, orderId, admin.adminId(), why, total, by, by).update());
        long claimId = jdbc.sql("SELECT claim_id FROM claim WHERE claim_no = ?").param(claimNo).query(Long.class).single();
        // 클레임 상품: 물건마다, 결제 후 취소는 자동 승인(RF-34, 판정자 = 시스템 계정)
        for (var i : items) {
            long amount = ((Number) i.get("payment_amount")).longValue();
            jdbc.sql("""
                    INSERT INTO claim_item (claim_id, claim_item_seq, order_id, order_item_seq, item_action_type, request_reason_id, confirmed_reason_id,
                                            quoted_item_refund_amount, judgment_type, judged_at, judged_by_id, refundable_amount, refund_due_date,
                                            created_by, updated_by)
                    VALUES (?, 0, ?, ?, 'CLAIM_ITEM_ACTION_TYPE.CANCEL', ?, ?, ?, 'JUDGMENT_TYPE.APPROVED', NOW(3), ?, ?, ?, ?, ?)""")
                    .params(claimId, orderId, i.get("order_item_seq"), reasonId, reasonId, amount, systemAdmin, amount, dueDate, by, by).update();
        }
        session.set(DbSession.CLAIM_REASON, "결제 후 취소 자동 승인");
        jdbc.sql("UPDATE claim_item SET status = 'CLAIM_ITEM_STATUS.APPROVED', updated_by = ? WHERE claim_id = ?").params(by, claimId).update();
        jdbc.sql("UPDATE claim SET status = 'CLAIM_STATUS.PROCESSING', updated_by = ? WHERE claim_id = ?").params(by, claimId).update();

        // 환불: 상품 금액(물건마다) + 배송비 (전액 취소라 차감 없음)
        String refundNo = insertNumbered("R", no -> jdbc.sql("""
                INSERT INTO refund (refund_no, order_id, refund_type, due_base_date, refund_due_date, status, status_changed_at, created_by, updated_by)
                VALUES (?, ?, 'REFUND_TYPE.CLAIM_REFUND', CURDATE(), ?, 'REFUND_STATUS.CALCULATING', NOW(3), ?, ?)""")
                .params(no, orderId, dueDate, by, by).update());
        long refundId = jdbc.sql("SELECT refund_id FROM refund WHERE refund_no = ?").param(refundNo).query(Long.class).single();
        List<Map<String, Object>> claimItems = jdbc.sql("SELECT claim_item_seq, refundable_amount FROM claim_item WHERE claim_id = ? ORDER BY claim_item_seq")
                .param(claimId).query().listOfRows();
        for (var ci : claimItems) {
            jdbc.sql("""
                    INSERT INTO refund_item (refund_id, refund_item_seq, order_id, refund_item_type, item_amount, claim_id, claim_item_seq,
                                             item_description, created_by, updated_by)
                    VALUES (?, 0, ?, 'REFUND_ITEM_TYPE.PRODUCT', ?, ?, ?, '상품 금액', ?, ?)""")
                    .params(refundId, orderId, ci.get("refundable_amount"), claimId, ci.get("claim_item_seq"), by, by).update();
        }
        long shipping = ((Number) o.get("shipping")).longValue();
        if (shipping > 0) {
            jdbc.sql("""
                    INSERT INTO refund_item (refund_id, refund_item_seq, order_id, refund_item_type, item_amount, item_description, created_by, updated_by)
                    VALUES (?, 0, ?, 'REFUND_ITEM_TYPE.SHIPPING_FEE_REFUND', ?, '배송비 (출고 전 전액 취소)', ?, ?)""")
                    .params(refundId, orderId, shipping, by, by).update();
        }
        long refundTotal = jdbc.sql("SELECT refund_total_amount FROM refund WHERE refund_id = ?").param(refundId).query(Long.class).single();
        if (refundTotal != total) throw new IllegalStateException("환불 총액(" + refundTotal + ")이 결제 금액(" + total + ")과 달라요");
        jdbc.sql("UPDATE refund SET status = 'REFUND_STATUS.EXECUTE_WAIT', updated_by = ? WHERE refund_id = ?").params(by, refundId).update();
        jdbc.sql("UPDATE refund SET status = 'REFUND_STATUS.EXECUTING', updated_by = ? WHERE refund_id = ?").params(by, refundId).update();

        // 결제 취소 요청 (T8: 취소 진행 금액을 잡아 둬요)
        String reasonText = (reasonCode.equals("SELLER_CANCEL") ? "판매자 사정: " : "고객 요청: ") + why;
        jdbc.sql("""
                INSERT INTO payment_cancel (payment_id, cancel_seq, cancel_idempotency_key, refund_method_type, cancel_amount, cancel_reason_type,
                                            cancel_reason, refund_id, requested_by_type, requested_by_id, created_by, updated_by)
                VALUES (?, 0, ?, 'REFUND_METHOD_TYPE.PG_CANCEL', ?, 'CANCEL_REASON_TYPE.ADMIN', ?, ?, 'PAYMENT_ACTOR_TYPE.ADMIN', ?, ?, ?)""")
                .params(paymentId, "cancel-" + refundNo, total, cut(reasonText, 200), refundId, admin.adminId(), by, by).update();
        int seq = jdbc.sql("SELECT cancel_seq FROM payment_cancel WHERE cancel_idempotency_key = ?").param("cancel-" + refundNo)
                .query(Integer.class).single();
        return new Prepared(orderId, orderNo, paymentId, seq, (String) pay.get("pg_payment_key"), "cancel-" + refundNo, total, claimNo, refundNo,
                refundId, reasonText);
    }

    /** 토스 취소를 보내고 결과를 반영 */
    private CancelResult send(Prepared p, long adminId) {
        TossGateway.Result r = toss.cancel(p.paymentId(), p.cancelSeq(), p.paymentKey(), null, p.reason(), p.key());
        String result = tx.execute(st -> apply(p.paymentId(), p.cancelSeq(), r, "ADMIN:" + adminId));
        String message = switch (result) {
            case "DONE" -> "결제를 전액 취소했어요. 카드사에 따라 환불 반영까지 며칠 걸릴 수 있어요";
            case "FAILED" -> "토스가 취소를 거절했어요: " + (r.errorMessage() == null ? r.errorCode() : r.errorMessage()) + ". 결제 확인 화면에서 다시 시도할 수 있어요";
            default -> "토스 응답이 없어 결과를 모르는 상태예요. 결제 확인 화면에서 다시 확인해 주세요";
        };
        return new CancelResult(p.orderNo(), p.claimNo(), p.refundNo(), p.amount(), result, message);
    }

    /**
     * 토스 취소 결과 반영 (트랜잭션 안). DONE이면 T8이 결제·환불을 끝내고, 여기서 클레임을 끝내고 재고 예약을 풀어요.
     * 돌려준 값: DONE / FAILED / UNKNOWN
     */
    private String apply(long paymentId, int cancelSeq, TossGateway.Result r, String by) {
        Map<String, Object> c = jdbc.sql("""
                SELECT c.status, c.refund_id, p.order_id FROM payment_cancel c JOIN payment p ON p.payment_id = c.payment_id
                 WHERE c.payment_id = ? AND c.cancel_seq = ? FOR UPDATE""").params(paymentId, cancelSeq).query().singleRow();
        String status = (String) c.get("status");
        if ("CANCEL_STATUS.DONE".equals(status)) return "DONE";
        if (r.outcome() == TossGateway.Outcome.OK) {
            JsonNode cancels = r.body().get("cancels");
            String txKey = cancels != null && cancels.size() > 0 ? text(cancels.get(cancels.size() - 1), "transactionKey") : null;
            String reasonText = jdbc.sql("SELECT cancel_reason FROM payment_cancel WHERE payment_id = ? AND cancel_seq = ?")
                    .params(paymentId, cancelSeq).query(String.class).single();
            session.set(DbSession.PAYMENT_ACTOR_TYPE, "ADMIN");
            session.set(DbSession.PAYMENT_REASON, cut("결제 취소: " + reasonText, 500));   // 관리자 변경은 이력 사유 필수(PM-62)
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

    /** 환불이 끝났으면: 클레임 상품 → 환불 완료(T21이 주문 상품 취소), 클레임 완료, 재고 예약 해제 */
    private void finishClaims(long refundId, long orderId, String by) {
        String refundStatus = jdbc.sql("SELECT status FROM refund WHERE refund_id = ?").param(refundId).query(String.class).single();
        if (!"REFUND_STATUS.COMPLETED".equals(refundStatus)) return;
        List<Map<String, Object>> cis = jdbc.sql("""
                SELECT DISTINCT ri.claim_id, ri.claim_item_seq, ci.order_item_seq FROM refund_item ri
                  JOIN claim_item ci ON ci.claim_id = ri.claim_id AND ci.claim_item_seq = ri.claim_item_seq
                 WHERE ri.refund_id = ? AND ci.status = 'CLAIM_ITEM_STATUS.APPROVED'""").param(refundId).query().listOfRows();
        List<Long> claims = new ArrayList<>();
        for (var ci : cis) {
            session.set(DbSession.CLAIM_REASON, "결제 취소 환불 완료");
            jdbc.sql("UPDATE claim_item SET status = 'CLAIM_ITEM_STATUS.REFUNDED', updated_by = ? WHERE claim_id = ? AND claim_item_seq = ?")
                    .params(by, ci.get("claim_id"), ci.get("claim_item_seq")).update();
            // 재고 예약 해제 (결제 완료 주문은 T1이 풀지 않아요)
            jdbc.sql("""
                    UPDATE stock_reservation SET status = 'RESERVATION_STATUS.RELEASED', release_reason_type = 'RESERVATION_RELEASE_REASON_TYPE.ITEM_CANCELED',
                           updated_by = ? WHERE order_id = ? AND order_item_seq = ? AND status = 'RESERVATION_STATUS.RESERVED'""")
                    .params(by, orderId, ci.get("order_item_seq")).update();
            long id = ((Number) ci.get("claim_id")).longValue();
            if (!claims.contains(id)) claims.add(id);
        }
        for (long id : claims) {
            long open = jdbc.sql("""
                    SELECT COUNT(*) FROM claim_item WHERE claim_id = ?
                       AND status NOT IN ('CLAIM_ITEM_STATUS.REFUNDED', 'CLAIM_ITEM_STATUS.WITHDRAWN', 'CLAIM_ITEM_STATUS.EXCHANGED', 'CLAIM_ITEM_STATUS.SENT_BACK')""")
                    .param(id).query(Long.class).single();
            if (open == 0) {
                session.set(DbSession.CLAIM_REASON, "결제 취소 환불 완료");
                jdbc.sql("UPDATE claim SET status = 'CLAIM_STATUS.COMPLETED', updated_by = ? WHERE claim_id = ?").params(by, id).update();
            }
        }
    }

    // ================================================================ 결제 확인 화면 (확인 필요 결제·취소)

    public record PendingPayment(String orderNo, String pgOrderNo, String status, long amount, LocalDateTime since, LocalDateTime lastCheckedAt,
                                 String ordererName) {
    }

    public record PendingCancel(String orderNo, int cancelSeq, long paymentId, String status, long amount, String reason, String failCode,
                                String failMessage, int retryCount, LocalDateTime requestedAt, String refundNo) {
    }

    public record PaymentIssues(List<PendingPayment> payments, List<PendingCancel> cancels) {
    }

    @Transactional(readOnly = true)
    public PaymentIssues issues(ActiveAdmin admin) {
        require(admin, AdminOrderService.VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        List<PendingPayment> payments = jdbc.sql("""
                SELECT o.order_no, p.pg_order_no, p.status, p.request_amount, p.unknown_at, p.last_pg_checked_at, oo.orderer_name_masked
                  FROM payment p JOIN orders o ON o.order_id = p.order_id JOIN order_orderer oo ON oo.order_id = o.order_id
                 WHERE p.status = 'PAYMENT_STATUS.UNKNOWN' ORDER BY p.unknown_at LIMIT 200""")
                .query((rs, i) -> new PendingPayment(rs.getString(1), rs.getString(2), AdminOrderService.code(rs.getString(3)), rs.getLong(4),
                        ts(rs.getTimestamp(5)), ts(rs.getTimestamp(6)), rs.getString(7)))
                .list();
        List<PendingCancel> cancels = jdbc.sql("""
                SELECT o.order_no, c.cancel_seq, c.payment_id, c.status, c.cancel_amount, c.cancel_reason, c.fail_code, c.fail_message,
                       c.cancel_retry_count, c.created_at, r.refund_no
                  FROM payment_cancel c JOIN payment p ON p.payment_id = c.payment_id JOIN orders o ON o.order_id = p.order_id
                  LEFT JOIN refund r ON r.refund_id = c.refund_id
                 WHERE c.status IN ('CANCEL_STATUS.UNKNOWN', 'CANCEL_STATUS.FAILED', 'CANCEL_STATUS.REQUESTED')
                   AND NOT EXISTS (SELECT 1 FROM payment_cancel c2 WHERE c2.payment_id = c.payment_id AND c2.cancel_seq > c.cancel_seq)
                 ORDER BY c.created_at LIMIT 200""")
                .query((rs, i) -> new PendingCancel(rs.getString(1), rs.getInt(2), rs.getLong(3), AdminOrderService.code(rs.getString(4)),
                        rs.getLong(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getInt(9), ts(rs.getTimestamp(10)), rs.getString(11)))
                .list();
        return new PaymentIssues(payments, cancels);
    }

    /**
     * 확인 필요·실패한 결제 취소를 다시 보내요. 확인 필요(응답 없음)면 같은 멱등키 → 토스가 같은 결과를 줘요.
     * 실패(거절)면 새 키(-r1~-r3)로 다시 요청해요
     */
    public CancelResult retryCancel(ActiveAdmin admin, long paymentId, int cancelSeq) {
        require(admin, CANCEL_ROLES, "결제 취소는 최고 관리자·고객센터 역할만 할 수 있어요");
        String by = "ADMIN:" + admin.adminId();
        Prepared p;
        try {
            p = tx.execute(st -> {
                session.set(DbSession.ADMIN_ID, admin.adminId());
                Map<String, Object> c = jdbc.sql("""
                        SELECT c.status, c.cancel_idempotency_key, c.cancel_retry_count, c.cancel_amount, c.cancel_reason, c.refund_id, p.pg_payment_key,
                               o.order_id, o.order_no, r.refund_no, (SELECT cl.claim_no FROM refund_item ri JOIN claim cl ON cl.claim_id = ri.claim_id
                                                                     WHERE ri.refund_id = c.refund_id LIMIT 1) AS claim_no
                          FROM payment_cancel c JOIN payment p ON p.payment_id = c.payment_id JOIN orders o ON o.order_id = p.order_id
                          LEFT JOIN refund r ON r.refund_id = c.refund_id
                         WHERE c.payment_id = ? AND c.cancel_seq = ? FOR UPDATE""").params(paymentId, cancelSeq).query().listOfRows().stream()
                        .findFirst().orElseThrow(() -> new BusinessRuleException("결제 취소를 찾을 수 없어요"));
                String status = (String) c.get("status");
                String key = (String) c.get("cancel_idempotency_key");
                if ("CANCEL_STATUS.DONE".equals(status)) throw new BusinessRuleException("이미 취소 완료됐어요");
                int seq = cancelSeq;
                if ("CANCEL_STATUS.FAILED".equals(status)) {
                    // 실패는 끝 상태라(T8) 같은 환불로 새 결제 취소 요청을 만들어요. 새 멱등키 -r1~-r3
                    int count = ((Number) c.get("cancel_retry_count")).intValue();
                    if (count >= 3) throw new BusinessRuleException("다시 시도는 3번까지예요. 토스 관리자 화면에서 확인해 주세요");
                    key = key.replaceAll("-r\\d+$", "") + "-r" + (count + 1);
                    if (c.get("refund_id") != null) {
                        jdbc.sql("UPDATE refund SET status = 'REFUND_STATUS.EXECUTING', updated_by = ? WHERE refund_id = ? AND status = 'REFUND_STATUS.FAILED'")
                                .params(by, c.get("refund_id")).update();
                    }
                    jdbc.sql("""
                            INSERT INTO payment_cancel (payment_id, cancel_seq, cancel_idempotency_key, cancel_retry_count, refund_method_type, cancel_amount,
                                                        cancel_reason_type, cancel_reason, refund_id, requested_by_type, requested_by_id, created_by, updated_by)
                            SELECT payment_id, 0, ?, ?, refund_method_type, cancel_amount, cancel_reason_type, cancel_reason, refund_id,
                                   'PAYMENT_ACTOR_TYPE.ADMIN', ?, ?, ?
                              FROM payment_cancel WHERE payment_id = ? AND cancel_seq = ?""")
                            .params(key, count + 1, admin.adminId(), by, by, paymentId, cancelSeq).update();
                    seq = jdbc.sql("SELECT cancel_seq FROM payment_cancel WHERE cancel_idempotency_key = ?").param(key).query(Integer.class).single();
                } else if (!"CANCEL_STATUS.UNKNOWN".equals(status)) {
                    throw new BusinessRuleException("확인 필요·실패한 결제 취소만 다시 보낼 수 있어요");
                }
                return new Prepared(((Number) c.get("order_id")).longValue(), (String) c.get("order_no"), paymentId, seq,
                        (String) c.get("pg_payment_key"), key, ((Number) c.get("cancel_amount")).longValue(), (String) c.get("claim_no"),
                        (String) c.get("refund_no"), c.get("refund_id") == null ? 0 : ((Number) c.get("refund_id")).longValue(), (String) c.get("cancel_reason"));
            });
        } catch (DataAccessException e) {
            throw new BusinessRuleException(AdminOrderService.dbMessage(e, "결제 취소를 다시 보내지 못했어요"));
        }
        return send(p, admin.adminId());
    }

    /** 확인 필요 결제를 토스에 다시 조회해서 정리 (결제 완료 / 실패 / 아직 모름). 돌려준 값 = 정리 뒤 결제 상태 */
    public String recheckPayment(ActiveAdmin admin, String pgOrderNo) {
        require(admin, CANCEL_ROLES, "결제 확인은 최고 관리자·고객센터 역할만 할 수 있어요");
        Long paymentId = jdbc.sql("SELECT payment_id FROM payment WHERE pg_order_no = ?").param(pgOrderNo).query(Long.class).optional()
                .orElseThrow(() -> new BusinessRuleException("결제를 찾을 수 없어요"));
        payments.recheck(paymentId, com.fashionshop.payment.PaymentService.Actor.admin(admin.adminId()));
        return AdminOrderService.code(jdbc.sql("SELECT status FROM payment WHERE payment_id = ?").param(paymentId).query(String.class).single());
    }

    // ================================================================ 도우미

    /** 환급 기한 = 오늘 + 3법정영업일 (⚠️ 검증 필요: 달력이 "예정" 상태) */
    private String refundDueDate() {
        return jdbc.sql("""
                SELECT DATE_FORMAT(MIN(c2.calendar_date), '%Y-%m-%d') FROM business_calendar c2
                 WHERE c2.is_legal_business_day = 1
                   AND c2.legal_business_day_seq = (SELECT c1.legal_business_day_seq FROM business_calendar c1 WHERE c1.calendar_date = CURDATE()) + 3""")
                .query(String.class).optional().orElseThrow(() -> new IllegalStateException("영업일 달력에 오늘이 없어요"));
    }

    /** 번호 = 머리글자 + 날짜 + 무작위 8자리. 겹치면 다시 뽑아요 */
    private String insertNumbered(String prefix, java.util.function.Consumer<String> insert) {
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

    private static String text(JsonNode n, String field) {
        return n != null && n.hasNonNull(field) ? n.get(field).asString() : null;
    }

    private static String cut(String s, int max) {
        return s == null ? null : s.length() <= max ? s : s.substring(0, max);
    }

    private static LocalDateTime ts(java.sql.Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }
}
