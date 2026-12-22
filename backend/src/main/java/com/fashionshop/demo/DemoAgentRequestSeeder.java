package com.fashionshop.demo;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.product.catalog.ProductCatalogService;

/**
 * 데모 전용: AI 에이전트 요청 기록(V39)을 이미 있는 "에이전트 장바구니 기록"에 맞춰 만들어요 (요청 기록이 하나도 없을 때만).
 * 데모 에이전트는 서비스 코드를 직접 불러서 만들어져서(HTTP를 거치지 않아서) 요청 기록이 없어요. 그래서 담기 1묶음마다
 * "토큰 → 검색 → 같은 분류 상품 몇 개 보기 → 담은 상품 보기 → 담기 → 장바구니 보기"를 그 담기 시각 앞뒤로 만들어요.
 * 회원 연결 전 시각의 요청은 토큰 없이(회원 미상) 적어요. 연결 뒤에는 다시 와서 둘러보기만 한 방문도 1~2번 만들어요.
 * 만든 줄은 created_by = 'demo-seed' 라서 실제 요청(agent-api)과 구분돼요. 관리자 화면에도 "데모로 만든 기록"이라고 보여요.
 */
@Component
@Profile("demo")
public class DemoAgentRequestSeeder {

    private static final Logger log = LoggerFactory.getLogger(DemoAgentRequestSeeder.class);
    private static final int GAP_SEC = 600;

    private final JdbcClient jdbc;

