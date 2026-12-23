package com.fashionshop.order;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminPermissions;
import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 직접 송금 환불과 지연배상금 (설계 08 표 6 환불의 계좌·송금 칸, RF-69·73·75·115, PM-68·142).
 * <ul>
 * <li>언제: 토스로 취소할 수 없을 때 — 부분 취소가 안 되는 결제의 일부 환불(PM-68), 한 번 직접 송금한 결제(PM-142),
 * 토스가 취소를 거절한 환불(관리자가 "직접 송금으로 바꾸기"), 지연배상금</li>
 * <li>흐름: 계좌 대기(고객에게 계좌 요청, 7일마다 재요청 최대 3번) → 고객이 본인 명의 계좌 입력(예금주 = 회원 이름이어야 "일치")
 * → 실행 대기 → 승인(권한 + 한도) → 다른 관리자가 송금 후 이체 번호 기록 → 완료. 계좌 원문은 송금 + 30일에 지워요(표시값은 5년)</li>
 * <li>지연배상금: 환불이 환급 기한보다 늦게 끝나면(고객이 계좌를 늦게 준 기간은 빼고) 연 15% 일할 배상금 환불을 자동으로 만들어요</li>
 * </ul>
 * ⚠️ 검증 필요: 예금주 확인은 실제 은행 조회가 아니라 회원 이름과 비교만 해요(은행 조회 API 계약 필요). 지연배상 이율·기간 계산은 법률 검토 필요
 */
@Service
public class RefundTransferService {

    static final int REQUEST_EVERY_DAYS = 7;
    static final int MAX_REQUESTS = 3;
    static final int DELETE_AFTER_DAYS = 30;
    static final BigDecimal DELAY_RATE = new BigDecimal("0.15");

    private final JdbcClient jdbc;
    private final DbSession session;
    private final CryptoService crypto;
    private final OrderNotifier notifier;
    private final org.springframework.beans.factory.ObjectProvider<RefundExecutor> refunds;

    public RefundTransferService(JdbcClient jdbc, DbSession session, CryptoService crypto, OrderNotifier notifier,
                                 org.springframework.beans.factory.ObjectProvider<RefundExecutor> refunds) {
        this.jdbc = jdbc;
        this.session = session;
        this.crypto = crypto;
        this.notifier = notifier;
        this.refunds = refunds;
    }

    // ================================================================ 1. 직접 송금으로 보내기

    /** 토스로 취소할 수 없는 환불인가 (PM-142: 직접 송금한 결제, PM-68: 부분 취소 불가 결제의 일부 환불) */
    boolean needsDirect(long paymentId, long amount) {
        Map<String, Object> p = jdbc.sql("""
                SELECT p.is_partial_cancelable, p.cancelable_amount,
                       (SELECT COUNT(*) FROM payment_cancel c WHERE c.payment_id = p.payment_id
                           AND c.refund_method_type = 'REFUND_METHOD_TYPE.DIRECT_TRANSFER' AND c.status = 'CANCEL_STATUS.DONE') AS direct
                  FROM payment p WHERE p.payment_id = ?""").param(paymentId).query().singleRow();
        if (((Number) p.get("direct")).longValue() > 0) return true;
        return !truthy(p.get("is_partial_cancelable")) && amount < ((Number) p.get("cancelable_amount")).longValue();
    }

    /** 계산 중인 환불을 계좌 대기로 + 고객에게 계좌 요청 (호출하는 쪽 거래 안) */
    void toAccountWait(long refundId, String by) {
        Map<String, Object> r = jdbc.sql("SELECT order_id, status FROM refund WHERE refund_id = ? FOR UPDATE").param(refundId).query().singleRow();
        if (!"REFUND_STATUS.CALCULATING".equals(r.get("status"))) throw new BusinessRuleException("계산 중인 환불만 직접 송금으로 보낼 수 있어요");
        jdbc.sql("""
                UPDATE refund SET status = 'REFUND_STATUS.ACCOUNT_WAIT', account_requested_at = NOW(3), account_request_count = 1, updated_by = ?
                 WHERE refund_id = ?""").params(by, refundId).update();
        notifier.refundAccountRequest(((Number) r.get("order_id")).longValue(), today(), by);
    }

