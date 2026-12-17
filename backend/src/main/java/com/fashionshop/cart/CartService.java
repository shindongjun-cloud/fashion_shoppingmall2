package com.fashionshop.cart;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.product.catalog.ProductCatalogService;
import com.fashionshop.product.catalog.ProductCatalogService.SellableSku;

/**
 * 장바구니 (docs/design/reduced/03-order.md 1. 장바구니 상품)
 * - 회원: DB(cart_item)에 저장 → 다른 기기에서도 같아요. 비회원: 브라우저에 저장하고, 로그인하면 합쳐요(merge)
 * - 같은 SKU를 다시 담으면 수량만 늘어요. 수량 1~99, 회원당 최대 100종
 * - 장바구니는 재고를 잡아 두지 않아요(예약은 주문할 때). 그래서 볼 때마다 지금 가격·재고로 다시 계산해요
 * - 1회 최대 구매 수량(상품별)은 주문할 때 막고, 장바구니에서는 미리 알려만 줘요
 * - 마지막으로 담은 지 30일이 지난 줄은 지워요 (장바구니를 열 때 + 매일 새벽 {@link CartJobs})
 */
@Service
public class CartService {

    public static final int MAX_QUANTITY = 99;
    public static final int MAX_KINDS = 100;
    public static final int KEEP_DAYS = 30;

    public enum LineState { OK, SOLD_OUT, LOW_STOCK, OVER_LIMIT, UNAVAILABLE }

    /**
     * 장바구니 한 줄 (화면용). price(판매가 = 정가 − 할인 행사)·available은 판매가 끝났으면 null. lineTotal = 판매가 × 수량 (판매 끝났으면 0).
     * listPrice = 정가, promotionName = 지금 적용되는 할인 행사 이름(없으면 null)
     */
    public record CartLine(String skuCode, String productCode, String productName, String colorCode, String colorName,
                           String sizeName, String imageUrl, Long price, int quantity, boolean selected, Integer available,
                           int maxOrderQuantity, LineState state, String message, long lineTotal, String agentName,
                           Long listPrice, String promotionName) {
        /** 에이전트가 담았고 아직 그 에이전트가 관리하는 줄이면 에이전트 서비스 이름 ("○○ 에이전트가 담음") */
        CartLine withAgent(String name) {
            return new CartLine(skuCode, productCode, productName, colorCode, colorName, sizeName, imageUrl, price, quantity, selected, available,
                    maxOrderQuantity, state, message, lineTotal, name, listPrice, promotionName);
        }
    }

    /** 합계는 "선택했고 주문할 수 있는 줄"만 */
    public record CartView(List<CartLine> lines, int selectedCount, long selectedTotal, int totalQuantity) {
    }

    /** 비회원 장바구니·합치기에서 받는 한 줄 */
    public record Item(String skuCode, int quantity, Boolean selected) {
    }

    private final JdbcClient jdbc;
    private final ProductCatalogService catalog;

    public CartService(JdbcClient jdbc, ProductCatalogService catalog) {
        this.jdbc = jdbc;
        this.catalog = catalog;
    }

    /** 모든 회원의 30일 지난 줄 정리 (매일 작업). @return 지운 줄 수 */
    @Transactional
    public int purgeExpired() {
        return jdbc.sql("DELETE FROM cart_item WHERE last_added_at < NOW(3) - INTERVAL " + KEEP_DAYS + " DAY").update();
    }

    // ---------------------------------------------------------------- 보기

    @Transactional
    public CartView view(long memberId) {
        jdbc.sql("DELETE FROM cart_item WHERE member_id = ? AND last_added_at < NOW(3) - INTERVAL " + KEEP_DAYS + " DAY")
                .param(memberId).update();
        List<Item> items = jdbc.sql("""
                SELECT k.sku_code, c.cart_quantity, c.is_selected FROM cart_item c JOIN sku k ON k.sku_id = c.sku_id
                 WHERE c.member_id = ? ORDER BY c.last_added_at DESC, k.sku_code""")
                .param(memberId)
                .query((rs, i) -> new Item(rs.getString(1), rs.getInt(2), rs.getBoolean(3))).list();
        CartView v = describe(items, true);
        Map<String, String> agentNames = new HashMap<>();
        jdbc.sql("""
                SELECT k.sku_code, ac.service_name FROM cart_item c JOIN sku k ON k.sku_id = c.sku_id
                  JOIN member_agent_grant g ON g.agent_grant_id = c.first_agent_grant_id JOIN agent_client ac ON ac.agent_client_id = g.agent_client_id
                 WHERE c.member_id = ? AND c.is_agent_managed = 1""").param(memberId)
                .query((rs, i) -> agentNames.put(rs.getString(1), rs.getString(2))).list();
        if (agentNames.isEmpty()) return v;
        return new CartView(v.lines().stream().map(l -> l.withAgent(agentNames.get(l.skuCode()))).toList(), v.selectedCount(), v.selectedTotal(), v.totalQuantity());
    }

