package com.fashionshop.order;

import static com.fashionshop.order.AdminOrderService.VIEW_ROLES;
import static com.fashionshop.order.AdminOrderService.require;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminCustomerService.Page;
import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 환불 관리 · 결제(카드) 취소 조회 (카페24 "환불 관리 · 관리자 환불 관리 · 카드 취소 조회" 참고). 읽기만 해요.
 * 환불 실행·재시도는 기존 화면(취소·환불, 결제 확인)에서 해요. 계좌는 가린 값만.
 */
@Service
public class AdminRefundQueryService {

    private static final int PAGE_SIZE = 20;

    private final JdbcClient jdbc;

    public AdminRefundQueryService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record RefundRow(String refundNo, String orderNo, String ordererName, String refundType, String status, long amount,
                            long pgCanceled, String method, String bankName, String accountMasked, LocalDate dueDate, int delayDays,
                            LocalDateTime createdAt, LocalDateTime completedAt, String claimNo) {
    }

    public record RefundCounts(long all, long before, long done, long transfer, long canceled) {
    }

    public record RefundPage(Page<RefundRow> page, RefundCounts counts) {
    }

    /**
     * @param tab ALL / BEFORE(환불 전: 계산·계좌 대기·실행 대기·실행 중·실패) / DONE(완료) / TRANSFER(직접 송금 = 계좌가 있는 환불) / CANCELED
     * 기간 = 환불 접수일(만든 날)
     */
    @Transactional(readOnly = true)
    public RefundPage refunds(ActiveAdmin admin, LocalDate from, LocalDate to, String tab, String keyword, int page) {
        require(admin, VIEW_ROLES, "환불은 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        LocalDate t = to == null ? LocalDate.now() : to;
        LocalDate f = from == null ? t.minusDays(29) : from;
        if (f.isAfter(t)) throw new BusinessRuleException("시작일이 끝일보다 뒤예요");
        StringBuilder where = new StringBuilder(" WHERE r.created_at >= ? AND r.created_at < ? + INTERVAL 1 DAY");
        List<Object> params = new ArrayList<>(List.of(f, t));
        String k = keyword == null ? "" : keyword.strip();
        if (!k.isEmpty()) {
            String like = k.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            where.append(" AND (r.refund_no LIKE ? OR o.order_no LIKE ?)");
            params.add(like);
            params.add(like);
        }
        String base = " FROM refund r JOIN orders o ON o.order_id = r.order_id" + where;
        var c = jdbc.sql("""
                SELECT COUNT(*) AS a,
                       SUM(r.status IN ('REFUND_STATUS.CALCULATING','REFUND_STATUS.ACCOUNT_WAIT','REFUND_STATUS.EXECUTE_WAIT','REFUND_STATUS.EXECUTING',
                                        'REFUND_STATUS.FAILED','REFUND_STATUS.PARTIAL_FAILED')) AS b,
                       SUM(r.status = 'REFUND_STATUS.COMPLETED') AS d, SUM(r.account_no_masked IS NOT NULL) AS tr, SUM(r.status = 'REFUND_STATUS.CANCELED') AS cc""" + base)
                .params(params).query().singleRow();
        RefundCounts counts = new RefundCounts(n(c.get("a")), n(c.get("b")), n(c.get("d")), n(c.get("tr")), n(c.get("cc")));
        String tabWhere = switch (tab == null ? "ALL" : tab) {
            case "BEFORE" -> " AND r.status IN ('REFUND_STATUS.CALCULATING','REFUND_STATUS.ACCOUNT_WAIT','REFUND_STATUS.EXECUTE_WAIT','REFUND_STATUS.EXECUTING',"
                    + "'REFUND_STATUS.FAILED','REFUND_STATUS.PARTIAL_FAILED')";
            case "DONE" -> " AND r.status = 'REFUND_STATUS.COMPLETED'";
            case "TRANSFER" -> " AND r.account_no_masked IS NOT NULL";
            case "CANCELED" -> " AND r.status = 'REFUND_STATUS.CANCELED'";
            default -> "";
        };
        long total = jdbc.sql("SELECT COUNT(*)" + base + tabWhere).params(params).query(Long.class).single();
        int p = Math.max(1, page);
        List<Object> lp = new ArrayList<>(params);
        lp.add(PAGE_SIZE);
        lp.add((p - 1) * PAGE_SIZE);
        List<RefundRow> rows = jdbc.sql("""
                SELECT r.refund_no, o.order_no, (SELECT cp.name_masked FROM customer_privacy cp WHERE cp.customer_id = o.customer_id) AS orderer,
                       (SELECT admin_code_name FROM common_code WHERE code_id = r.refund_type) AS type_name,
                       (SELECT admin_code_name FROM common_code WHERE code_id = r.status) AS status_name, r.refund_total_amount,
                       (SELECT IFNULL(SUM(pc.cancel_amount), 0) FROM payment_cancel pc WHERE pc.refund_id = r.refund_id AND pc.status = 'CANCEL_STATUS.DONE') AS pg_done,
                       (SELECT COUNT(*) FROM payment_cancel pc WHERE pc.refund_id = r.refund_id) AS pg_rows,
                       (SELECT admin_code_name FROM common_code WHERE code_id = r.bank_code) AS bank_name, r.account_no_masked,
                       r.refund_due_date, r.delay_days, r.created_at, r.completed_at,
                       (SELECT cl.claim_no FROM refund_item ri JOIN claim cl ON cl.claim_id = ri.claim_id WHERE ri.refund_id = r.refund_id LIMIT 1) AS claim_no
                """ + base + tabWhere + " ORDER BY r.created_at DESC, r.refund_id DESC LIMIT ? OFFSET ?")
                .params(lp)
                .query((rs, i) -> new RefundRow(rs.getString("refund_no"), rs.getString("order_no"), rs.getString("orderer"), rs.getString("type_name"),
                        rs.getString("status_name"), rs.getLong("refund_total_amount"), rs.getLong("pg_done"),
                        rs.getString("account_no_masked") != null ? "계좌 송금" : rs.getLong("pg_rows") > 0 ? "결제 취소" : "-",
                        rs.getString("bank_name"), rs.getString("account_no_masked"),
                        rs.getObject("refund_due_date") == null ? null : rs.getDate("refund_due_date").toLocalDate(), rs.getInt("delay_days"),
                        ts(rs.getTimestamp("created_at")), ts(rs.getTimestamp("completed_at")), rs.getString("claim_no")))
                .list();
        return new RefundPage(new Page<>(rows, p, PAGE_SIZE, total, (int) Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE)), counts);
    }

