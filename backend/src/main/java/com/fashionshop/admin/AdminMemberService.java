package com.fashionshop.admin;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminCustomerService.Page;
import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 고객 관리 화면용 조회 (카페24 "고객 관리 · 주문 회원 조회 · 회원 접속 관리" 참고). 읽기만 해요.
 * 화면에는 가린 값(name_masked 등)만 보여요(AD-75). 볼 수 있는 역할은 고객 화면과 같아요(최고 관리자·고객센터).
 * 설계에서 뺀 것(회원 등급·휴면·성별·나이·지역)은 넣지 않아요.
 */
@Service
public class AdminMemberService {

    private static final int PAGE_SIZE = 20;

    private final JdbcClient jdbc;

    public AdminMemberService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ================================================================ 고객 현황

    public record Recent(long memberId, String name, String email, String loginTypes, LocalDateTime joinedAt) {
    }

    /** today*: 오늘, month*: 이번 달(지금 시각까지만 셈 — 데모 고객 중 가입일이 미래인 행이 있어서). 방문 = 로그인 세션을 만든 회원 수(중복 제외) */
    public record Overview(long todayJoined, long todayVisited, long todayWithdrawn, long monthJoined, long monthVisited, long monthWithdrawn,
                           long total, long active, long suspended, long withdrawRequested, List<Recent> recent) {
    }

