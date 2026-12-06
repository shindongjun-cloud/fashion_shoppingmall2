package com.fashionshop.stats;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 통계 (카페24 "통계 대시보드·매출 분석·판매 상품 순위·장바구니 분석·구매액 상위 회원" 참고). 모두 읽기만 해요.
 * - 결제 금액 = 결제 완료된 주문의 최종 결제 금액(결제일 기준), 환불 금액 = 완료된 결제 취소(취소일 기준), 순매출 = 결제 − 환불
 * - 저장하지 않고 그때그때 계산해요 (주문 수가 적은 쇼핑몰이라 충분해요. 커지면 일별 집계 테이블로)
 * - 통계는 운영 참고용이에요. 세무 신고 자료로 쓰지 않아요
 */
@Service
public class AdminStatsService {

    static final Set<String> ROLES = Set.of("SUPER", "FINANCE", "MARKETING", "PRODUCT_MD");

    private final JdbcClient jdbc;

    public AdminStatsService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ================================================================ 오늘 리포트

    public record Daily(LocalDate date, long paid, long refunded, long net, long orders) {
    }

    public record RankRow(int rank, String productCode, String productName, String option, long quantity, long amount) {
    }

    public record Today(LocalDate date, long paid, long paidCount, long refunded, long net, long claims, long shipped, long delivered,
                        List<Daily> last7, long avg7, List<RankRow> topToday, List<RankRow> topCart) {
    }

    @Transactional(readOnly = true)
    public Today today(ActiveAdmin admin) {
        require(admin);
        LocalDate d = jdbc.sql("SELECT CURDATE()").query(LocalDate.class).single();
        List<Daily> days = sales(admin, "DAY", d.minusDays(7), d).stream()
                .map(r -> new Daily(LocalDate.parse(r.period()), r.paid(), r.refunded(), r.net(), r.orders())).toList();
        Daily t = days.stream().filter(x -> x.date().equals(d)).findFirst().orElse(new Daily(d, 0, 0, 0, 0));
        long avg = Math.round(days.stream().filter(x -> x.date().isBefore(d)).mapToLong(Daily::net).average().orElse(0));
        long claims = jdbc.sql("SELECT COUNT(*) FROM claim WHERE requested_at >= CURDATE()").query(Long.class).single();
        long shipped = jdbc.sql("SELECT COUNT(*) FROM delivery WHERE picked_up_at >= CURDATE()").query(Long.class).single();
        long delivered = jdbc.sql("SELECT COUNT(*) FROM delivery WHERE delivered_at >= CURDATE()").query(Long.class).single();
        return new Today(d, t.paid(), t.orders(), t.refunded(), t.net(), claims, shipped, delivered, days, avg,
                productRank(admin, d, d, null, null, 10), cartRank(admin, 10));
    }

    // ================================================================ 매출 분석

    public record SalesRow(String period, long orders, long items, long itemsTotal, long coupon, long point, long shipping, long paid, long refunded,
                           long net) {
    }