    /** 비회원: 브라우저에 있는 목록을 지금 가격·재고로 보여 줘요 (저장은 안 해요). 없는 SKU 코드는 빠져요 */
    @Transactional(readOnly = true)
    public CartView preview(List<Item> items) {
        if (items == null) return describe(List.of(), false);
        if (items.size() > MAX_KINDS) throw new BusinessRuleException("장바구니에는 " + MAX_KINDS + "종까지 담을 수 있어요");
        return describe(items.stream()
                .filter(i -> i.skuCode() != null)
                .map(i -> new Item(i.skuCode(), Math.clamp(i.quantity(), 1, MAX_QUANTITY), i.selected() == null || i.selected()))
                .toList(), false);
    }

    // ---------------------------------------------------------------- 바꾸기 (회원)

    /** 담기: 이미 있으면 수량을 더해요. 판매 중 + 재고 안에서만 */
    @Transactional
    public CartView add(long memberId, String skuCode, int quantity) {
        if (quantity < 1 || quantity > MAX_QUANTITY) throw new BusinessRuleException("수량은 1~" + MAX_QUANTITY + "개로 골라 주세요");
        SellableSku sku = sellable(skuCode);
        int current = currentQuantity(memberId, sku.skuId());
        if (current == 0 && kinds(memberId) >= MAX_KINDS) {
            throw new BusinessRuleException("장바구니에는 " + MAX_KINDS + "종까지 담을 수 있어요. 안 살 상품을 먼저 빼 주세요");
        }
        int next = current + quantity;
        if (next > MAX_QUANTITY) throw new BusinessRuleException("한 상품은 장바구니에 " + MAX_QUANTITY + "개까지 담을 수 있어요 (지금 " + current + "개)");
        if (next > sku.available()) {
            throw new BusinessRuleException(current > 0
                    ? "재고가 " + sku.available() + "개 남았어요. 장바구니에 이미 " + current + "개 있어요"
                    : "재고가 " + sku.available() + "개 남았어요");
        }
        upsert(memberId, sku.skuId(), next);
        return view(memberId);
    }

    /** 수량 바꾸기·선택 표시 (둘 중 하나만 보내도 돼요). 수량을 줄이는 것은 품절이어도 돼요 */
    @Transactional
    public CartView update(long memberId, String skuCode, Integer quantity, Boolean selected) {
        long skuId = skuIdInCart(memberId, skuCode);
        String by = "CUSTOMER:" + memberId;
        if (quantity != null) {
            if (quantity < 1 || quantity > MAX_QUANTITY) throw new BusinessRuleException("수량은 1~" + MAX_QUANTITY + "개로 골라 주세요");
            int current = currentQuantity(memberId, skuId);
            if (quantity > current) {   // 늘릴 때만 재고 확인
                SellableSku sku = sellable(skuCode);
                if (quantity > sku.available()) throw new BusinessRuleException("재고가 " + sku.available() + "개 남았어요");
            }
            logCustomerChange(memberId, List.of(skuId), "CUSTOMER_EDIT", quantity);
            jdbc.sql("UPDATE cart_item SET cart_quantity = ?, is_agent_managed = 0, updated_by = ? WHERE member_id = ? AND sku_id = ?")
                    .params(quantity, by, memberId, skuId).update();
        }
        if (selected != null) {
            jdbc.sql("UPDATE cart_item SET is_selected = ?, updated_by = ? WHERE member_id = ? AND sku_id = ?")
                    .params(selected, by, memberId, skuId).update();
        }
        return view(memberId);
    }

    /** 전체 선택·해제 */
    @Transactional
    public CartView selectAll(long memberId, boolean selected) {
        jdbc.sql("UPDATE cart_item SET is_selected = ?, updated_by = ? WHERE member_id = ? AND is_selected <> ?")
                .params(selected, "CUSTOMER:" + memberId, memberId, selected).update();
        return view(memberId);
    }

    @Transactional
    public CartView remove(long memberId, List<String> skuCodes) {
        if (skuCodes != null && !skuCodes.isEmpty()) {
            List<Long> ids = jdbc.sql("SELECT c.sku_id FROM cart_item c JOIN sku k ON k.sku_id = c.sku_id WHERE c.member_id = :m AND k.sku_code IN (:codes)")
                    .param("m", memberId).param("codes", skuCodes).query(Long.class).list();
            logCustomerChange(memberId, ids, "CUSTOMER_REMOVE", 0);
            jdbc.sql("DELETE c FROM cart_item c JOIN sku k ON k.sku_id = c.sku_id WHERE c.member_id = :m AND k.sku_code IN (:codes)")
                    .param("m", memberId).param("codes", skuCodes).update();
        }
        return view(memberId);
    }

