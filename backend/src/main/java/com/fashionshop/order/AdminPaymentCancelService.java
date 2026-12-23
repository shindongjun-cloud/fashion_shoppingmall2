package com.fashionshop.order;

import static com.fashionshop.order.AdminOrderService.requiredReason;
import static com.fashionshop.order.AdminOrderService.require;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;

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
 * 토스 보내기·결과 반영·클레임 마무리는 {@link RefundExecutor}가 해요(고객 취소·반품 환불과 같이 써요).
 * 쿠폰·포인트 몫은 물건마다 나눈 금액이라 그대로 돌려주고, 고객 사유 일부 취소로 쿠폰 조건이 깨지면 반품과 같이 차감해요(BN-61).
 * 출고 완료(집하)된 주문은 반품으로 해요
 */
@Service
public class AdminPaymentCancelService {

    static final Logger log = LoggerFactory.getLogger(AdminPaymentCancelService.class);
    /** 돈을 돌려주는 일: 최고 관리자·고객센터 */
    public static final String CANCEL_ROLES = com.fashionshop.admin.AdminPermissions.PAYMENT_CANCEL;
    public static final Set<String> REASONS = Set.of("CUSTOMER_CANCEL", "SELLER_CANCEL");

    private final JdbcClient jdbc;
    private final DbSession session;
    private final AdminOrderService orders;
    private final com.fashionshop.payment.PaymentService payments;
    private final TransactionTemplate tx;
    private final RefundExecutor refunds;
    private final com.fashionshop.benefit.BenefitService benefits;

    public AdminPaymentCancelService(JdbcClient jdbc, DbSession session, AdminOrderService orders,
                                     com.fashionshop.payment.PaymentService payments, PlatformTransactionManager txm,
                                     RefundExecutor refunds, com.fashionshop.benefit.BenefitService benefits) {
        this.refunds = refunds;
        this.benefits = benefits;
        this.payments = payments;
        this.jdbc = jdbc;
        this.session = session;
        this.orders = orders;
        this.tx = new TransactionTemplate(txm);
    }

    /** result: DONE(취소 완료) / FAILED(토스가 거절, 다시 시도 가능) / UNKNOWN(응답 없음, 확인 필요 화면에서 정리) */
    public record CancelResult(String orderNo, String claimNo, String refundNo, long amount, String result, String message) {
    }

    /** 결제 전액 취소 (관리자): 아직 출고 전인 남은 물건 전부. reasonCode: CUSTOMER_CANCEL(고객 요청) / SELLER_CANCEL(판매자 사정) */
    public CancelResult cancelPaidOrder(ActiveAdmin admin, String orderNo, String reasonCode, String reason) {
        require(admin, CANCEL_ROLES, "결제 취소는 최고 관리자·고객센터 역할만 할 수 있어요");
        if (reasonCode == null || !REASONS.contains(reasonCode)) throw new BusinessRuleException("취소 사유 구분을 골라 주세요");
        String why = requiredReason(reason, "취소 사유");
        String by = "ADMIN:" + admin.adminId();
        // A) 클레임·환불·결제 취소 요청을 한 번에 저장 (DB)
        RefundExecutor.Prepared p;
        try {
            p = tx.execute(st -> {
                session.set(DbSession.ADMIN_ID, admin.adminId());
                long orderId = lockPaidOrder(orderNo);
                // 출고 지시된 상자는 먼저 출고 취소 (포장 완료까지만 돼요. 집하됐으면 cancelOne이 거절)
                for (String s : jdbc.sql("""
                        SELECT shipment_no FROM shipment WHERE order_id = ? AND shipment_type = 'DELIVERY_TYPE.NORMAL'
                           AND status IN ('SHIPMENT_STATUS.INSTRUCTED', 'SHIPMENT_STATUS.PICKING', 'SHIPMENT_STATUS.PACKED')""")
                        .param(orderId).query(String.class).list()) {
                    orders.cancelOne(admin, s, "결제 취소: " + why);
                }
                List<Integer> seqs = jdbc.sql("SELECT order_item_seq FROM order_item WHERE order_id = ? AND status <> 'ORDER_ITEM_STATUS.CANCELED' ORDER BY order_item_seq")
                        .param(orderId).query(Integer.class).list();
                if (seqs.isEmpty()) throw new BusinessRuleException("이미 취소된 주문이에요");
                String reasonText = (reasonCode.equals("SELLER_CANCEL") ? "판매자 사정: " : "고객 요청: ") + why;
                return cancelItems(orderId, seqs, reasonCode, why, reasonText, "ADMIN", admin.adminId(), by, "CLAIM_REQUESTER_TYPE.ADMIN_PROXY",
                        "CLAIM_CHANNEL_TYPE.CS", "CANCEL_REASON_TYPE.ADMIN");
            });
        } catch (DataAccessException e) {
            throw new BusinessRuleException(AdminOrderService.dbMessage(e, "결제 취소를 저장하지 못했어요"));
        }
        // B) 토스 취소 (트랜잭션 밖)
        return send(p, by);
    }

