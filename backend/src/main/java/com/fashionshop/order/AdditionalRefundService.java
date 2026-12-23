package com.fashionshop.order;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.admin.AdminPermissions;
import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 판정 변경 뒤 추가 환불 (RF-120, RF-79). 고객 사유로 환불을 마친 반품을 나중에 판매자 사유로 바꾸면(예: 고객 이의 인용)
 * 처음 환불에서 뺀 반품 배송비·처음 편도를 돌려줘요.
 * <ol>
 * <li>제안(관리자 A): 확정 사유를 판매자 사유로 바꾸고(판정 변경 이력, T21) "추가 환불"을 계산 중으로 만들어요. 금액 = 원래 환불의 배송비 차감 합(줄여서 입력 가능)</li>
 * <li>승인(관리자 B, A와 다른 사람): 관리자 조정 항목(+)을 넣고(조정 승인자 = B, RF-79) 토스 부분 취소(안 되면 직접 송금)</li>
 * </ol>
 */
@Service
public class AdditionalRefundService {

    static final List<String> FEE_TYPES = List.of("REFUND_ITEM_TYPE.RETURN_FEE_DEDUCT", "REFUND_ITEM_TYPE.FIRST_LEG_DEDUCT",
            "REFUND_ITEM_TYPE.EXCHANGE_FEE_DEDUCT", "REFUND_ITEM_TYPE.BOUNCE_FEE_DEDUCT");

    private final JdbcClient jdbc;
    private final DbSession session;
    private final RefundExecutor refunds;
    private final AdminPaymentCancelService cancels;
    private final OrderNotifier notifier;
    private final TransactionTemplate tx;

    public AdditionalRefundService(JdbcClient jdbc, DbSession session, RefundExecutor refunds, AdminPaymentCancelService cancels,
                                   OrderNotifier notifier, PlatformTransactionManager txm) {
        this.jdbc = jdbc;
        this.session = session;
        this.refunds = refunds;
        this.cancels = cancels;
        this.notifier = notifier;
        this.tx = new TransactionTemplate(txm);
    }

    public record Pending(String refundNo, String orderNo, String claimNo, String originalRefundNo, long amount, String proposedBy,
                          LocalDateTime proposedAt, String reason) {
    }