    @Transactional(readOnly = true)
    public Overview overview(ActiveAdmin admin) {
        require(admin);
        Map<String, Object> m = jdbc.sql("""
                SELECT (SELECT COUNT(*) FROM member WHERE created_at >= CURDATE() AND created_at <= NOW(3)) AS tj,
                       (SELECT COUNT(DISTINCT customer_id) FROM session WHERE session_type = 'SESSION_TYPE.LOGIN' AND created_at >= CURDATE()) AS tv,
                       (SELECT COUNT(*) FROM member_withdrawal WHERE status = 'WITHDRAWAL_STATUS.DONE' AND updated_at >= CURDATE()) AS tw,
                       (SELECT COUNT(*) FROM member WHERE created_at >= DATE_FORMAT(CURDATE(), '%Y-%m-01') AND created_at <= NOW(3)) AS mj,
                       (SELECT COUNT(DISTINCT customer_id) FROM session WHERE session_type = 'SESSION_TYPE.LOGIN' AND created_at >= DATE_FORMAT(CURDATE(), '%Y-%m-01')) AS mv,
                       (SELECT COUNT(*) FROM member_withdrawal WHERE status = 'WITHDRAWAL_STATUS.DONE' AND updated_at >= DATE_FORMAT(CURDATE(), '%Y-%m-01')) AS mw,
                       (SELECT COUNT(*) FROM member) AS total,
                       (SELECT COUNT(*) FROM member WHERE status = 'MEMBER_STATUS.ACTIVE') AS active,
                       (SELECT COUNT(*) FROM member WHERE status = 'MEMBER_STATUS.SUSPENDED') AS suspended,
                       (SELECT COUNT(*) FROM member WHERE status = 'MEMBER_STATUS.WITHDRAW_REQUESTED') AS wr""").query().singleRow();
        List<Recent> recent = jdbc.sql("""
                SELECT m.member_id, p.name_masked, p.email_masked,
                       (SELECT GROUP_CONCAT(REPLACE(l.login_method_type, 'LOGIN_METHOD_TYPE.', '') ORDER BY l.login_method_id SEPARATOR ', ')
                          FROM login_method l WHERE l.member_id = m.member_id) AS lt, m.created_at
                  FROM member m JOIN customer_privacy p ON p.customer_id = m.member_id
                 WHERE m.created_at <= NOW(3)
                 ORDER BY m.created_at DESC, m.member_id DESC LIMIT 10""")
                .query((rs, i) -> new Recent(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), ts(rs.getTimestamp(5))))
                .list();
        return new Overview(n(m, "tj"), n(m, "tv"), n(m, "tw"), n(m, "mj"), n(m, "mv"), n(m, "mw"),
                n(m, "total"), n(m, "active"), n(m, "suspended"), n(m, "wr"), recent);
    }

    // ================================================================ 주문 회원 조회

    public record OrderMemberRow(long memberId, String name, String email, String status, LocalDateTime lastOrderAt, String lastOrderNo,
                                 long orders, long paid, long refunded, String methods) {
    }

    /** 기간 안에 결제한 회원별 합계. 금액·건수 범위로 거를 수 있어요 */
    @Transactional(readOnly = true)
    public Page<OrderMemberRow> orderMembers(ActiveAdmin admin, LocalDate from, LocalDate to, Long minPaid, Long maxPaid,
                                             Integer minOrders, Integer maxOrders, String sort, int page) {
        require(admin);
        LocalDate t = to == null ? LocalDate.now() : to;
        LocalDate f = from == null ? t.minusDays(29) : from;
        if (f.isAfter(t)) throw new BusinessRuleException("시작일이 끝일보다 뒤예요");
        if (f.plusDays(366).isBefore(t)) throw new BusinessRuleException("주문 기간은 1년까지 볼 수 있어요");
        StringBuilder having = new StringBuilder(" HAVING 1 = 1");
        List<Object> hp = new ArrayList<>();
        if (minPaid != null) { having.append(" AND paid >= ?"); hp.add(minPaid); }
        if (maxPaid != null) { having.append(" AND paid <= ?"); hp.add(maxPaid); }
        if (minOrders != null) { having.append(" AND orders >= ?"); hp.add(minOrders); }
        if (maxOrders != null) { having.append(" AND orders <= ?"); hp.add(maxOrders); }
        String order = switch (sort == null ? "" : sort) {
            case "PAID_DESC" -> "paid DESC";
            case "ORDERS_DESC" -> "orders DESC, paid DESC";
            default -> "last_paid DESC";
        };
        String base = """
                SELECT o.customer_id, MAX(o.paid_at) AS last_paid, COUNT(*) AS orders, SUM(o.final_payment_amount) AS paid,
                       SUBSTRING_INDEX(GROUP_CONCAT(o.order_no ORDER BY o.paid_at DESC SEPARATOR ','), ',', 1) AS last_no,
                       SUM((SELECT IFNULL(SUM(c.cancel_amount), 0) FROM payment_cancel c JOIN payment pm ON pm.payment_id = c.payment_id
                             WHERE pm.order_id = o.order_id AND c.status = 'CANCEL_STATUS.DONE')) AS refunded,
                       GROUP_CONCAT(DISTINCT (SELECT REPLACE(pm.method_type, 'PAYMENT_METHOD_TYPE.', '') FROM payment pm
                                               WHERE pm.order_id = o.order_id ORDER BY pm.payment_id DESC LIMIT 1)) AS methods
                  FROM orders o JOIN member m ON m.member_id = o.customer_id
                 WHERE o.paid_at >= ? AND o.paid_at < ? + INTERVAL 1 DAY
                 GROUP BY o.customer_id""" + having;
        List<Object> params = new ArrayList<>(List.of(f, t));
        params.addAll(hp);
        long total = jdbc.sql("SELECT COUNT(*) FROM (" + base + ") x").params(params).query(Long.class).single();
        int p = Math.max(1, page);
        List<Object> lp = new ArrayList<>(params);
        lp.add(PAGE_SIZE);
        lp.add((p - 1) * PAGE_SIZE);
        List<OrderMemberRow> items = jdbc.sql("SELECT x.*, cp.name_masked, cp.email_masked, mm.status FROM (" + base + ") x"
                        + " JOIN member mm ON mm.member_id = x.customer_id LEFT JOIN customer_privacy cp ON cp.customer_id = x.customer_id"
                        + " ORDER BY " + order + ", x.customer_id DESC LIMIT ? OFFSET ?")
                .params(lp).query().listOfRows().stream()
                .map(r -> new OrderMemberRow(n(r, "customer_id"), (String) r.get("name_masked"), (String) r.get("email_masked"),
                        code((String) r.get("status")), dt(r.get("last_paid")), (String) r.get("last_no"), n(r, "orders"), n(r, "paid"),
                        n(r, "refunded"), (String) r.get("methods")))
                .toList();
        return new Page<>(items, p, PAGE_SIZE, total, (int) Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE));
    }

    // ================================================================ 회원 접속 기록

    public record LoginRow(long sessionId, long memberId, String name, String email, String loginType, String ipMasked, LocalDateTime at,
                           String status, boolean remember) {
    }

    /** 로그인 세션 목록 (끝난 세션은 3개월 보관, C-100). 회원번호·IP(가린 값 앞부분)·기간으로 찾아요 */
    @Transactional(readOnly = true)
    public Page<LoginRow> logins(ActiveAdmin admin, Long memberId, String ip, LocalDate from, LocalDate to, int page) {
        require(admin);
        LocalDate t = to == null ? LocalDate.now() : to;
        LocalDate f = from == null ? t : from;
        if (f.isAfter(t)) throw new BusinessRuleException("시작일이 끝일보다 뒤예요");
        if (f.plusDays(93).isBefore(t)) throw new BusinessRuleException("접속 기록은 3개월까지만 남아 있어요");
        StringBuilder where = new StringBuilder(" WHERE s.session_type = 'SESSION_TYPE.LOGIN' AND s.created_at >= ? AND s.created_at < ? + INTERVAL 1 DAY");
        List<Object> params = new ArrayList<>(List.of(f, t));
        if (memberId != null) { where.append(" AND s.customer_id = ?"); params.add(memberId); }
        if (ip != null && !ip.isBlank()) { where.append(" AND s.ip_masked LIKE ?"); params.add(ip.strip() + "%"); }
        long total = jdbc.sql("SELECT COUNT(*) FROM session s" + where).params(params).query(Long.class).single();
        int p = Math.max(1, page);
        List<Object> lp = new ArrayList<>(params);
        lp.add(PAGE_SIZE);
        lp.add((p - 1) * PAGE_SIZE);
        List<LoginRow> items = jdbc.sql("""
                SELECT s.session_id, s.customer_id, cp.name_masked, cp.email_masked, REPLACE(s.login_method_type, 'LOGIN_METHOD_TYPE.', ''),
                       s.ip_masked, s.created_at, REPLACE(s.status, 'SESSION_STATUS.', ''), s.is_remember_login
                  FROM session s LEFT JOIN customer_privacy cp ON cp.customer_id = s.customer_id""" + where
                        + " ORDER BY s.created_at DESC, s.session_id DESC LIMIT ? OFFSET ?")
                .params(lp)
                .query((rs, i) -> new LoginRow(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
                        ts(rs.getTimestamp(7)), rs.getString(8), rs.getBoolean(9)))
                .list();
        return new Page<>(items, p, PAGE_SIZE, total, (int) Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE));
    }

    // ================================================================ 도우미

    private static void require(ActiveAdmin admin) {
        if (admin == null || !AdminCustomerService.CUSTOMER_ROLES.contains(admin.roleCode())) {
            throw new BusinessRuleException("고객 정보는 최고 관리자·고객센터 역할만 볼 수 있어요");
        }
    }

    private static long n(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v == null ? 0 : ((Number) v).longValue();
    }

    private static String code(String full) {
        return full == null ? null : full.substring(full.indexOf('.') + 1);
    }

    private static LocalDateTime ts(java.sql.Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }

    private static LocalDateTime dt(Object o) {
        return o instanceof java.sql.Timestamp t ? t.toLocalDateTime() : (LocalDateTime) o;
    }
}