    /** unit: DAY / WEEK(월요일 시작) / MONTH / METHOD(결제 수단별) */
    @Transactional(readOnly = true)
    public List<SalesRow> sales(ActiveAdmin admin, String unit, LocalDate from, LocalDate to) {
        require(admin);
        Range r = range(from, to, 366);
        String key = switch (unit == null ? "DAY" : unit) {
            case "WEEK" -> "DATE_FORMAT(DATE_SUB(DATE(%s), INTERVAL WEEKDAY(%s) DAY), '%%Y-%%m-%%d')";
            case "MONTH" -> "DATE_FORMAT(%s, '%%Y-%%m')";
            case "METHOD" -> null;
            default -> "DATE_FORMAT(%s, '%%Y-%%m-%%d')";
        };
        String paidKey = key == null ? "(SELECT cc.admin_code_name FROM payment p JOIN common_code cc ON cc.code_id = p.method_type WHERE p.order_id = o.order_id AND p.status IN ('PAYMENT_STATUS.DONE','PAYMENT_STATUS.PARTIAL_CANCELED','PAYMENT_STATUS.CANCELED') LIMIT 1)"
                : key.formatted("o.paid_at", "o.paid_at");
        String refundKey = key == null ? "(SELECT cc.admin_code_name FROM common_code cc WHERE cc.code_id = p.method_type)" : key.formatted("c.canceled_at", "c.canceled_at");
        // 결제: 결제 완료된 적 있는 주문(이후 취소돼도 결제일에 잡고, 취소는 환불로 빼요)
        List<Map<String, Object>> paid = jdbc.sql("""
                SELECT %s AS k, COUNT(*) AS orders, SUM((SELECT COUNT(*) FROM order_item oi WHERE oi.order_id = o.order_id)) AS items,
                       SUM(o.items_total_amount) AS items_total, SUM(o.coupon_discount_amount) AS coupon, SUM(o.point_used_amount) AS point,
                       SUM(o.base_shipping_fee + o.surcharge_shipping_fee - o.shipping_discount_amount) AS shipping, SUM(o.final_payment_amount) AS paid
                  FROM orders o
                 WHERE o.paid_at >= ? AND o.paid_at < ? + INTERVAL 1 DAY
                 GROUP BY k""".formatted(paidKey)).params(r.from(), r.to()).query().listOfRows();
        List<Map<String, Object>> refunds = jdbc.sql("""
                SELECT %s AS k, SUM(c.cancel_amount) AS refunded FROM payment_cancel c JOIN payment p ON p.payment_id = c.payment_id
                 WHERE c.status = 'CANCEL_STATUS.DONE' AND c.canceled_at >= ? AND c.canceled_at < ? + INTERVAL 1 DAY
                 GROUP BY k""".formatted(refundKey)).params(r.from(), r.to()).query().listOfRows();
        Map<String, long[]> acc = new java.util.TreeMap<>();
        if (key != null && !"MONTH".equals(unit) && !"WEEK".equals(unit)) {
            for (LocalDate x = r.from(); !x.isAfter(r.to()); x = x.plusDays(1)) acc.put(x.toString(), new long[9]);
        }
        for (var p : paid) {
            long[] a = acc.computeIfAbsent(String.valueOf(p.get("k")), k -> new long[9]);
            a[0] += num(p, "orders"); a[1] += num(p, "items"); a[2] += num(p, "items_total"); a[3] += num(p, "coupon"); a[4] += num(p, "point");
            a[5] += num(p, "shipping"); a[6] += num(p, "paid");
        }
        for (var f : refunds) acc.computeIfAbsent(String.valueOf(f.get("k")), k -> new long[9])[7] += num(f, "refunded");
        List<SalesRow> out = new ArrayList<>();
        for (var e : acc.entrySet()) {
            long[] a = e.getValue();
            out.add(new SalesRow(e.getKey(), a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7], a[6] - a[7]));
        }
        return out;
    }

    // ================================================================ 판매 상품 순위

    /** 기간 안에 결제된 물건(결제 전·결제 전 취소 제외). 취소·반품된 물건은 빼요 */
    @Transactional(readOnly = true)
    public List<RankRow> productRank(ActiveAdmin admin, LocalDate from, LocalDate to, Long categoryId, String keyword, int limit) {
        require(admin);
        Range r = range(from, to, 366);
        StringBuilder where = new StringBuilder();
        List<Object> params = new ArrayList<>(List.of(r.from(), r.to()));
        if (categoryId != null) {
            where.append(" AND (p.category_id = ? OR p.category_id IN (SELECT category_id FROM category WHERE parent_category_id = ?)"
                    + " OR p.category_id IN (SELECT c2.category_id FROM category c2 JOIN category c1 ON c1.category_id = c2.parent_category_id WHERE c1.parent_category_id = ?))");
            params.add(categoryId);
            params.add(categoryId);
            params.add(categoryId);
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (oi.product_name LIKE ? OR oi.product_code LIKE ?)");
            params.add("%" + keyword.strip() + "%");
            params.add(keyword.strip().toUpperCase() + "%");
        }
        params.add(Math.min(Math.max(limit, 1), 200));
        List<RankRow> rows = new ArrayList<>();
        int[] rank = { 0 };
        jdbc.sql("""
                SELECT oi.product_code, MAX(oi.product_name) AS name, GROUP_CONCAT(DISTINCT oi.color_name ORDER BY oi.color_name SEPARATOR ', ') AS opt,
                       COUNT(*) AS qty, SUM(oi.payment_amount) AS amount
                  FROM order_item oi JOIN orders o ON o.order_id = oi.order_id JOIN product p ON p.product_id = oi.product_id
                 WHERE o.paid_at >= ? AND o.paid_at < ? + INTERVAL 1 DAY
                   AND oi.status NOT IN ('ORDER_ITEM_STATUS.AWAITING_PAYMENT', 'ORDER_ITEM_STATUS.CANCELED', 'ORDER_ITEM_STATUS.RETURNED')""" + where + """

                 GROUP BY oi.product_code ORDER BY qty DESC, amount DESC LIMIT ?""").params(params).query().listOfRows()
                .forEach(m -> rows.add(new RankRow(++rank[0], (String) m.get("product_code"), (String) m.get("name"), (String) m.get("opt"),
                        num(m, "qty"), num(m, "amount"))));
        return rows;
    }

    /** 장바구니에 담긴 순위 (지금 담겨 있는 수량, SKU별) */
    @Transactional(readOnly = true)
    public List<RankRow> cartRank(ActiveAdmin admin, int limit) {
        require(admin);
        List<RankRow> rows = new ArrayList<>();
        int[] rank = { 0 };
        jdbc.sql("""
                SELECT p.product_code, p.product_name, CONCAT(c.color_name, ' / ', z.size_name) AS opt, SUM(ci.cart_quantity) AS qty, COUNT(DISTINCT ci.member_id) AS members
                  FROM cart_item ci JOIN sku k ON k.sku_id = ci.sku_id JOIN product p ON p.product_id = k.product_id
                  JOIN product_color pc ON pc.product_color_id = k.product_color_id JOIN color c ON c.color_id = pc.color_id JOIN size z ON z.size_id = k.size_id
                 GROUP BY k.sku_id, p.product_code, p.product_name, c.color_name, z.size_name ORDER BY qty DESC, members DESC LIMIT ?""")
                .param(Math.min(Math.max(limit, 1), 200)).query().listOfRows()
                .forEach(m -> rows.add(new RankRow(++rank[0], (String) m.get("product_code"), (String) m.get("product_name"), (String) m.get("opt"),
                        num(m, "qty"), num(m, "members"))));
        return rows;
    }

    // ================================================================ 구매액 상위 회원

    public record BuyerRow(int rank, long memberId, String name, String status, long orders, long paid, long refunded, long net, LocalDateTime lastPaidAt) {
    }

    @Transactional(readOnly = true)
    public List<BuyerRow> topBuyers(ActiveAdmin admin, LocalDate from, LocalDate to, int limit) {
        require(admin);
        Range r = range(from, to, 366 * 3);
        List<BuyerRow> rows = new ArrayList<>();
        int[] rank = { 0 };
        jdbc.sql("""
                SELECT o.customer_id, cp.name_masked, m.status, COUNT(*) AS orders, SUM(o.final_payment_amount) AS paid,
                       SUM((SELECT IFNULL(SUM(c.cancel_amount), 0) FROM payment_cancel c JOIN payment p ON p.payment_id = c.payment_id
                             WHERE p.order_id = o.order_id AND c.status = 'CANCEL_STATUS.DONE')) AS refunded, MAX(o.paid_at) AS last_paid
                  FROM orders o JOIN member m ON m.member_id = o.customer_id LEFT JOIN customer_privacy cp ON cp.customer_id = o.customer_id
                 WHERE o.paid_at >= ? AND o.paid_at < ? + INTERVAL 1 DAY
                 GROUP BY o.customer_id, cp.name_masked, m.status ORDER BY paid - refunded DESC LIMIT ?""")
                .params(r.from(), r.to(), Math.min(Math.max(limit, 1), 200)).query().listOfRows()
                .forEach(m -> rows.add(new BuyerRow(++rank[0], num(m, "customer_id"), (String) m.get("name_masked"), code((String) m.get("status")),
                        num(m, "orders"), num(m, "paid"), num(m, "refunded"), num(m, "paid") - num(m, "refunded"),
                        m.get("last_paid") instanceof java.sql.Timestamp t ? t.toLocalDateTime() : (LocalDateTime) m.get("last_paid"))));
        return rows;
    }

    // ================================================================ 탈퇴 회원 관리

    public record WithdrawalRow(long withdrawalId, long memberId, String name, String reasonType, String reason, String status,
                                LocalDateTime requestedAt, LocalDateTime graceEndAt, LocalDateTime rejoinCheckEndAt) {
    }

    @Transactional(readOnly = true)
    public List<WithdrawalRow> withdrawals(ActiveAdmin admin, String status, String reasonType, LocalDate from, LocalDate to) {
        if (admin == null || !Set.of("SUPER", "CS").contains(admin.roleCode())) throw new BusinessRuleException("탈퇴 회원은 최고 관리자·고객센터 역할만 볼 수 있어요");
        Range r = range(from, to, 366 * 3);
        StringBuilder where = new StringBuilder(" WHERE w.created_at >= ? AND w.created_at < ? + INTERVAL 1 DAY");
        List<Object> params = new ArrayList<>(List.of(r.from(), r.to()));
        if (status != null && !status.isBlank() && !"ALL".equals(status)) {
            where.append(" AND w.status = ?");
            params.add("WITHDRAWAL_STATUS." + status);
        }
        if (reasonType != null && !reasonType.isBlank()) {
            where.append(" AND w.withdraw_reason_type = ?");
            params.add("WITHDRAW_REASON_TYPE." + reasonType);
        }
        return jdbc.sql("""
                SELECT w.withdrawal_id, w.member_id, cp.name_masked, rc.admin_code_name, w.withdraw_reason, w.status, w.created_at, w.grace_end_at,
                       w.rejoin_check_end_at
                  FROM member_withdrawal w JOIN common_code rc ON rc.code_id = w.withdraw_reason_type
                  LEFT JOIN customer_privacy cp ON cp.customer_id = w.member_id""" + where + " ORDER BY w.withdrawal_id DESC LIMIT 500")
                .params(params)
                .query((rs, i) -> new WithdrawalRow(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5), code(rs.getString(6)),
                        ts(rs.getTimestamp(7)), ts(rs.getTimestamp(8)), ts(rs.getTimestamp(9))))
                .list();
    }

    // ================================================================ 도우미

    record Range(LocalDate from, LocalDate to) {
    }

    private Range range(LocalDate from, LocalDate to, int maxDays) {
        LocalDate t = to == null ? LocalDate.now() : to;
        LocalDate f = from == null ? t.minusDays(6) : from;
        if (f.isAfter(t)) throw new BusinessRuleException("시작일이 끝일보다 뒤예요");
        if (f.plusDays(maxDays).isBefore(t)) throw new BusinessRuleException("기간은 " + maxDays + "일까지 볼 수 있어요");
        return new Range(f, t);
    }

    static void require(ActiveAdmin admin) {
        if (admin == null || !ROLES.contains(admin.roleCode())) throw new BusinessRuleException("통계는 최고 관리자·재무·마케팅·상품 MD 역할만 볼 수 있어요");
    }

    static long num(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v == null ? 0 : ((Number) v).longValue();
    }

    static String code(String id) {
        return id == null ? null : id.substring(id.indexOf('.') + 1);
    }

    static LocalDateTime ts(java.sql.Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }
}