    public DemoAgentRequestSeeder(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private record Cart(long clientId, long grantId, LocalDateTime grantAt, String act, String skuCode, String productCode, long categoryId,
                        String categoryName, LocalDateTime at) {
    }

    private record Ins(Long clientId, Long grantId, String action, String productCode, String skuCode, String query, int status, boolean rejected,
                       int ms, LocalDateTime at) {
    }

    /** 만든 줄 수 */
    @Transactional
    public int seedIfEmpty() {
        if (jdbc.sql("SELECT COUNT(*) FROM agent_request_log").query(Long.class).single() > 0) return 0;
        List<Cart> carts = jdbc.sql("""
                SELECT l.agent_client_id, l.agent_grant_id, g.created_at, l.change_action_type, k.sku_code, p.product_code, p.category_id,
                       c.category_name, l.created_at
                  FROM agent_cart_change_log l
                  JOIN member_agent_grant g ON g.agent_grant_id = l.agent_grant_id
                  JOIN sku k ON k.sku_id = l.sku_id JOIN product p ON p.product_id = k.product_id JOIN category c ON c.category_id = p.category_id
                 WHERE l.change_action_type IN ('AGENT_CART_ACTION_TYPE.AGENT_ADD', 'AGENT_CART_ACTION_TYPE.ADD_REJECTED',
                                                'AGENT_CART_ACTION_TYPE.AGENT_QTY_CHANGE', 'AGENT_CART_ACTION_TYPE.AGENT_REMOVE')
                 ORDER BY l.agent_client_id, l.agent_grant_id, l.created_at, l.agent_cart_change_id""")
                .query((rs, i) -> new Cart(rs.getLong(1), rs.getLong(2), rs.getObject(3, LocalDateTime.class), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getLong(7), rs.getString(8), rs.getObject(9, LocalDateTime.class)))
                .list();
        if (carts.isEmpty()) return 0;

        // 분류별 판매 중 상품 (둘러본 다른 상품으로 써요)
        Map<Long, List<String>> byCategory = jdbc.sql("WITH " + ProductCatalogService.sellableSkuSql() + """
                SELECT DISTINCT p.category_id, p.product_code FROM product p WHERE p.product_id IN (SELECT product_id FROM sellable_sku)
                 ORDER BY p.category_id, p.product_code""")
                .query((rs, i) -> new Object[] { rs.getLong(1), rs.getString(2) }).list().stream()
                .collect(Collectors.groupingBy(o -> (Long) o[0], Collectors.mapping(o -> (String) o[1], Collectors.toList())));
        LocalDateTime now = jdbc.sql("SELECT NOW(3)").query(LocalDateTime.class).single().minusSeconds(5);
        Random r = new Random(39);
        List<Ins> out = new ArrayList<>();

        // 담기 묶음 (같은 에이전트·위임, 10분 안)
        List<List<Cart>> groups = new ArrayList<>();
        for (Cart c : carts) {
            List<Cart> g = groups.isEmpty() ? null : groups.get(groups.size() - 1);
            Cart last = g == null ? null : g.get(g.size() - 1);
            if (last == null || last.clientId() != c.clientId() || last.grantId() != c.grantId()
                    || Duration.between(last.at(), c.at()).getSeconds() > GAP_SEC) {
                g = new ArrayList<>();
                groups.add(g);
            }
            g.add(c);
        }

        for (List<Cart> g : groups) {
            Cart first = g.get(0);
            long client = first.clientId(), grant = first.grantId();
            // 앞 단계 계획: [종류, 상품, 검색어, 다음까지 초]
            List<Object[]> plan = new ArrayList<>();
            plan.add(new Object[] { "TOKEN", null, null, 2 + r.nextInt(5) });
            plan.add(new Object[] { "SEARCH", null, first.categoryName(), 4 + r.nextInt(9) });
            Set<String> addedProducts = new LinkedHashSet<>();
            for (Cart c : g) if (!"AGENT_CART_ACTION_TYPE.AGENT_REMOVE".equals(c.act())) addedProducts.add(c.productCode());
            for (String pc : addedProducts) {
                long cat = g.stream().filter(c -> c.productCode().equals(pc)).findFirst().orElseThrow().categoryId();
                List<String> others = byCategory.getOrDefault(cat, List.of()).stream().filter(o -> !o.equals(pc)).toList();
                int n = others.isEmpty() ? 0 : r.nextInt(3);
                for (int i = 0; i < n; i++) plan.add(new Object[] { "PRODUCT", others.get(r.nextInt(others.size())), null, 15 + r.nextInt(56) });
                plan.add(new Object[] { "PRODUCT", pc, null, 25 + r.nextInt(86) });
            }
            int total = plan.stream().mapToInt(p -> (int) p[3]).sum();
            LocalDateTime t = first.at().minusSeconds(total);
            boolean tokenLater = false;
            for (Object[] p : plan) {
                boolean afterConnect = t.isAfter(first.grantAt());
                if ("TOKEN".equals(p[0]) && !afterConnect) tokenLater = true;   // 연결 전이면 토큰은 담기 직전에
                else out.add(new Ins(client, afterConnect ? grant : null, (String) p[0], (String) p[1], null, (String) p[2], 200, false,
                        ms(r, (String) p[0]), t));
                t = t.plusSeconds((int) p[3]);
            }
            if (tokenLater) out.add(new Ins(client, grant, "TOKEN", null, null, null, 200, false, ms(r, "TOKEN"), first.at().minusNanos(200_000_000)));
            for (Cart c : g) {
                String a = "AGENT_CART_ACTION_TYPE.AGENT_REMOVE".equals(c.act()) ? "CART_REMOVE" : "CART_ADD";
                out.add(new Ins(client, grant, a, null, c.skuCode(), null, 200, "AGENT_CART_ACTION_TYPE.ADD_REJECTED".equals(c.act()), ms(r, a), c.at()));
            }
            LocalDateTime view = g.get(g.size() - 1).at().plusSeconds(4 + r.nextInt(12));
            if (view.isBefore(now)) out.add(new Ins(client, grant, "CART_VIEW", null, null, null, 200, false, ms(r, "CART_VIEW"), view));
        }

        // 연결 뒤 다시 와서 둘러보기만 한 방문 (위임마다 1~2번, 담기 마지막 시각 + 1시간 ~ 지금)
        Map<Long, List<Cart>> byGrant = carts.stream().collect(Collectors.groupingBy(Cart::grantId));
        for (var e : byGrant.entrySet()) {
            List<Cart> cs = e.getValue();
            Cart last = cs.get(cs.size() - 1);
            LocalDateTime from = last.at().plusHours(1);
            long window = Duration.between(from, now.minusMinutes(10)).getSeconds();
            if (window <= 0) continue;
            int visits = 1 + r.nextInt(2);
            for (int v = 0; v < visits; v++) {
                LocalDateTime t = from.plusSeconds((long) (r.nextDouble() * window));
                long client = last.clientId();
                Long grant = e.getKey();
                if (r.nextInt(5) == 0) {   // 접근 토큰이 만료돼서 한 번 실패 → 다시 받기
                    out.add(new Ins(client, grant, "CART_VIEW", null, null, null, 401, false, ms(r, "CART_VIEW"), t));
                    t = t.plusSeconds(1);
                    out.add(new Ins(client, grant, "TOKEN", null, null, null, 200, false, ms(r, "TOKEN"), t));
                    t = t.plusSeconds(1 + r.nextInt(3));
                }
                Cart seed = cs.get(r.nextInt(cs.size()));
                out.add(new Ins(client, grant, "SEARCH", null, null, seed.categoryName(), 200, false, ms(r, "SEARCH"), t));
                List<String> pool = byCategory.getOrDefault(seed.categoryId(), List.of());
                int n = pool.isEmpty() ? 0 : 2 + r.nextInt(3);
                for (int i = 0; i < n; i++) {
                    t = t.plusSeconds(8 + r.nextInt(80));
                    out.add(new Ins(client, grant, "PRODUCT", pool.get(r.nextInt(pool.size())), null, null, 200, false, ms(r, "PRODUCT"), t));
                }
                if (r.nextBoolean()) {
                    t = t.plusSeconds(10 + r.nextInt(40));
                    out.add(new Ins(client, grant, "CART_VIEW", null, null, null, 200, false, ms(r, "CART_VIEW"), t));
                }
            }
        }

        int made = 0;
        for (Ins i : out) {
            if (i.at().isAfter(now)) continue;   // 미래 기록은 만들지 않아요
            jdbc.sql("""
                    INSERT INTO agent_request_log (agent_client_id, agent_grant_id, action_type, product_code, sku_code, search_query, status_code,
                                                   is_rejected, duration_ms, requested_at, created_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'demo-seed')""")
                    .params(i.clientId(), i.grantId(), i.action(), i.productCode(), i.skuCode(), i.query(), i.status(), i.rejected(), i.ms(),
                            Timestamp.valueOf(i.at()))
                    .update();
            made++;
        }
        log.info("[데모] AI 에이전트 요청 기록 {}줄을 장바구니 기록에 맞춰 만들었어요 (demo-seed, 담기 묶음 {}개)", made, groups.size());
        return made;
    }

    private static int ms(Random r, String action) {
        return switch (action) {
            case "SEARCH" -> 40 + r.nextInt(100);
            case "PRODUCT" -> 25 + r.nextInt(65);
            case "TOKEN" -> 10 + r.nextInt(20);
            default -> 30 + r.nextInt(90);
        };
    }
}
