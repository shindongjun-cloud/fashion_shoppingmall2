package com.fashionshop.agent;

import java.time.LocalDate;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * AI 에이전트 장바구니 통계 (최고 관리자). 에이전트 장바구니 변경 기록(agent_cart_change_log)만 읽어요. 새로 저장하는 것은 없어요.
 * - 담기 = 에이전트가 담기에 성공한 횟수, 거절 = 담기 거절(사유별), 고객이 뺌 = 고객이 에이전트가 담은 상품을 뺀 횟수
 * - 구매 = 에이전트가 담은 뒤 14일 안에 같은 회원이 같은 SKU를 결제한 담기 수 (다른 경로로 샀어도 세요. 참고 지표)
 * - 회원 개인정보는 돌려주지 않아요 (회원 수만)
 */
@Service
public class AgentCartStatsService {

    static final int BUY_DAYS = 14;

    private final JdbcClient jdbc;

    public AgentCartStatsService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Summary(long adds, long addedQty, long rejected, long customerRemoved, long bought, long members, long agents) {
    }

    /** 에이전트별 */
    public record AgentRow(String clientCode, String serviceName, String status, long adds, long addedQty, long rejected, long customerRemoved, long bought,
                           long members) {
    }

    /** 상품(SKU)별: 많이 담은 순 */
    public record ProductRow(int rank, String productCode, String productName, String option, long adds, long addedQty, long agents, long customerRemoved,
                             long bought) {
    }

    public record ReasonRow(String reason, long count) {
    }

    public record CartStats(LocalDate from, LocalDate to, int buyDays, Summary summary, List<AgentRow> agents, List<ProductRow> products,
                            List<ReasonRow> reasons) {
    }

    // 담기 성공 1건마다 "14일 안에 결제했는지"를 붙인 기본 표
    private static final String BASE = """
            SELECT l.agent_client_id, l.member_id, l.sku_id, l.change_action_type AS act, l.reject_reason_type AS rej,
                   l.after_quantity - l.before_quantity AS qty, l.created_at,
                   (l.change_action_type = 'AGENT_CART_ACTION_TYPE.AGENT_ADD' AND EXISTS (
                      SELECT 1 FROM order_item oi JOIN orders o ON o.order_id = oi.order_id
                       WHERE o.customer_id = l.member_id AND oi.sku_id = l.sku_id
                         AND o.paid_at >= l.created_at AND o.paid_at < l.created_at + INTERVAL %d DAY)) AS bought
              FROM agent_cart_change_log l
             WHERE l.created_at >= ? AND l.created_at < ? + INTERVAL 1 DAY""".formatted(BUY_DAYS);

    private static final String SUMS = """
            SUM(act = 'AGENT_CART_ACTION_TYPE.AGENT_ADD') AS adds,
            SUM(CASE WHEN act = 'AGENT_CART_ACTION_TYPE.AGENT_ADD' THEN qty ELSE 0 END) AS added_qty,
            SUM(act = 'AGENT_CART_ACTION_TYPE.ADD_REJECTED') AS rejected,
            SUM(act = 'AGENT_CART_ACTION_TYPE.CUSTOMER_REMOVE') AS customer_removed,
            SUM(bought) AS bought""";

    @Transactional(readOnly = true)
    public CartStats stats(ActiveAdmin admin, LocalDate from, LocalDate to) {
        if (admin == null || !AgentService.ROLES.contains(admin.roleCode())) throw new BusinessRuleException("AI 에이전트 통계는 최고 관리자만 볼 수 있어요");
        LocalDate t = to == null ? jdbc.sql("SELECT CURDATE()").query(LocalDate.class).single() : to;
        LocalDate f = from == null ? t.minusDays(29) : from;
        if (f.isAfter(t)) throw new BusinessRuleException("시작일이 끝일보다 뒤예요");
        if (f.plusDays(366).isBefore(t)) throw new BusinessRuleException("기간은 366일까지 볼 수 있어요");

        Summary summary = jdbc.sql("SELECT " + SUMS + ", COUNT(DISTINCT member_id), COUNT(DISTINCT agent_client_id) FROM (" + BASE + ") x")
                .params(f, t).query((rs, i) -> new Summary(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getLong(6), rs.getLong(7)))
                .single();
        List<AgentRow> agents = jdbc.sql("""
                SELECT c.client_code, c.service_name, c.status, IFNULL(s.adds, 0), IFNULL(s.added_qty, 0), IFNULL(s.rejected, 0), IFNULL(s.customer_removed, 0),
                       IFNULL(s.bought, 0), IFNULL(s.members, 0)
                  FROM agent_client c
                  LEFT JOIN (SELECT agent_client_id, %s, COUNT(DISTINCT member_id) AS members FROM (%s) x GROUP BY agent_client_id) s
                    ON s.agent_client_id = c.agent_client_id
                 ORDER BY IFNULL(s.adds, 0) DESC, c.client_code""".formatted(SUMS, BASE))
                .params(f, t)
                .query((rs, i) -> new AgentRow(rs.getString(1), rs.getString(2), code(rs.getString(3)), rs.getLong(4), rs.getLong(5), rs.getLong(6), rs.getLong(7),
                        rs.getLong(8), rs.getLong(9)))
                .list();
        int[] rank = { 0 };
        List<ProductRow> products = jdbc.sql("""
                SELECT p.product_code, p.product_name, CONCAT(c.color_name, ' / ', z.size_name) AS opt, s.adds, s.added_qty, s.agents, s.customer_removed, s.bought
                  FROM (SELECT sku_id, %s, COUNT(DISTINCT agent_client_id) AS agents FROM (%s) x GROUP BY sku_id) s
                  JOIN sku k ON k.sku_id = s.sku_id JOIN product p ON p.product_id = k.product_id
                  JOIN product_color pc ON pc.product_color_id = k.product_color_id JOIN color c ON c.color_id = pc.color_id JOIN size z ON z.size_id = k.size_id
                 WHERE s.adds > 0 OR s.customer_removed > 0
                 ORDER BY s.adds DESC, s.added_qty DESC, p.product_code LIMIT 20""".formatted(SUMS, BASE))
                .params(f, t)
                .query((rs, i) -> new ProductRow(++rank[0], rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getLong(5), rs.getLong(6),
                        rs.getLong(7), rs.getLong(8)))
                .list();
        List<ReasonRow> reasons = jdbc.sql("""
                SELECT IFNULL(cc.admin_code_name, x.rej), COUNT(*) FROM (%s) x LEFT JOIN common_code cc ON cc.code_id = x.rej
                 WHERE x.act = 'AGENT_CART_ACTION_TYPE.ADD_REJECTED' GROUP BY 1 ORDER BY 2 DESC""".formatted(BASE))
                .params(f, t).query((rs, i) -> new ReasonRow(rs.getString(1), rs.getLong(2))).list();
        return new CartStats(f, t, BUY_DAYS, summary, agents, products, reasons);
    }

    private static String code(String c) {
        return c == null ? null : c.substring(c.indexOf('.') + 1);
    }
}