    /** 결제 완료 주문을 잠그고 주문ID. 쿠폰·적립금 주문은 아직 거절 */
    long lockPaidOrder(String orderNo) {
        Map<String, Object> o = jdbc.sql("""
                SELECT order_id, status, coupon_discount_amount, point_used_amount FROM orders WHERE order_no = ? FOR UPDATE""")
                .param(orderNo).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("주문을 찾을 수 없어요"));
        if (!"ORDER_STATUS.PAID".equals(o.get("status"))) throw new BusinessRuleException("결제 완료된 주문만 취소할 수 있어요");
        long orderId = ((Number) o.get("order_id")).longValue();
        long pending = jdbc.sql("""
                SELECT COUNT(*) FROM payment WHERE order_id = ? AND status IN ('PAYMENT_STATUS.IN_PROGRESS', 'PAYMENT_STATUS.UNKNOWN')""")
                .param(orderId).query(Long.class).single();
        if (pending > 0) throw new BusinessRuleException("진행 중이거나 확인 필요인 결제가 있어요. 결제 확인 화면에서 먼저 정리해 주세요");
        long openCancels = jdbc.sql("""
                SELECT COUNT(*) FROM payment_cancel c JOIN payment p ON p.payment_id = c.payment_id
                 WHERE p.order_id = ? AND c.status IN ('CANCEL_STATUS.REQUESTED', 'CANCEL_STATUS.UNKNOWN')""")
                .param(orderId).query(Long.class).single();
        if (openCancels > 0) throw new BusinessRuleException("결과를 기다리는 결제 취소가 있어요. 결제 확인 화면에서 먼저 정리해 주세요");
        return orderId;
    }

    /**
     * 출고 전 물건 취소 (관리자 전액 취소·고객 취소가 같이 써요, 호출하는 쪽 거래 안).
     * 결제 후 취소 클레임(자동 승인, RF-34) → 환불(상품 금액 + 남은 물건이 없으면 배송비) → 결제 취소 요청.
     * 금액은 {@link #cancelCalc}(고객 사유 일부 취소로 쿠폰 조건이 깨지면 차감)
     */
    RefundExecutor.Prepared cancelItems(long orderId, List<Integer> seqs, String reasonCode, String detail, String reasonText, String actorType,
                                        long actorId, String by, String requesterType, String channel, String cancelReasonType) {
        return cancelItems(orderId, seqs, reasonCode, detail, reasonText, actorType, actorId, by, requesterType, channel, cancelReasonType,
                "CLAIM_TYPE.PAID_CANCEL");
    }

    /** claimType: 결제 후 취소(PAID_CANCEL) 또는 판매 후 품절(SOLD_OUT, 신청자·채널 = 시스템) */
    RefundExecutor.Prepared cancelItems(long orderId, List<Integer> seqs, String reasonCode, String detail, String reasonText, String actorType,
                                        long actorId, String by, String requesterType, String channel, String cancelReasonType, String claimType) {
        List<Map<String, Object>> items = jdbc.sql("SELECT order_item_seq, status, payment_amount FROM order_item WHERE order_id = ? ORDER BY order_item_seq")
                .param(orderId).query().listOfRows();
        List<Map<String, Object>> picked = items.stream().filter(i -> seqs.contains(((Number) i.get("order_item_seq")).intValue())).toList();
        if (picked.size() != seqs.size()) throw new BusinessRuleException("이 주문에 없는 상품이 있어요");
        for (var i : picked) {
            if (!List.of("ORDER_ITEM_STATUS.PAID", "ORDER_ITEM_STATUS.PREPARING").contains(i.get("status"))) {
                throw new BusinessRuleException("이미 출고됐거나 취소된 상품이 있어요. 취소는 출고 전 주문만 돼요(출고 뒤에는 반품으로 신청해 주세요)");
            }
        }
        long activeClaims = jdbc.sql("""
                SELECT COUNT(*) FROM claim_item WHERE order_id = ? AND order_item_seq IN (%s)
                   AND status NOT IN ('CLAIM_ITEM_STATUS.REFUNDED', 'CLAIM_ITEM_STATUS.EXCHANGED', 'CLAIM_ITEM_STATUS.WITHDRAWN', 'CLAIM_ITEM_STATUS.SENT_BACK')"""
                .formatted(in(seqs))).param(orderId).query(Long.class).single();
        if (activeClaims > 0) throw new BusinessRuleException("진행 중인 취소·환불이 있어요. 처리가 끝난 뒤 다시 해 주세요(결과를 모르는 취소는 결제 확인 화면에서 정리해요)");
        boolean customer = jdbc.sql("SELECT fault_type FROM claim_reason WHERE claim_reason_code = ?").param(reasonCode).query(String.class).single()
                .equals("FAULT_TYPE.CUSTOMER");
        CancelCalc calc = cancelCalc(orderId, seqs, customer);
        long reasonId = jdbc.sql("SELECT claim_reason_id FROM claim_reason WHERE claim_reason_code = ?").param(reasonCode).query(Long.class).single();
        long systemAdmin = jdbc.sql("SELECT admin_id FROM admin WHERE system_job_code = 'SYSTEM'").query(Long.class).single();
        String dueDate = refunds.refundDueDate("CURDATE()");
        long total = calc.total();
        // 클레임 (결제 후 취소)
        String claimNo = refunds.insertNumbered("C", no -> jdbc.sql("""
                INSERT INTO claim (claim_no, order_id, claim_type, requester_type, requester_id, channel_type, request_detail, quoted_refund_amount,
                                   requested_at, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, NOW(3), ?, ?)""")
                .params(no, orderId, claimType, requesterType, actorId, channel, detail, total, by, by).update());
        long claimId = jdbc.sql("SELECT claim_id FROM claim WHERE claim_no = ?").param(claimNo).query(Long.class).single();
        // 클레임 상품: 물건마다, 결제 후 취소는 자동 승인(RF-34, 판정자 = 시스템 계정)
        for (var i : picked) {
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

        // 환불: 상품 금액(물건마다) + 배송비
        String refundNo = refunds.insertNumbered("R", no -> jdbc.sql("""
                INSERT INTO refund (refund_no, order_id, refund_type, due_base_date, refund_due_date, status, status_changed_at, created_by, updated_by)
                VALUES (?, ?, 'REFUND_TYPE.CLAIM_REFUND', CURDATE(), ?, 'REFUND_STATUS.CALCULATING', NOW(3), ?, ?)""")
                .params(no, orderId, dueDate, by, by).update());
        long refundId = jdbc.sql("SELECT refund_id FROM refund WHERE refund_no = ?").param(refundNo).query(Long.class).single();
        for (var ci : jdbc.sql("SELECT claim_item_seq, refundable_amount FROM claim_item WHERE claim_id = ? ORDER BY claim_item_seq")
                .param(claimId).query().listOfRows()) {
            jdbc.sql("""
                    INSERT INTO refund_item (refund_id, refund_item_seq, order_id, refund_item_type, item_amount, claim_id, claim_item_seq,
                                             item_description, created_by, updated_by)
                    VALUES (?, 0, ?, 'REFUND_ITEM_TYPE.PRODUCT', ?, ?, ?, '상품 금액', ?, ?)""")
                    .params(refundId, orderId, ci.get("refundable_amount"), claimId, ci.get("claim_item_seq"), by, by).update();
        }
        // 상품 말고 줄: 배송비 환불, 쿠폰 차감(고객 사유 조건 미달), 쿠폰 차감 반환
        for (CancelLine l : calc.lines()) {
            if (l.type().equals("PRODUCT")) continue;
            jdbc.sql("""
                    INSERT INTO refund_item (refund_id, refund_item_seq, order_id, refund_item_type, item_amount, coupon_use_seq, item_description,
                                             created_by, updated_by)
                    VALUES (?, 0, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(refundId, orderId, "REFUND_ITEM_TYPE." + l.type(), l.amount(), l.couponUseSeq(), l.label(), by, by).update();
        }
        long refundTotal = jdbc.sql("SELECT refund_total_amount FROM refund WHERE refund_id = ?").param(refundId).query(Long.class).single();
        if (refundTotal != total) throw new IllegalStateException("환불 총액(" + refundTotal + ")이 계산한 금액(" + total + ")과 달라요");
        return refunds.requestCancel(orderId, refundId, claimNo, reasonText, cancelReasonType, actorType, actorId, by);
    }

    public record CancelLine(String type, String label, long amount, Integer couponUseSeq) {
    }

    public record CancelCalc(List<CancelLine> lines, long productTotal, long deductionTotal, long shippingRefund, long total) {
    }

    /**
     * 출고 전 취소 금액: 상품(물건마다 실결제 몫) + 남는 물건이 없으면 낸 배송비(이미 돌려준 것 빼고)
     * − 쿠폰 차감(고객 사유 일부 취소로 남는 물건이 쿠폰 조건 미달, BN-61 반품과 같게, 2026-12-06 사용자 결정)
     * + 쿠폰 차감 반환(앞서 차감했던 남은 물건이 이번에 나가면 그 몫).
     * 출고 전 부분 취소는 배송비를 빼지 않아요(축소 설계 결정)
     */
    public CancelCalc cancelCalc(long orderId, List<Integer> seqs, boolean customer) {
        List<Map<String, Object>> items = jdbc.sql("""
                SELECT order_item_seq, status, payment_amount, coupon_allocated_amount FROM order_item WHERE order_id = ? ORDER BY order_item_seq""")
                .param(orderId).query().listOfRows();
        List<CancelLine> lines = new java.util.ArrayList<>();
        long product = 0;
        long couponShare = 0;
        for (var i : items) {
            if (!seqs.contains(((Number) i.get("order_item_seq")).intValue())) continue;
            product += ((Number) i.get("payment_amount")).longValue();
            couponShare += ((Number) i.get("coupon_allocated_amount")).longValue();
        }
        lines.add(new CancelLine("PRODUCT", "상품 금액", product, null));
        long remaining = items.stream().filter(i -> !List.of("ORDER_ITEM_STATUS.CANCELED", "ORDER_ITEM_STATUS.RETURNED").contains(i.get("status"))
                && !seqs.contains(((Number) i.get("order_item_seq")).intValue())).count();
        long shipping = 0;
        if (remaining == 0) {
            long paid = jdbc.sql("SELECT base_shipping_fee + surcharge_shipping_fee - shipping_discount_amount FROM orders WHERE order_id = ?")
                    .param(orderId).query(Long.class).single();
            long refunded = jdbc.sql("""
                    SELECT IFNULL(SUM(ri.item_amount), 0) FROM refund_item ri JOIN refund r ON r.refund_id = ri.refund_id
                     WHERE ri.order_id = ? AND ri.refund_item_type = 'REFUND_ITEM_TYPE.SHIPPING_FEE_REFUND' AND r.status <> 'REFUND_STATUS.CANCELED'""")
                    .param(orderId).query(Long.class).single();
            shipping = paid - refunded;
            if (shipping > 0) lines.add(new CancelLine("SHIPPING_FEE_REFUND", "배송비 (출고 전 전체 취소)", shipping, null));
        }
        long deduct = 0;
        if (customer) {
            var unmet = benefits.couponUnmet(orderId, seqs);
            if (unmet != null && unmet.deduct() > 0) {
                deduct = Math.min(unmet.deduct(), product);
                if (deduct > 0) lines.add(new CancelLine("COUPON_DEDUCT", "쿠폰 차감(남은 상품이 쿠폰 조건 미달)", -deduct, unmet.couponUseSeq()));
            }
        }
        long couponReturn = 0;
        var claw = benefits.clawbackLeft(orderId);
        if (claw != null) {
            couponReturn = Math.min(couponShare, claw.left());
            if (couponReturn > 0) lines.add(new CancelLine("COUPON_DEDUCT_RETURN", "쿠폰 차감 반환", couponReturn, claw.couponUseSeq()));
        }
        return new CancelCalc(lines, product, deduct, shipping, product + shipping - deduct + couponReturn);
    }

    /** 토스 취소를 보내고 결과 문구를 만들어요 */
    CancelResult send(RefundExecutor.Prepared p, String by) {
        RefundExecutor.Outcome r = refunds.send(p, by);
        String message = switch (r.result()) {
            case "DONE" -> p.full() ? "결제를 전액 취소했어요. 카드사에 따라 환불 반영까지 며칠 걸릴 수 있어요"
                    : "결제를 " + p.amount() + "원 부분 취소했어요. 카드사에 따라 환불 반영까지 며칠 걸릴 수 있어요";
            case "FAILED" -> "토스가 취소를 거절했어요: " + r.tossMessage() + ". 결제 확인 화면에서 다시 시도할 수 있어요";
            case "ACCOUNT_WAIT" -> "토스로 바로 취소할 수 없는 결제라 직접 송금으로 환불해요. 고객에게 계좌를 요청했어요(결제 확인 화면 > 직접 송금)";
            default -> "토스 응답이 없어 결과를 모르는 상태예요. 결제 확인 화면에서 다시 확인해 주세요";
        };
        return new CancelResult(p.orderNo(), p.claimNo(), p.refundNo(), p.amount(), r.result(), message);
    }

    static String in(List<Integer> seqs) {
        return String.join(",", seqs.stream().map(String::valueOf).toList());
    }

    // ================================================================ 결제 확인 화면 (확인 필요 결제·취소)

    public record PendingPayment(String orderNo, String pgOrderNo, String status, long amount, LocalDateTime since, LocalDateTime lastCheckedAt,
                                 String ordererName) {
    }

    public record PendingCancel(String orderNo, int cancelSeq, long paymentId, String status, long amount, String reason, String failCode,
                                String failMessage, int retryCount, LocalDateTime requestedAt, String refundNo, String refundStatus) {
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
                       c.cancel_retry_count, c.created_at, r.refund_no, r.status
                  FROM payment_cancel c JOIN payment p ON p.payment_id = c.payment_id JOIN orders o ON o.order_id = p.order_id
                  LEFT JOIN refund r ON r.refund_id = c.refund_id
                 WHERE c.status IN ('CANCEL_STATUS.UNKNOWN', 'CANCEL_STATUS.FAILED', 'CANCEL_STATUS.REQUESTED')
                   AND NOT EXISTS (SELECT 1 FROM payment_cancel c2 WHERE c2.payment_id = c.payment_id AND c2.cancel_seq > c.cancel_seq)
                   AND (r.refund_id IS NULL OR (r.status <> 'REFUND_STATUS.CANCELED' AND r.account_requested_at IS NULL))   -- 직접 송금으로 바꾼 환불은 계좌 송금 처리에서
                 ORDER BY c.created_at LIMIT 200""")
                .query((rs, i) -> new PendingCancel(rs.getString(1), rs.getInt(2), rs.getLong(3), AdminOrderService.code(rs.getString(4)),
                        rs.getLong(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getInt(9), ts(rs.getTimestamp(10)), rs.getString(11),
                        rs.getString(12) == null ? null : AdminOrderService.code(rs.getString(12))))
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
        RefundExecutor.Prepared p;
        try {
            p = tx.execute(st -> {
                session.set(DbSession.ADMIN_ID, admin.adminId());
                Map<String, Object> c = jdbc.sql("""
                        SELECT c.status, c.cancel_idempotency_key, c.cancel_retry_count, c.cancel_amount, c.cancel_reason, c.refund_id, c.requested_by_type, p.pg_payment_key,
                               o.order_id, o.order_no, r.refund_no, r.status AS refund_status, r.account_requested_at, (SELECT cl.claim_no FROM refund_item ri JOIN claim cl ON cl.claim_id = ri.claim_id
                                                                     WHERE ri.refund_id = c.refund_id LIMIT 1) AS claim_no
                          FROM payment_cancel c JOIN payment p ON p.payment_id = c.payment_id JOIN orders o ON o.order_id = p.order_id
                          LEFT JOIN refund r ON r.refund_id = c.refund_id
                         WHERE c.payment_id = ? AND c.cancel_seq = ? FOR UPDATE""").params(paymentId, cancelSeq).query().listOfRows().stream()
                        .findFirst().orElseThrow(() -> new BusinessRuleException("결제 취소를 찾을 수 없어요"));
                String status = (String) c.get("status");
                String key = (String) c.get("cancel_idempotency_key");
                if ("CANCEL_STATUS.DONE".equals(status)) throw new BusinessRuleException("이미 취소 완료됐어요");
                if ("REFUND_STATUS.CANCELED".equals(c.get("refund_status")) || c.get("account_requested_at") != null) throw new BusinessRuleException("직접 송금으로 바꾼 환불이에요. 환불 관리 > 계좌 송금 처리에서 진행해요");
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
                long amount = ((Number) c.get("cancel_amount")).longValue();
                long cancelable = jdbc.sql("SELECT cancelable_amount + cancel_pending_amount FROM payment WHERE payment_id = ?").param(paymentId)
                        .query(Long.class).single();
                return new RefundExecutor.Prepared(((Number) c.get("order_id")).longValue(), (String) c.get("order_no"), paymentId, seq,
                        (String) c.get("pg_payment_key"), key, amount, (String) c.get("claim_no"), (String) c.get("refund_no"),
                        c.get("refund_id") == null ? 0 : ((Number) c.get("refund_id")).longValue(), (String) c.get("cancel_reason"),
                        "PAYMENT_ACTOR_TYPE.CUSTOMER".equals(c.get("requested_by_type")) ? "CUSTOMER" : "ADMIN", amount >= cancelable, false);
            });
        } catch (DataAccessException e) {
            throw new BusinessRuleException(AdminOrderService.dbMessage(e, "결제 취소를 다시 보내지 못했어요"));
        }
        return send(p, by);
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

    private static LocalDateTime ts(java.sql.Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }
}