    /**
     * 토스가 취소를 거절한 환불(실패)을 직접 송금으로 바꾸기 (관리자, 결제 확인 화면).
     * 새 환불을 만들지 않고 그 환불 그대로 계좌를 요청해요(T23: 실패 → 실행 중이 가능해서 송금 기록 때 실행 중 → 완료).
     * 항목을 옮기지 않으니 처음 편도 차감(주문당 1줄)·상품 금액 합(RF-118)도 그대로예요
     */
    @Transactional
    public String convertFailed(ActiveAdmin admin, String refundNo, String reason) {
        requirePermission(admin, AdminPermissions.PAYMENT_CANCEL, "직접 송금 전환은 결제 취소 권한이 있어야 해요");
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) throw new BusinessRuleException("바꾸는 사유를 적어 주세요");
        String by = actor(admin);
        Map<String, Object> r = jdbc.sql("SELECT refund_id, order_id, status, account_requested_at FROM refund WHERE refund_no = ? FOR UPDATE")
                .param(refundNo).query().listOfRows().stream().findFirst().orElseThrow(() -> new BusinessRuleException("환불을 찾을 수 없어요"));
        if (!"REFUND_STATUS.FAILED".equals(r.get("status"))) throw new BusinessRuleException("토스 취소가 실패한 환불만 직접 송금으로 바꿀 수 있어요");
        if (r.get("account_requested_at") != null) throw new BusinessRuleException("이미 직접 송금으로 바꿨어요");
        long refundId = ((Number) r.get("refund_id")).longValue();
        long orderId = ((Number) r.get("order_id")).longValue();
        long open = jdbc.sql("SELECT COUNT(*) FROM payment_cancel WHERE refund_id = ? AND status IN ('CANCEL_STATUS.REQUESTED', 'CANCEL_STATUS.UNKNOWN')")
                .param(refundId).query(Long.class).single();
        if (open > 0) throw new BusinessRuleException("결과를 모르는 토스 취소가 있어요. 먼저 '다시 보내기'로 결과를 확인해 주세요");
        jdbc.sql("UPDATE refund SET account_requested_at = NOW(3), account_request_count = 1, updated_by = ? WHERE refund_id = ?").params(by, refundId).update();
        notifier.refundAccountRequest(orderId, today(), by);
        memo(orderId, "[직접 송금] 환불 " + refundNo + "의 토스 취소가 실패해 직접 송금으로 바꿨어요(고객에게 계좌 요청). 사유: " + why, admin.adminId(), by);
        return refundNo;
    }

    /** 계좌를 기다리는 환불: 계좌 대기, 또는 직접 송금으로 바꾼 실패 환불(계좌 요청됨·아직 못 받음) */
    static final String WAITING_ACCOUNT = """
            (r.status = 'REFUND_STATUS.ACCOUNT_WAIT'
             OR (r.status = 'REFUND_STATUS.FAILED' AND r.account_requested_at IS NOT NULL AND r.account_received_at IS NULL))""";

    /** 송금할 수 있는 환불: 실행 대기, 또는 계좌를 받은(예금주 일치) 직접 송금 전환 실패 환불 */
    private static boolean readyToSend(Map<String, Object> r) {
        return "REFUND_STATUS.EXECUTE_WAIT".equals(r.get("status"))
                || ("REFUND_STATUS.FAILED".equals(r.get("status")) && r.get("account_requested_at") != null && r.get("account_received_at") != null);
    }

    // ================================================================ 2. 고객 계좌

    public record AccountNeeded(String refundNo, String orderNo, String refundType, long amount, LocalDateTime requestedAt, int requestCount,
                                String holderResult, String bankCode, String accountMasked) {
    }

    /** 내가 계좌를 넣어야 하는 환불 (회원). 불일치였으면 다시 넣을 수 있어요 */
    @Transactional(readOnly = true)
    public List<AccountNeeded> pendingFor(long memberId) {
        return jdbc.sql("""
                SELECT r.refund_no, o.order_no, SUBSTRING_INDEX(r.refund_type, '.', -1), r.refund_total_amount, r.account_requested_at, r.account_request_count,
                       SUBSTRING_INDEX(r.holder_check_result_type, '.', -1), SUBSTRING_INDEX(r.bank_code, '.', -1), r.account_no_masked
                  FROM refund r JOIN orders o ON o.order_id = r.order_id
                 WHERE o.customer_id = ? AND """ + WAITING_ACCOUNT + " ORDER BY r.refund_id")
                .param(memberId).query((rs, i) -> new AccountNeeded(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4),
                        rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toLocalDateTime(), rs.getInt(6), rs.getString(7), rs.getString(8), rs.getString(9)))
                .list();
    }

    /** 계좌 입력: 예금주가 회원 이름과 같으면 "일치" → 실행 대기. 다르면 "불일치"로 남기고 다시 넣게 해요 */
    @Transactional
    public String submitAccount(long memberId, String refundNo, String bankCode, String accountNo, String holder) {
        Map<String, Object> r = jdbc.sql("""
                SELECT r.refund_id, r.status, o.customer_id, (""" + WAITING_ACCOUNT + ") AS waiting"
                + " FROM refund r JOIN orders o ON o.order_id = r.order_id WHERE r.refund_no = ? FOR UPDATE")
                .param(refundNo).query().listOfRows().stream().findFirst().orElseThrow(() -> new BusinessRuleException("환불을 찾을 수 없어요"));
        if (r.get("customer_id") == null || ((Number) r.get("customer_id")).longValue() != memberId) throw new BusinessRuleException("환불을 찾을 수 없어요");
        if (!truthy(r.get("waiting"))) throw new BusinessRuleException("계좌를 기다리는 환불이 아니에요");
        String bank = bankCode == null ? "" : bankCode.strip();
        long okBank = jdbc.sql("SELECT COUNT(*) FROM common_code WHERE code_group_id = 'BANK' AND code_value = ? AND status = 'ACTIVE'").param(bank).query(Long.class).single();
        if (okBank == 0) throw new BusinessRuleException("은행을 골라 주세요");
        String digits = accountNo == null ? "" : accountNo.replaceAll("[\\s-]", "");
        if (!digits.matches("[0-9]{8,16}")) throw new BusinessRuleException("계좌번호는 숫자 8~16자리예요");
        String name = holder == null ? "" : holder.strip();
        if (name.isEmpty() || name.length() > 30) throw new BusinessRuleException("예금주 이름을 적어 주세요");
        byte[] memberName = jdbc.sql("SELECT name_encrypted FROM customer_privacy WHERE customer_id = ?").param(memberId).query(byte[].class).optional().orElse(null);
        boolean match = memberName != null && crypto.decrypt(memberName).replace(" ", "").equals(name.replace(" ", ""));
        String by = "CUSTOMER:" + memberId;
        long refundId = ((Number) r.get("refund_id")).longValue();
        jdbc.sql("""
                UPDATE refund SET bank_code = ?, account_no_encrypted = ?, account_no_masked = ?, account_holder_encrypted = ?,
                       holder_check_result_type = ?, holder_checked_at = NOW(3), account_received_at = IF(?, NOW(3), NULL), updated_by = ?
                 WHERE refund_id = ?""")
                .params("BANK." + bank, crypto.encrypt(digits), maskAccount(digits), crypto.encrypt(name),
                        match ? "HOLDER_CHECK_RESULT_TYPE.MATCHED" : "HOLDER_CHECK_RESULT_TYPE.MISMATCHED", match, by, refundId).update();
        if (!match) return "MISMATCHED";
        // 계좌 대기 → 실행 대기. 직접 송금으로 바꾼 실패 환불은 실패 그대로(송금 기록 때 실패 → 실행 중)
        if ("REFUND_STATUS.ACCOUNT_WAIT".equals(r.get("status"))) {
            jdbc.sql("UPDATE refund SET status = 'REFUND_STATUS.EXECUTE_WAIT', updated_by = ? WHERE refund_id = ?").params(by, refundId).update();
        }
        return "MATCHED";
    }

    // ================================================================ 3. 관리자 승인·송금

    public record TransferRow(String refundNo, String orderNo, String refundType, String originalRefundNo, long amount, String status,
                              LocalDateTime requestedAt, int requestCount, String bank, String accountMasked, String holderResult,
                              String approvedBy, String executedBy, String referenceNo, LocalDateTime transferredAt, LocalDate dueDate, int delayDays) {
    }

    /** 직접 송금 목록: 계좌 대기·실행 대기·실행 중 + 최근 30일 완료 */
    @Transactional(readOnly = true)
    public List<TransferRow> list(ActiveAdmin admin) {
        if (admin == null || !(admin.can(AdminPermissions.REFUND_TRANSFER) || admin.can(AdminPermissions.REFUND_TRANSFER_APPROVE) || admin.can(AdminPermissions.ORDER_VIEW))) {
            throw new BusinessRuleException("직접 송금은 주문 보기·송금 권한이 있어야 볼 수 있어요");
        }
        return jdbc.sql("""
                SELECT r.refund_no, o.order_no, SUBSTRING_INDEX(r.refund_type, '.', -1), orig.refund_no, r.refund_total_amount,
                       CASE WHEN r.status = 'REFUND_STATUS.FAILED' AND r.account_received_at IS NULL THEN 'ACCOUNT_WAIT'
                            WHEN r.status = 'REFUND_STATUS.FAILED' THEN 'EXECUTE_WAIT' ELSE SUBSTRING_INDEX(r.status, '.', -1) END,
                       r.account_requested_at, r.account_request_count, (SELECT cc.admin_code_name FROM common_code cc WHERE cc.code_id = r.bank_code),
                       r.account_no_masked, SUBSTRING_INDEX(r.holder_check_result_type, '.', -1),
                       (SELECT a.admin_name FROM admin a WHERE a.admin_id = r.transfer_approved_by_id),
                       (SELECT a.admin_name FROM admin a WHERE a.admin_id = r.transfer_executed_by_id),
                       r.transfer_reference_no, r.transferred_at, r.refund_due_date, r.delay_days
                  FROM refund r JOIN orders o ON o.order_id = r.order_id LEFT JOIN refund orig ON orig.refund_id = r.original_refund_id
                 WHERE r.status IN ('REFUND_STATUS.ACCOUNT_WAIT', 'REFUND_STATUS.EXECUTE_WAIT', 'REFUND_STATUS.EXECUTING')
                    OR (r.status = 'REFUND_STATUS.FAILED' AND r.account_requested_at IS NOT NULL)
                    OR (r.transferred_at >= NOW(3) - INTERVAL 30 DAY)
                 ORDER BY FIELD(r.status, 'REFUND_STATUS.EXECUTE_WAIT', 'REFUND_STATUS.ACCOUNT_WAIT', 'REFUND_STATUS.EXECUTING') DESC, r.refund_id DESC
                 LIMIT 200""")
                .query((rs, i) -> new TransferRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5), rs.getString(6),
                        ts(rs.getTimestamp(7)), rs.getInt(8), rs.getString(9), rs.getString(10), rs.getString(11), rs.getString(12), rs.getString(13),
                        rs.getString(14), ts(rs.getTimestamp(15)), rs.getDate(16) == null ? null : rs.getDate(16).toLocalDate(), rs.getInt(17)))
                .list();
    }

    /** 승인: 실행 대기 환불, 승인 권한 + 금액 ≤ 내 역할 한도(AD-68). 실행자와 다른 사람이어야 해요 */
    @Transactional
    public void approve(ActiveAdmin admin, String refundNo) {
        requirePermission(admin, AdminPermissions.REFUND_TRANSFER_APPROVE, "직접 송금 승인 권한이 있어야 해요");
        Map<String, Object> r = lock(refundNo);
        if (!readyToSend(r)) throw new BusinessRuleException("계좌를 받은(실행 대기) 환불만 승인해요");
        long amount = ((Number) r.get("refund_total_amount")).longValue();
        long limit = admin.limit(AdminPermissions.REFUND_TRANSFER_APPROVE).longValue();
        if (amount > limit) throw new BusinessRuleException(String.format("%,d원은 내 역할의 승인 한도(%,d원)를 넘어요 (AD-68)", amount, limit));
        if (r.get("transfer_approved_by_id") != null) throw new BusinessRuleException("이미 승인했어요");
        jdbc.sql("UPDATE refund SET transfer_approved_by_id = ?, updated_by = ? WHERE refund_id = ?")
                .params(admin.adminId(), actor(admin), r.get("refund_id")).update();
    }

    /**
     * 송금 기록: 승인한 사람과 다른 관리자가 실제로 보낸 뒤 이체 번호를 넣어요(RF-115).
     * 클레임 환불·추가 환불은 결제 취소(직접 송금) 행을 만들어 완료(T8 → T23), 지연배상금은 송금 4칸으로 바로 완료
     */
    @Transactional
    public void execute(ActiveAdmin admin, String refundNo, String referenceNo) {
        requirePermission(admin, AdminPermissions.REFUND_TRANSFER, "직접 송금 실행 권한이 있어야 해요");
        String ref = referenceNo == null ? "" : referenceNo.strip();
        if (ref.isEmpty() || ref.length() > 50) throw new BusinessRuleException("은행 이체 번호를 적어 주세요 (50자까지)");
        Map<String, Object> r = lock(refundNo);
        if (!readyToSend(r)) throw new BusinessRuleException("실행 대기인 환불만 송금 기록을 해요");
        if (r.get("transfer_approved_by_id") == null) throw new BusinessRuleException("먼저 다른 관리자가 승인해야 해요");
        if (((Number) r.get("transfer_approved_by_id")).longValue() == admin.adminId()) throw new BusinessRuleException("승인한 관리자는 송금 기록을 할 수 없어요 (RF-115)");
        if (!"HOLDER_CHECK_RESULT_TYPE.MATCHED".equals(r.get("holder_check_result_type"))) throw new BusinessRuleException("예금주가 확인된 계좌가 없어요");
        String by = actor(admin);
        long refundId = ((Number) r.get("refund_id")).longValue();
        long orderId = ((Number) r.get("order_id")).longValue();
        long amount = ((Number) r.get("refund_total_amount")).longValue();
        boolean delay = "REFUND_TYPE.DELAY_COMPENSATION".equals(r.get("refund_type"));
        jdbc.sql("UPDATE refund SET status = 'REFUND_STATUS.EXECUTING', updated_by = ? WHERE refund_id = ?").params(by, refundId).update();
        jdbc.sql("""
                UPDATE refund SET transfer_executed_by_id = ?, transfer_reference_no = ?, transferred_at = NOW(3),
                       account_delete_due_date = CURDATE() + INTERVAL ? DAY, updated_by = ? WHERE refund_id = ?""")
                .params(admin.adminId(), ref, DELETE_AFTER_DAYS, by, refundId).update();
        if (delay) {
            jdbc.sql("UPDATE refund SET status = 'REFUND_STATUS.COMPLETED', updated_by = ? WHERE refund_id = ?").params(by, refundId).update();
            memo(orderId, "[지연배상금] " + refundNo + String.format(" %,d원 송금 완료 (이체 번호 %s)", amount, ref), admin.adminId(), by);
            return;
        }
        Map<String, Object> pay = jdbc.sql("""
                SELECT payment_id, cancelable_amount FROM payment
                 WHERE order_id = ? AND status IN ('PAYMENT_STATUS.DONE', 'PAYMENT_STATUS.PARTIAL_CANCELED') FOR UPDATE""")
                .param(orderId).query().listOfRows().stream().findFirst().orElseThrow(() -> new BusinessRuleException("환불할 완료 결제가 없어요"));
        long paymentId = ((Number) pay.get("payment_id")).longValue();
        if (amount > ((Number) pay.get("cancelable_amount")).longValue()) throw new BusinessRuleException("송금 금액이 결제의 취소 가능 금액보다 커요");
        String key = "transfer-" + refundNo;
        jdbc.sql("""
                INSERT INTO payment_cancel (payment_id, cancel_seq, cancel_idempotency_key, refund_method_type, cancel_amount, cancel_reason_type,
                                            cancel_reason, refund_id, requested_by_type, requested_by_id, created_by, updated_by)
                VALUES (?, 0, ?, 'REFUND_METHOD_TYPE.DIRECT_TRANSFER', ?, 'CANCEL_REASON_TYPE.CLAIM_REFUND', ?, ?, 'PAYMENT_ACTOR_TYPE.ADMIN', ?, ?, ?)""")
                .params(paymentId, key, amount, "직접 송금 " + refundNo, refundId, admin.adminId(), by, by).update();
        session.set(DbSession.PAYMENT_ACTOR_TYPE, "ADMIN");
        session.set(DbSession.PAYMENT_REASON, "직접 송금 " + refundNo + " (이체 번호 " + ref + ")");
        jdbc.sql("""
                UPDATE payment_cancel SET status = 'CANCEL_STATUS.DONE', canceled_at = NOW(3), pg_cancel_key = ?, updated_by = ?
                 WHERE cancel_idempotency_key = ?""").params(cut("transfer-" + ref, 200), by, key).update();
        refunds.getObject().finishClaims(refundId, orderId, by);
        for (Long claimId : jdbc.sql("SELECT DISTINCT claim_id FROM refund_item WHERE refund_id = ? AND claim_id IS NOT NULL").param(refundId).query(Long.class).list()) {
            notifier.claim(orderId, claimId, "REFUND_DONE", by);
        }
    }

    // ================================================================ 4. 지연배상금 (환불이 끝날 때)

    /**
     * 끝난 환불이 환급 기한보다 늦었으면: 지연 일수 기록 + 지연배상금 환불(연 15% 일할, 1원 미만 버림) 만들기 (호출하는 쪽 거래 안).
     * 지연 일수 = 완료일 − 환급 기한 − 고객 사정 기간(계좌 요청 ~ 받은 날). 한 환불에 배상금은 한 번만
     */
    void afterCompleted(long refundId, String by) {
        Map<String, Object> r = jdbc.sql("""
                SELECT order_id, refund_type, status, refund_total_amount, refund_due_date,
                       DATEDIFF(DATE(completed_at), refund_due_date) - IFNULL(DATEDIFF(account_received_at, account_requested_at), 0) AS late,
                       bank_code, account_no_encrypted, account_no_masked, account_holder_encrypted, holder_check_result_type, holder_checked_at
                  FROM refund WHERE refund_id = ?""").param(refundId).query().singleRow();
        if (!"REFUND_STATUS.COMPLETED".equals(r.get("status")) || "REFUND_TYPE.DELAY_COMPENSATION".equals(r.get("refund_type"))) return;
        if (r.get("refund_due_date") == null || r.get("late") == null) return;
        int late = ((Number) r.get("late")).intValue();
        if (late <= 0) return;
        jdbc.sql("UPDATE refund SET delay_days = ?, updated_by = ? WHERE refund_id = ?").params(late, by, refundId).update();
        long base = ((Number) r.get("refund_total_amount")).longValue();
        long amount = BigDecimal.valueOf(base).multiply(DELAY_RATE).multiply(BigDecimal.valueOf(late))
                .divide(BigDecimal.valueOf(365), 0, RoundingMode.DOWN).longValue();
        if (amount < 1) return;
        long exists = jdbc.sql("SELECT COUNT(*) FROM refund WHERE original_refund_id = ? AND refund_type = 'REFUND_TYPE.DELAY_COMPENSATION'")
                .param(refundId).query(Long.class).single();
        if (exists > 0) return;
        long orderId = ((Number) r.get("order_id")).longValue();
        String no = refunds.getObject().insertNumbered("R", n -> jdbc.sql("""
                INSERT INTO refund (refund_no, order_id, refund_type, original_refund_id, status, status_changed_at, created_by, updated_by)
                VALUES (?, ?, 'REFUND_TYPE.DELAY_COMPENSATION', ?, 'REFUND_STATUS.CALCULATING', NOW(3), ?, ?)""")
                .params(n, orderId, refundId, by, by).update());
        long id = jdbc.sql("SELECT refund_id FROM refund WHERE refund_no = ?").param(no).query(Long.class).single();
        jdbc.sql("""
                INSERT INTO refund_item (refund_id, refund_item_seq, order_id, refund_item_type, item_amount, item_description, created_by, updated_by)
                VALUES (?, 0, ?, 'REFUND_ITEM_TYPE.DELAY_COMPENSATION', ?, ?, ?, ?)""")
                .params(id, orderId, amount, String.format("지연배상금: %,d원 × 연 15%% × %d일 ÷ 365", base, late), by, by).update();
        boolean haveAccount = r.get("account_no_encrypted") != null && "HOLDER_CHECK_RESULT_TYPE.MATCHED".equals(r.get("holder_check_result_type"));
        if (haveAccount) {   // 직접 송금으로 끝난 환불이면 그 계좌로
            jdbc.sql("""
                    UPDATE refund SET bank_code = ?, account_no_encrypted = ?, account_no_masked = ?, account_holder_encrypted = ?,
                           holder_check_result_type = 'HOLDER_CHECK_RESULT_TYPE.MATCHED', holder_checked_at = ?, updated_by = ? WHERE refund_id = ?""")
                    .params(r.get("bank_code"), r.get("account_no_encrypted"), r.get("account_no_masked"), r.get("account_holder_encrypted"),
                            r.get("holder_checked_at"), by, id).update();
            jdbc.sql("UPDATE refund SET status = 'REFUND_STATUS.EXECUTE_WAIT', updated_by = ? WHERE refund_id = ?").params(by, id).update();
        } else {
            toAccountWait(id, by);
        }
    }

    // ================================================================ 5. 정기 작업

    /** 계좌 재요청: 계좌 대기이고 마지막 요청 + 7일이 지났으면 다시(최대 3번). 3번째 + 7일이 지나면 관리자 메모(한 번) */
    public int rerequestDue(String by) {
        int n = 0;
        for (var r : jdbc.sql("""
                SELECT r.refund_id, r.refund_no, r.order_id, r.account_request_count FROM refund r
                 WHERE """ + WAITING_ACCOUNT + " AND r.account_requested_at IS NOT NULL"
                + " AND r.account_requested_at + INTERVAL (r.account_request_count * ?) DAY <= NOW(3)")
                .param(REQUEST_EVERY_DAYS).query().listOfRows()) {
            long refundId = ((Number) r.get("refund_id")).longValue();
            long orderId = ((Number) r.get("order_id")).longValue();
            int count = ((Number) r.get("account_request_count")).intValue();
            if (count < MAX_REQUESTS) {
                jdbc.sql("UPDATE refund SET account_request_count = account_request_count + 1, updated_by = ? WHERE refund_id = ?").params(by, refundId).update();
                notifier.refundAccountRequest(orderId, today(), by);
                n++;
            } else {
                String text = "[직접 송금] 환불 " + r.get("refund_no") + ": 계좌를 3번 요청했지만 받지 못했어요. 고객에게 연락해 주세요";
                long has = jdbc.sql("SELECT COUNT(*) FROM order_admin_memo WHERE order_id = ? AND memo_content = ?").params(orderId, text).query(Long.class).single();
                if (has == 0) {
                    memo(orderId, text, jdbc.sql("SELECT admin_id FROM admin WHERE system_job_code = 'SYSTEM'").query(Long.class).single(), by);
                    n++;
                }
            }
        }
        return n;
    }

    /** 송금 + 30일 지난 계좌 원문 지우기 (표시값·은행은 대금 지급 기록이라 남겨요) */
    public int destroyDue(String by) {
        return jdbc.sql("""
                UPDATE refund SET account_no_encrypted = NULL, account_holder_encrypted = NULL, updated_by = ?
                 WHERE account_delete_due_date < CURDATE() AND (account_no_encrypted IS NOT NULL OR account_holder_encrypted IS NOT NULL)""")
                .param(by).update();
    }

    // ================================================================ 도우미

    private Map<String, Object> lock(String refundNo) {
        return jdbc.sql("""
                SELECT refund_id, order_id, refund_type, status, refund_total_amount, transfer_approved_by_id, holder_check_result_type,
                       account_requested_at, account_received_at
                  FROM refund WHERE refund_no = ? FOR UPDATE""").param(refundNo).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("환불을 찾을 수 없어요"));
    }

    private void memo(long orderId, String text, long adminId, String by) {
        jdbc.sql("""
                INSERT INTO order_admin_memo (order_id, memo_seq, memo_type, memo_content, written_by_admin_id, destroy_scheduled_at, created_by, updated_by)
                SELECT ?, IFNULL(MAX(memo_seq), 0) + 1, 'MEMO_TYPE.ETC', ?, ?, NOW(3) + INTERVAL 3 YEAR, ?, ?
                  FROM order_admin_memo WHERE order_id = ?""").params(orderId, cut(text, 2000), adminId, by, by, orderId).update();
    }

    private String actor(ActiveAdmin admin) {
        session.set(DbSession.ADMIN_ID, admin.adminId());
        return "ADMIN:" + admin.adminId();
    }

    private LocalDate today() {
        return jdbc.sql("SELECT CURDATE()").query(LocalDate.class).single();
    }

    /** 계좌 표시값: 앞 3자리·뒤 3자리만 (예: 110*****789) */
    static String maskAccount(String digits) {
        if (digits.length() <= 6) return "*".repeat(digits.length());
        return digits.substring(0, 3) + "*".repeat(digits.length() - 6) + digits.substring(digits.length() - 3);
    }

    private static void requirePermission(ActiveAdmin admin, String permission, String message) {
        if (admin == null || !admin.can(permission)) throw new BusinessRuleException(message);
    }

    private static LocalDateTime ts(java.sql.Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }

    private static boolean truthy(Object v) {
        return v instanceof Boolean b ? b : v instanceof Number n && n.intValue() != 0;
    }

    private static String cut(String s, int max) {
        return s == null ? null : s.length() <= max ? s : s.substring(0, max);
    }
}