    public record CancelRow(LocalDateTime paidAt, LocalDateTime canceledAt, String orderNo, String ordererName, String paymentKeyMasked,
                            String method, long amount, String reasonType, String reason, String status, String requestedBy, String refundNo) {
    }

    /** 결제 취소(토스 취소 1건 = 1줄). 기간 = 취소 요청일 */
    @Transactional(readOnly = true)
    public Page<CancelRow> paymentCancels(ActiveAdmin admin, LocalDate from, LocalDate to, String keyword, int page) {
        require(admin, VIEW_ROLES, "결제 취소는 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        LocalDate t = to == null ? LocalDate.now() : to;
        LocalDate f = from == null ? t.minusDays(29) : from;
        if (f.isAfter(t)) throw new BusinessRuleException("시작일이 끝일보다 뒤예요");
        StringBuilder where = new StringBuilder(" WHERE pc.created_at >= ? AND pc.created_at < ? + INTERVAL 1 DAY");
        List<Object> params = new ArrayList<>(List.of(f, t));
        String k = keyword == null ? "" : keyword.strip();
        if (!k.isEmpty()) {
            where.append(" AND o.order_no LIKE ?");
            params.add(k.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        String base = " FROM payment_cancel pc JOIN payment pm ON pm.payment_id = pc.payment_id JOIN orders o ON o.order_id = pm.order_id" + where;
        long total = jdbc.sql("SELECT COUNT(*)" + base).params(params).query(Long.class).single();
        int p = Math.max(1, page);
        List<Object> lp = new ArrayList<>(params);
        lp.add(PAGE_SIZE);
        lp.add((p - 1) * PAGE_SIZE);
        List<CancelRow> rows = jdbc.sql("""
                SELECT o.paid_at, COALESCE(pc.canceled_at, pc.created_at) AS cat, o.order_no,
                       (SELECT cp.name_masked FROM customer_privacy cp WHERE cp.customer_id = o.customer_id) AS orderer, pm.pg_payment_key,
                       (SELECT admin_code_name FROM common_code WHERE code_id = pm.method_type) AS method, pc.cancel_amount,
                       (SELECT admin_code_name FROM common_code WHERE code_id = pc.cancel_reason_type) AS reason_type, pc.cancel_reason,
                       (SELECT admin_code_name FROM common_code WHERE code_id = pc.status) AS status_name, pc.requested_by_type, pc.requested_by_id,
                       (SELECT r.refund_no FROM refund r WHERE r.refund_id = pc.refund_id) AS refund_no
                """ + base + " ORDER BY pc.created_at DESC, pc.payment_id DESC, pc.cancel_seq DESC LIMIT ? OFFSET ?")
                .params(lp)
                .query((rs, i) -> new CancelRow(ts(rs.getTimestamp("paid_at")), ts(rs.getTimestamp("cat")), rs.getString("order_no"),
                        rs.getString("orderer"), mask(rs.getString("pg_payment_key")), rs.getString("method"), rs.getLong("cancel_amount"),
                        rs.getString("reason_type"), rs.getString("cancel_reason"), rs.getString("status_name"),
                        requester(rs.getString("requested_by_type"), rs.getObject("requested_by_id") == null ? null : rs.getLong("requested_by_id")),
                        rs.getString("refund_no")))
                .list();
        return new Page<>(rows, p, PAGE_SIZE, total, (int) Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE));
    }

    /** 결제 키는 앞 6자 + 뒤 4자만 (전체는 결제사 화면에서) */
    private static String mask(String key) {
        if (key == null) return null;
        return key.length() <= 12 ? key.charAt(0) + "…" : key.substring(0, 6) + "…" + key.substring(key.length() - 4);
    }

    private String requester(String type, Long id) {
        if (type == null) return "-";
        if (type.endsWith(".ADMIN") && id != null) {
            return jdbc.sql("SELECT admin_name FROM admin WHERE admin_id = ?").param(id).query(String.class).optional().orElse("관리자");
        }
        return jdbc.sql("SELECT admin_code_name FROM common_code WHERE code_id = ?").param(type).query(String.class).optional().orElse(type);
    }

    private static long n(Object o) {
        return o == null ? 0 : ((Number) o).longValue();
    }

    private static LocalDateTime ts(java.sql.Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }
}