    public record MergeResult(CartView cart, int merged, List<String> skipped) {
    }

    /**
     * 로그인 전에 브라우저에 담아 둔 것을 회원 장바구니로 합쳐요.
     * 이미 있으면 수량을 더하고, 재고·99개·100종을 넘으면 넣을 수 있는 만큼만 넣어요. 못 넣은 것은 이유와 함께 돌려줘요.
     */
    @Transactional
    public MergeResult merge(long memberId, List<Item> items) {
        List<String> skipped = new ArrayList<>();
        int merged = 0;
        if (items != null) {
            for (Item it : items.stream().limit(MAX_KINDS).toList()) {
                if (it.skuCode() == null || it.quantity() < 1) continue;
                var sku = catalog.findSellableSkuByCode(it.skuCode());
                if (sku.isEmpty() || sku.get().available() <= 0) {
                    skipped.add(it.skuCode() + ": 판매가 끝났거나 품절이에요");
                    continue;
                }
                int current = currentQuantity(memberId, sku.get().skuId());
                if (current == 0 && kinds(memberId) >= MAX_KINDS) {
                    skipped.add(it.skuCode() + ": 장바구니가 가득 찼어요(" + MAX_KINDS + "종)");
                    continue;
                }
                int next = Math.min(Math.min(current + it.quantity(), MAX_QUANTITY), sku.get().available());
                if (next <= current) {
                    skipped.add(it.skuCode() + ": 이미 재고만큼 담겨 있어요");
                    continue;
                }
                upsert(memberId, sku.get().skuId(), next);
                merged++;
            }
        }
        return new MergeResult(view(memberId), merged, skipped);
    }

    // ---------------------------------------------------------------- 내부

    /**
     * 고객이 에이전트가 담은 줄을 고치거나 빼면 에이전트 변경 기록에 남겨요(AG-48).
     * "고객이 뺌"은 같은 에이전트가 7일 동안 같은 상품을 다시 담지 못하게 하는 근거예요
     */
    private void logCustomerChange(long memberId, List<Long> skuIds, String action, int after) {
        if (skuIds.isEmpty()) return;
        jdbc.sql("""
                INSERT INTO agent_cart_change_log (member_id, sku_id, agent_grant_id, agent_client_id, change_action_type, before_quantity, after_quantity,
                                                   created_by, updated_by)
                SELECT c.member_id, c.sku_id, g.agent_grant_id, g.agent_client_id, :action, c.cart_quantity, :after, :by, :by
                  FROM cart_item c JOIN member_agent_grant g ON g.agent_grant_id = c.first_agent_grant_id
                 WHERE c.member_id = :m AND c.sku_id IN (:ids) AND c.first_added_by_type = 'ACTOR_TYPE.AGENT'""")
                .param("action", "AGENT_CART_ACTION_TYPE." + action).param("after", after).param("by", "CUSTOMER:" + memberId)
                .param("m", memberId).param("ids", skuIds).update();
    }

    private SellableSku sellable(String skuCode) {
        SellableSku sku = catalog.findSellableSkuByCode(skuCode)
                .orElseThrow(() -> new BusinessRuleException("판매 중인 상품이 아니에요"));
        if (sku.available() <= 0) throw new BusinessRuleException("품절된 사이즈예요");
        return sku;
    }

    private void upsert(long memberId, long skuId, int quantity) {
        String by = "CUSTOMER:" + memberId;
        jdbc.sql("""
                INSERT INTO cart_item (member_id, sku_id, cart_quantity, is_selected, first_added_by_type, last_added_at, created_by, updated_by)
                VALUES (?, ?, ?, 1, 'ACTOR_TYPE.CUSTOMER', NOW(3), ?, ?)
                ON DUPLICATE KEY UPDATE cart_quantity = VALUES(cart_quantity), is_selected = 1, is_agent_managed = 0,
                                        last_added_at = NOW(3), updated_by = VALUES(updated_by)""")
                .params(memberId, skuId, quantity, by, by).update();
    }

    private int currentQuantity(long memberId, long skuId) {
        return jdbc.sql("SELECT cart_quantity FROM cart_item WHERE member_id = ? AND sku_id = ? FOR UPDATE")
                .params(memberId, skuId).query(Integer.class).optional().orElse(0);
    }

    private long kinds(long memberId) {
        return jdbc.sql("SELECT COUNT(*) FROM cart_item WHERE member_id = ?").param(memberId).query(Long.class).single();
    }