    /** 승인 대기 추가 환불 (계산 중 + 항목 없음) */
    @Transactional(readOnly = true)
    public List<Pending> pending(ActiveAdmin admin) {
        require(admin);
        return jdbc.sql("""
                SELECT r.refund_no, o.order_no,
                       (SELECT c.claim_no FROM refund_item ri JOIN claim c ON c.claim_id = ri.claim_id WHERE ri.refund_id = orig.refund_id AND ri.claim_id IS NOT NULL LIMIT 1),
                       orig.refund_no, r.refund_total_amount,
                       (SELECT a.admin_name FROM admin a WHERE CONCAT('ADMIN:', a.admin_id) = r.created_by), r.created_at,
                       (SELECT m.memo_content FROM order_admin_memo m WHERE m.order_id = r.order_id AND m.memo_content LIKE CONCAT('[추가 환불] ', r.refund_no, '%')
                         ORDER BY m.memo_seq DESC LIMIT 1)
                  FROM refund r JOIN orders o ON o.order_id = r.order_id JOIN refund orig ON orig.refund_id = r.original_refund_id
                 WHERE r.refund_type = 'REFUND_TYPE.ADDITIONAL' AND r.status = 'REFUND_STATUS.CALCULATING'
                   AND NOT EXISTS (SELECT 1 FROM refund_item x WHERE x.refund_id = r.refund_id)
                 ORDER BY r.refund_id""")
                .query((rs, i) -> new Pending(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5), rs.getString(6),
                        rs.getTimestamp(7).toLocalDateTime(), rs.getString(8)))
                .list();
    }

    /**
     * 제안: 환불 완료된 클레임 상품의 확정 사유를 판매자 사유로 바꾸고 추가 환불(계산 중)을 만들어요.
     * amount가 null이면 원래 환불의 배송비 차감 전부. 돌려준 값 = 추가 환불 번호
     */
    public String propose(ActiveAdmin admin, String claimNo, int claimItemSeq, String reasonCode, Long amount, String memo) {
        require(admin);
        String why = memo == null ? "" : memo.strip();
        if (why.isEmpty()) throw new BusinessRuleException("판정을 바꾸는 이유(이의 인용 내용 등)를 적어 주세요");
        String by = "ADMIN:" + admin.adminId();
        try {
            return tx.execute(st -> {
                session.set(DbSession.ADMIN_ID, admin.adminId());
                Map<String, Object> ci = jdbc.sql("""
                        SELECT ci.claim_id, ci.order_id, ci.status, ci.item_action_type, cr.fault_type
                          FROM claim_item ci JOIN claim c ON c.claim_id = ci.claim_id
                          JOIN claim_reason cr ON cr.claim_reason_id = COALESCE(ci.confirmed_reason_id, ci.request_reason_id)
                         WHERE c.claim_no = ? AND ci.claim_item_seq = ? FOR UPDATE""").params(claimNo, claimItemSeq).query().listOfRows().stream()
                        .findFirst().orElseThrow(() -> new BusinessRuleException("클레임 상품을 찾을 수 없어요"));
                if (!"CLAIM_ITEM_STATUS.REFUNDED".equals(ci.get("status"))) throw new BusinessRuleException("환불을 마친 반품 상품만 추가 환불할 수 있어요");
                if (!"FAULT_TYPE.CUSTOMER".equals(ci.get("fault_type"))) throw new BusinessRuleException("이미 판매자 사유로 확정된 상품이에요");
                long claimId = ((Number) ci.get("claim_id")).longValue();
                long orderId = ((Number) ci.get("order_id")).longValue();
                Long reasonId = jdbc.sql("""
                        SELECT claim_reason_id FROM claim_reason WHERE claim_reason_code = ? AND fault_type <> 'FAULT_TYPE.CUSTOMER'
                           AND applicable_action_type IN ('CLAIM_ACTION_TYPE.RETURN_EXCHANGE', 'CLAIM_ACTION_TYPE.BOUNCE_REFUND')""")
                        .param(reasonCode == null ? "" : reasonCode).query(Long.class).optional()
                        .orElseThrow(() -> new BusinessRuleException("판매자 사유를 골라 주세요(불량·오배송·정보 상이 등)"));
                // 원래 환불: 이 클레임 상품의 상품 금액을 돌려준 완료 환불
                Map<String, Object> orig = jdbc.sql("""
                        SELECT r.refund_id, r.refund_no FROM refund r JOIN refund_item ri ON ri.refund_id = r.refund_id
                         WHERE ri.claim_id = ? AND ri.claim_item_seq = ? AND ri.refund_item_type = 'REFUND_ITEM_TYPE.PRODUCT'
                           AND r.refund_type = 'REFUND_TYPE.CLAIM_REFUND' AND r.status = 'REFUND_STATUS.COMPLETED' ORDER BY r.refund_id DESC LIMIT 1""")
                        .params(claimId, claimItemSeq).query().listOfRows().stream().findFirst()
                        .orElseThrow(() -> new BusinessRuleException("이 상품의 완료된 클레임 환불이 없어요"));
                long origId = ((Number) orig.get("refund_id")).longValue();
                long open = jdbc.sql("""
                        SELECT COUNT(*) FROM refund WHERE original_refund_id = ? AND refund_type = 'REFUND_TYPE.ADDITIONAL'
                           AND status NOT IN ('REFUND_STATUS.COMPLETED', 'REFUND_STATUS.CANCELED')""").param(origId).query(Long.class).single();
                if (open > 0) throw new BusinessRuleException("이 환불에 진행 중인 추가 환불이 있어요");
                long deducted = -jdbc.sql("SELECT IFNULL(SUM(item_amount), 0) FROM refund_item WHERE refund_id = ? AND refund_item_type IN (%s)"
                        .formatted(String.join(",", FEE_TYPES.stream().map(t -> "'" + t + "'").toList()))).param(origId).query(Long.class).single();
                long given = jdbc.sql("""
                        SELECT IFNULL(SUM(refund_total_amount), 0) FROM refund WHERE original_refund_id = ? AND refund_type = 'REFUND_TYPE.ADDITIONAL'
                           AND status = 'REFUND_STATUS.COMPLETED'""").param(origId).query(Long.class).single();
                long max = deducted - given;
                if (max <= 0) throw new BusinessRuleException("원래 환불에서 뺀 배송비가 없어 돌려줄 금액이 없어요");
                long value = amount == null ? max : amount;
                if (value <= 0 || value > max) throw new BusinessRuleException(String.format("추가 환불 금액은 1원 ~ %,d원(원래 환불에서 뺀 배송비)이에요", max));
                session.set(DbSession.CLAIM_REASON, ClaimService.cut("판정 변경(추가 환불): " + why, 500));
                jdbc.sql("UPDATE claim_item SET confirmed_reason_id = ?, judged_at = NOW(3), judged_by_id = ?, updated_by = ? WHERE claim_id = ? AND claim_item_seq = ?")
                        .params(reasonId, admin.adminId(), by, claimId, claimItemSeq).update();
                String due = refunds.refundDueDate("CURDATE()");
                String no = refunds.insertNumbered("R", n -> jdbc.sql("""
                        INSERT INTO refund (refund_no, order_id, refund_type, original_refund_id, refund_total_amount, due_base_date, refund_due_date,
                                            status, status_changed_at, created_by, updated_by)
                        VALUES (?, ?, 'REFUND_TYPE.ADDITIONAL', ?, ?, CURDATE(), ?, 'REFUND_STATUS.CALCULATING', NOW(3), ?, ?)""")
                        .params(n, orderId, origId, value, due, by, by).update());
                memo(orderId, claimId, String.format("[추가 환불] %s %,d원 제안 (원래 환불 %s, %s-%d 판매자 사유로 변경): %s", no, value, orig.get("refund_no"),
                        claimNo, claimItemSeq, why), admin.adminId(), by);
                return no;
            });
        } catch (DataAccessException e) {
            throw new BusinessRuleException(AdminOrderService.dbMessage(e, "추가 환불을 저장하지 못했어요"));
        }
    }

    /** 승인: 제안한 관리자와 다른 사람. 관리자 조정 항목을 넣고 토스 부분 취소(안 되면 직접 송금)까지 */
    public AdminPaymentCancelService.CancelResult approve(ActiveAdmin admin, String refundNo) {
        require(admin);
        String by = "ADMIN:" + admin.adminId();
        RefundExecutor.Prepared p;
        try {
            p = tx.execute(st -> {
                session.set(DbSession.ADMIN_ID, admin.adminId());
                Map<String, Object> r = jdbc.sql("""
                        SELECT refund_id, order_id, original_refund_id, refund_total_amount, status, created_by FROM refund
                         WHERE refund_no = ? AND refund_type = 'REFUND_TYPE.ADDITIONAL' FOR UPDATE""").param(refundNo).query().listOfRows().stream()
                        .findFirst().orElseThrow(() -> new BusinessRuleException("추가 환불을 찾을 수 없어요"));
                if (!"REFUND_STATUS.CALCULATING".equals(r.get("status"))) throw new BusinessRuleException("승인 대기인 추가 환불이 아니에요");
                if (by.equals(r.get("created_by"))) throw new BusinessRuleException("제안한 관리자는 승인할 수 없어요 (RF-79)");
                long refundId = ((Number) r.get("refund_id")).longValue();
                long orderId = ((Number) r.get("order_id")).longValue();
                long amount = ((Number) r.get("refund_total_amount")).longValue();
                Map<String, Object> link = jdbc.sql("""
                        SELECT claim_id, claim_item_seq FROM refund_item WHERE refund_id = ? AND refund_item_type = 'REFUND_ITEM_TYPE.PRODUCT' LIMIT 1""")
                        .param(r.get("original_refund_id")).query().singleRow();
                jdbc.sql("""
                        INSERT INTO refund_item (refund_id, refund_item_seq, order_id, refund_item_type, item_amount, claim_id, claim_item_seq,
                                                 adjustment_approved_by_id, item_description, created_by, updated_by)
                        VALUES (?, 0, ?, 'REFUND_ITEM_TYPE.ADMIN_ADJUST', ?, ?, ?, ?, '판정 변경: 반품 배송비 돌려드림', ?, ?)""")
                        .params(refundId, orderId, amount, link.get("claim_id"), link.get("claim_item_seq"), admin.adminId(), r.get("created_by"), by).update();
                long claimId = ((Number) link.get("claim_id")).longValue();
                String claimNo = jdbc.sql("SELECT claim_no FROM claim WHERE claim_id = ?").param(claimId).query(String.class).single();
                memo(orderId, claimId, String.format("[추가 환불] %s %,d원 승인", refundNo, amount), admin.adminId(), by);
                return refunds.requestCancel(orderId, refundId, claimNo, "추가 환불 " + refundNo, "CANCEL_REASON_TYPE.CLAIM_REFUND", "ADMIN", admin.adminId(), by);
            });
        } catch (DataAccessException e) {
            throw new BusinessRuleException(AdminOrderService.dbMessage(e, "추가 환불을 승인하지 못했어요"));
        }
        AdminPaymentCancelService.CancelResult result = cancels.send(p, by);
        if ("DONE".equals(result.result())) {
            tx.executeWithoutResult(st -> notifier.claim(p.orderId(),
                    jdbc.sql("SELECT claim_id FROM claim WHERE claim_no = ?").param(p.claimNo()).query(Long.class).single(), "REFUND_DONE", by));
        }
        notifier.dispatchPending(by);
        return result;
    }

    /** 반려: 제안을 취소해요(확정 사유는 그대로 두고, 필요하면 판정을 다시 해요) */
    @Transactional
    public void reject(ActiveAdmin admin, String refundNo, String reason) {
        require(admin);
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) throw new BusinessRuleException("반려 사유를 적어 주세요");
        session.set(DbSession.ADMIN_ID, admin.adminId());
        String by = "ADMIN:" + admin.adminId();
        Map<String, Object> r = jdbc.sql("""
                SELECT refund_id, order_id, status FROM refund WHERE refund_no = ? AND refund_type = 'REFUND_TYPE.ADDITIONAL' FOR UPDATE""")
                .param(refundNo).query().listOfRows().stream().findFirst().orElseThrow(() -> new BusinessRuleException("추가 환불을 찾을 수 없어요"));
        if (!"REFUND_STATUS.CALCULATING".equals(r.get("status"))) throw new BusinessRuleException("승인 대기인 추가 환불이 아니에요");
        jdbc.sql("UPDATE refund SET status = 'REFUND_STATUS.CANCELED', updated_by = ? WHERE refund_id = ?").params(by, r.get("refund_id")).update();
        memo(((Number) r.get("order_id")).longValue(), null, "[추가 환불] " + refundNo + " 반려: " + why, admin.adminId(), by);
    }

    private void memo(long orderId, Long claimId, String text, long adminId, String by) {
        jdbc.sql("""
                INSERT INTO order_admin_memo (order_id, memo_seq, target_claim_id, memo_type, memo_content, written_by_admin_id, destroy_scheduled_at, created_by, updated_by)
                SELECT ?, IFNULL(MAX(memo_seq), 0) + 1, ?, ?, ?, ?, NOW(3) + INTERVAL 3 YEAR, ?, ?
                  FROM order_admin_memo WHERE order_id = ?""")
                .params(orderId, claimId, claimId == null ? "MEMO_TYPE.ETC" : "MEMO_TYPE.CLAIM_REFUND", ClaimService.cut(text, 2000), adminId, by, by, orderId)
                .update();
    }

    private static void require(ActiveAdmin admin) {
        if (admin == null || !admin.can(AdminPermissions.CLAIM_JUDGE)) throw new BusinessRuleException("추가 환불은 클레임 판정 권한이 있어야 해요");
    }
}