    private long skuIdInCart(long memberId, String skuCode) {
        return jdbc.sql("SELECT c.sku_id FROM cart_item c JOIN sku k ON k.sku_id = c.sku_id WHERE c.member_id = ? AND k.sku_code = ?")
                .params(memberId, skuCode).query(Long.class).optional()
                .orElseThrow(() -> new BusinessRuleException("장바구니에 없는 상품이에요. 새로고침해 주세요"));
    }

    /** SKU 코드 목록 → 화면용 줄 (지금 가격·재고·판매 여부). member = 회원이면 "회원만" 할인 행사도 */
    private CartView describe(List<Item> items, boolean member) {
        if (items.isEmpty()) return new CartView(List.of(), 0, 0, 0);
        record Info(String skuCode, String productCode, String productName, long productId, String colorCode, String colorName,
                    String sizeName, String imageUrl, Long price, Integer available, int maxQty, Long listPrice, String promoName) {}
        Map<String, Info> infos = new HashMap<>();
        jdbc.sql("WITH " + ProductCatalogService.sellableSkuSql() + """
                SELECT k.sku_code, p.product_code, p.product_name, p.product_id, co.color_code, co.color_name, sz.size_name,
                       (SELECT m.media_url FROM product_media m WHERE m.product_color_id = k.product_color_id
                         ORDER BY m.display_order LIMIT 1) AS image_url,
                       IF(s.sku_id IS NULL, NULL, lp.list_price - COALESCE(promo.discount, 0)) AS price, s.available, p.max_order_quantity,
                       IF(s.sku_id IS NULL, NULL, lp.list_price) AS list_price, IF(s.sku_id IS NULL, NULL, promo.promotion_name) AS promo_name
                  FROM sku k
                  JOIN product p        ON p.product_id = k.product_id
                  JOIN product_color pc ON pc.product_color_id = k.product_color_id
                  JOIN color co         ON co.color_id = pc.color_id
                  JOIN size sz          ON sz.size_id = k.size_id
                  LEFT JOIN sellable_sku s ON s.sku_id = k.sku_id
                  %s
                 WHERE k.sku_code IN (:codes)""".formatted(ProductCatalogService.priceJoins(member)))
                .param("codes", items.stream().map(Item::skuCode).distinct().toList())
                .query((rs, i) -> new Info(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getString(8), (Long) rs.getObject(9, Long.class),
                        (Integer) rs.getObject(10, Integer.class), rs.getInt(11), (Long) rs.getObject(12, Long.class), rs.getString(13)))
                .list().forEach(info -> infos.put(info.skuCode(), info));

        // 1회 최대 구매 수량은 같은 상품의 다른 컬러·사이즈를 합쳐서 봐요
        Map<Long, Integer> perProduct = new LinkedHashMap<>();
        for (Item it : items) {
            Info info = infos.get(it.skuCode());
            if (info != null) perProduct.merge(info.productId(), it.quantity(), Integer::sum);
        }

        List<CartLine> lines = new ArrayList<>();
        for (Item it : items) {
            Info f = infos.get(it.skuCode());
            if (f == null) continue;   // 없는 코드(브라우저에 남은 옛 값)는 조용히 빼요
            LineState state;
            String message = null;
            if (f.price() == null || f.available() == null) {
                state = LineState.UNAVAILABLE;
                message = "판매가 끝난 상품이에요";
            } else if (f.available() <= 0) {
                state = LineState.SOLD_OUT;
                message = "품절이에요";
            } else if (it.quantity() > f.available()) {
                state = LineState.LOW_STOCK;
                message = "재고가 " + f.available() + "개 남았어요. 수량을 줄여 주세요";
            } else if (perProduct.get(f.productId()) > f.maxQty()) {
                state = LineState.OVER_LIMIT;
                message = "이 상품은 한 번에 " + f.maxQty() + "개까지 살 수 있어요 (컬러·사이즈 합계)";
            } else {
                state = LineState.OK;
            }
            lines.add(new CartLine(f.skuCode(), f.productCode(), f.productName(), f.colorCode(), f.colorName(), f.sizeName(),
                    f.imageUrl(), f.price(), it.quantity(), it.selected() == null || it.selected(), f.available(), f.maxQty(),
                    state, message, f.price() == null ? 0 : f.price() * it.quantity(), null, f.listPrice(), f.promoName()));
        }
        int selectedCount = 0;
        long total = 0;
        int quantity = 0;
        for (CartLine l : lines) {
            quantity += l.quantity();
            if (l.selected() && l.state() == LineState.OK) {
                selectedCount++;
                total += l.lineTotal();
            }
        }
        return new CartView(Collections.unmodifiableList(lines), selectedCount, total, quantity);
    }

}
