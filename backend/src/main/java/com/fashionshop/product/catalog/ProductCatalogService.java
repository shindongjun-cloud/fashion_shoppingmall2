package com.fashionshop.product.catalog;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 고객용 상품 조회. 판매 가능 판정(P-32)은 이 클래스의 SELLABLE_SKU 하나만 써요 (장바구니·주문·에이전트도 나중에 이걸 써요).
 * - 판매 가능 SKU = 상품 판매 중 + 판매 시작 지남 + 컬러 판매 중 + SKU 판매 중
 * - 가용 재고 = 판매 가능 창고·정상 등급 (실재고 − 예약) 합 − 안전 재고 (0 미만이면 0). 품절은 상태가 아니라 이 값이 0인 것
 * - 현재 가격 = 시작이 지난 확정 가격 중 가장 최근 것 (정가)
 * - 판매가 = 정가 − 할인 행사 할인 (PRICE_JOINS). 저장하지 않고 볼 때마다 계산해요 (축소 설계 02-product 정가 설명)
 */
@Service
@Transactional(readOnly = true)
public class ProductCatalogService {

    public static final int PAGE_SIZE = 24;

    /** 판매 가능 SKU + 가용 재고 (WITH 절로 다른 쿼리에 붙여 써요) */
    static final String SELLABLE_SKU = """
            safety AS (
              SELECT COALESCE(MAX(CAST(setting_value AS SIGNED)), 0) AS n
                FROM common_code WHERE code_id = 'INVENTORY_SETTING.SAFETY_STOCK'
            ),
            sellable_sku AS (
              SELECT k.sku_id, k.sku_code, k.product_id, k.product_color_id, k.size_id,
                     GREATEST(0, COALESCE((SELECT SUM(b.on_hand_quantity - b.reserved_quantity)
                                             FROM stock_balance b
                                             JOIN stock_location l ON l.stock_location_id = b.stock_location_id
                                                                  AND l.is_sellable = 1 AND l.status = 'USE_STATUS.ACTIVE'
                                            WHERE b.sku_id = k.sku_id AND b.grade_type = 'STOCK_GRADE.NORMAL'), 0)
                                 - (SELECT n FROM safety)) AS available
                FROM sku k
                JOIN product p        ON p.product_id = k.product_id
                JOIN product_color pc ON pc.product_color_id = k.product_color_id
               WHERE p.status = 'PRODUCT_STATUS.ON_SALE' AND p.sale_start_at <= NOW(3)
                 AND pc.status = 'SALE_STATUS.ON_SALE' AND k.status = 'SALE_STATUS.ON_SALE'
            )""";

    static final String CURRENT_PRICE = """
            (SELECT pp.list_price FROM product_price pp
              WHERE pp.product_id = p.product_id AND pp.status = 'PRICE_STATUS.CONFIRMED' AND pp.start_at <= NOW(3)
              ORDER BY pp.start_at DESC LIMIT 1)""";

    /**
     * 할인 행사 (축소 설계 07-benefit 할인 행사·대상 상품, 03-order 판매가).
     * 지금 진행 중(확정 + 시작 ≤ 지금 < 끝)이고 이 상품이 "적용"인 행사 중 할인이 가장 큰 1개.
     * 할인 = 정률이면 정가 × 율의 10원 미만 버림, 정액이면 그 값. 판매가가 1원 이상이 되게 정가 − 1을 넘지 않아요.
     * "회원만" 행사는 member = true일 때만. 상품 별칭은 p, listExpr = 정가 식.
     */
    public static String promoJoin(String listExpr, boolean member) {
        return """
                 LEFT JOIN LATERAL (
                   SELECT pr.promotion_id, pr.promotion_name, pr.display_text, pr.end_at, pr.discount_type, pr.discount_value,
                          LEAST(IF(pr.discount_type = 'DISCOUNT_TYPE.RATE', FLOOR(%1$s * pr.discount_value / 1000) * 10, pr.discount_value), %1$s - 1) AS discount
                     FROM promotion_product ppx JOIN promotion pr ON pr.promotion_id = ppx.promotion_id
                    WHERE ppx.product_id = p.product_id AND ppx.status = 'PROMOTION_PRODUCT_STATUS.APPLIED'
                      AND pr.status = 'PROMOTION_STATUS.CONFIRMED' AND pr.start_at <= NOW(3) AND pr.end_at > NOW(3)
                      AND %2$s
                    ORDER BY discount DESC, pr.promotion_id LIMIT 1) promo ON TRUE
                """.formatted(listExpr, member ? "TRUE" : "pr.target_customer_type = 'PROMOTION_TARGET_CUSTOMER_TYPE.ALL'");
    }

    /** 정가(lp) + 할인 행사(promo). 상품 별칭 p. 뒤에 PRICE_COLS를 SELECT에 넣어요 */
    public static String priceJoins(boolean member) {
        return """
                 LEFT JOIN LATERAL (
                   SELECT pp.list_price FROM product_price pp
                    WHERE pp.product_id = p.product_id AND pp.status = 'PRICE_STATUS.CONFIRMED' AND pp.start_at <= NOW(3)
                    ORDER BY pp.start_at DESC LIMIT 1) lp ON TRUE
                """ + promoJoin("lp.list_price", member);
    }

    /** priceJoins와 함께: list_price(정가), price(판매가), 행사 정보 */
    public static final String PRICE_COLS = """
            lp.list_price, lp.list_price - COALESCE(promo.discount, 0) AS price, promo.promotion_name AS promo_name,
            promo.display_text AS promo_text, promo.end_at AS promo_end_at, promo.discount_type AS promo_type, promo.discount_value AS promo_value""";

    /** 화면에 보여 줄 행사 정보 (없으면 null). rate = 정가 대비 할인율(%) */
    public record Promo(String name, String text, int rate, LocalDateTime endAt) {}

    static Promo promo(java.sql.ResultSet rs) throws java.sql.SQLException {
        String name = rs.getString("promo_name");
        if (name == null) return null;
        long list = rs.getLong("list_price");
        long price = rs.getLong("price");
        int rate = "DISCOUNT_TYPE.RATE".equals(rs.getString("promo_type")) ? rs.getInt("promo_value")
                : (int) ((list - price) * 100 / Math.max(1, list));
        return new Promo(name, rs.getString("promo_text"), rate, rs.getObject("promo_end_at", LocalDateTime.class));
    }

    // ---------------------------------------------------------------- 응답 모양

    public record ColorChip(String code, String name, String hex) {}

    public record ProductCard(String productCode, String productName, String categoryCode, String categoryName,
                              long price, String imageUrl, String imageAlt, List<ColorChip> colors,
                              boolean soldOut, LocalDateTime saleStartAt, String hoverImageUrl, long listPrice, Promo promotion) {}

    public record Page<T>(List<T> items, int page, int pageSize, long total, int totalPages) {}

    public record CategoryNode(String code, String name, List<CategoryNode> children) {}

    public record Image(String url, String alt, PhotoCredits.Credit credit) {}

    public record SizeOption(String sizeCode, String sizeName, String skuCode, boolean soldOut) {}

    public record ColorOption(String code, String name, String hex, List<Image> images, List<SizeOption> sizes) {}

    public record Measurements(List<String> sizes, List<MeasurementRow> rows) {}

    public record MeasurementRow(String item, List<BigDecimal> values) {}

    public record Notice(String name, String value) {}

    public record ProductDetail(String productCode, String productName, String categoryCode, String categoryName,
                                String parentCategoryCode, String parentCategoryName, long price, String description,
                                Integer seasonYear, String seasonName, int maxOrderQuantity, boolean returnable,
                                String returnLimitReason, List<ColorOption> colors, Measurements measurements,
                                List<Notice> notices, boolean soldOut, long listPrice, Promo promotion) {}

    /** 다른 기능(장바구니·주문)이 쓰는 판매 가능 SKU 정보 */
    public record SellableSku(long skuId, String skuCode, long productId, long price, int available) {}

    private final JdbcClient jdbc;
    private final PhotoCredits credits;

    public ProductCatalogService(JdbcClient jdbc, PhotoCredits credits) {
        this.jdbc = jdbc;
        this.credits = credits;
    }

    // ---------------------------------------------------------------- P-32 판매 가능 판정

    /** 판매 가능하면 SKU 정보, 아니면 비어 있음 (가용 재고가 0이어도 "판매 가능 + 품절"로 돌려줘요) */
    public Optional<SellableSku> findSellableSku(long skuId) {
        return jdbc.sql("WITH " + SELLABLE_SKU + """
                SELECT s.sku_id, s.sku_code, s.product_id, %s AS price, s.available
                  FROM sellable_sku s JOIN product p ON p.product_id = s.product_id
                 WHERE s.sku_id = ?""".formatted(CURRENT_PRICE))
                .param(skuId)
                .query((rs, i) -> new SellableSku(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4), rs.getInt(5)))
                .optional()
                .filter(s -> s.price() > 0);
    }

    /** 장바구니·주문은 화면에 SKU 코드(예: TOP-HD-0001-BK-M)를 써서, 코드로도 찾아요 */
    public Optional<SellableSku> findSellableSkuByCode(String skuCode) {
        if (skuCode == null || skuCode.isBlank()) return Optional.empty();
        return jdbc.sql("SELECT sku_id FROM sku WHERE sku_code = ?").param(skuCode.trim()).query(Long.class).optional()
                .flatMap(this::findSellableSku);
    }

    /** 다른 패키지(장바구니·주문)가 같은 판정 SQL을 쓰게 열어 둬요 */
    public static String sellableSkuSql() {
        return SELLABLE_SKU;
    }

    public static String currentPriceSql() {
        return CURRENT_PRICE;
    }

    // ---------------------------------------------------------------- 카테고리

    public List<CategoryNode> categories() {
        record Row(String code, String name, String parentCode) {}
        List<Row> rows = jdbc.sql("""
                SELECT c.category_code, c.category_name, pc.category_code
                  FROM category c LEFT JOIN category pc ON pc.category_id = c.parent_category_id
                 WHERE c.status = 'CATEGORY_STATUS.ACTIVE'
                 ORDER BY c.parent_category_id IS NOT NULL, c.display_order, c.category_id""")
                .query((rs, i) -> new Row(rs.getString(1), rs.getString(2), rs.getString(3))).list();
        Map<String, List<CategoryNode>> children = new LinkedHashMap<>();
        for (Row r : rows) {
            if (r.parentCode() != null) {
                children.computeIfAbsent(r.parentCode(), k -> new ArrayList<>()).add(new CategoryNode(r.code(), r.name(), List.of()));
            }
        }
        return rows.stream().filter(r -> r.parentCode() == null)
                .map(r -> new CategoryNode(r.code(), r.name(), children.getOrDefault(r.code(), List.of())))
                .toList();
    }

    // ---------------------------------------------------------------- 목록

    /**
     * @param categoryCode 대분류·소분류 코드 (null이면 전체). 대분류면 그 아래 소분류 상품을 모두 보여 줘요
     * @param sort new(신상품순) | priceAsc | priceDesc
     * @param page 1부터
     */
    public Page<ProductCard> list(String categoryCode, String sort, int page) {
        return list(categoryCode, null, sort, page);
    }

    public Page<ProductCard> list(String categoryCode, String keyword, String sort, int page) {
        return list(categoryCode, keyword, sort, page, false);
    }

    /** keyword: 상품 이름·상품 번호에 들어 있는 글자 (대소문자 무시, 공백으로 나누면 모두 들어 있어야 해요) */
    public Page<ProductCard> list(String categoryCode, String keyword, String sort, int page, boolean member) {
        java.util.List<String> words = keyword == null ? java.util.List.of()
                : java.util.Arrays.stream(keyword.replaceAll("[%_\\\\]", " ").strip().split("\\s+")).filter(w -> !w.isEmpty()).limit(5)
                        .map(w -> "%" + w + "%").toList();   // LIKE 특수 문자(% _ \)는 빼고 찾아요
        String kw = " AND (p.product_name LIKE ? OR p.product_code LIKE ?)".repeat(words.size());
        java.util.List<Object> kwParams = new java.util.ArrayList<>();
        for (String w : words) { kwParams.add(w); kwParams.add(w); }
        String orderBy = switch (sort == null ? "new" : sort) {
            case "priceAsc" -> "price ASC, p.product_id DESC";
            case "priceDesc" -> "price DESC, p.product_id DESC";
            default -> "p.sale_start_at DESC, p.product_id DESC";
        };
        int safePage = Math.max(1, page);
        String joins = """
                  FROM product p
                  JOIN category c ON c.category_id = p.category_id
                  LEFT JOIN category pc ON pc.category_id = c.parent_category_id
                """;
        String where = """
                 WHERE p.product_id IN (SELECT product_id FROM sellable_sku)
                   AND (? IS NULL OR c.category_code = ? OR pc.category_code = ?)""" + kw;
        java.util.List<Object> base = new java.util.ArrayList<>(java.util.Arrays.asList(categoryCode, categoryCode, categoryCode));   // null 허용
        base.addAll(kwParams);

        String from = joins + where;
        long total = jdbc.sql("WITH " + SELLABLE_SKU + " SELECT COUNT(*) " + from)
                .params(base.toArray()).query(Long.class).single();

        List<ProductCard> items = jdbc.sql("WITH " + SELLABLE_SKU + """
                , card AS (
                  SELECT p.product_id, p.product_code, p.product_name, c.category_code, c.category_name, p.sale_start_at,
                         %s
                  %s
                )
                SELECT p.product_code, p.product_name, p.category_code, p.category_name, p.price, p.sale_start_at,
                       p.list_price, p.promo_name, p.promo_text, p.promo_end_at, p.promo_type, p.promo_value,
                       (SELECT m.media_url FROM product_media m JOIN product_color pc2 ON pc2.product_color_id = m.product_color_id
                         WHERE m.product_id = p.product_id AND pc2.status = 'SALE_STATUS.ON_SALE' AND m.display_order = 1
                         ORDER BY pc2.display_order LIMIT 1) AS image_url,
                       (SELECT m.alt_text FROM product_media m JOIN product_color pc2 ON pc2.product_color_id = m.product_color_id
                         WHERE m.product_id = p.product_id AND pc2.status = 'SALE_STATUS.ON_SALE' AND m.display_order = 1
                         ORDER BY pc2.display_order LIMIT 1) AS image_alt,
                       (SELECT m.media_url FROM product_media m JOIN product_color pc2 ON pc2.product_color_id = m.product_color_id
                         WHERE m.product_id = p.product_id AND pc2.status = 'SALE_STATUS.ON_SALE' AND m.display_order = 2
                         ORDER BY pc2.display_order LIMIT 1) AS hover_url,
                       (SELECT GROUP_CONCAT(CONCAT(co.color_code, '|', co.color_name, '|', co.color_hex) ORDER BY pc3.display_order SEPARATOR ',')
                          FROM product_color pc3 JOIN color co ON co.color_id = pc3.color_id
                         WHERE pc3.product_id = p.product_id AND pc3.status = 'SALE_STATUS.ON_SALE') AS colors,
                       NOT EXISTS (SELECT 1 FROM sellable_sku s WHERE s.product_id = p.product_id AND s.available > 0) AS sold_out
                  FROM card p
                 WHERE p.price IS NOT NULL
                 ORDER BY %s
                 LIMIT ? OFFSET ?""".formatted(PRICE_COLS, joins + priceJoins(member) + where, orderBy))
                .params(java.util.stream.Stream.concat(base.stream(), java.util.stream.Stream.of(PAGE_SIZE, (safePage - 1) * PAGE_SIZE)).toArray())
                .query((rs, i) -> new ProductCard(rs.getString("product_code"), rs.getString("product_name"),
                        rs.getString("category_code"), rs.getString("category_name"), rs.getLong("price"),
                        rs.getString("image_url"), rs.getString("image_alt"), parseColors(rs.getString("colors")),
                        rs.getBoolean("sold_out"), rs.getObject("sale_start_at", LocalDateTime.class), rs.getString("hover_url"),
                        rs.getLong("list_price"), promo(rs)))
                .list();
        int totalPages = (int) Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE);
        return new Page<>(items, safePage, PAGE_SIZE, total, totalPages);
    }

    private static List<ColorChip> parseColors(String csv) {
        if (csv == null || csv.isBlank()) return List.of();
        List<ColorChip> chips = new ArrayList<>();
        for (String part : csv.split(",")) {
            String[] f = part.split("\\|", 3);
            if (f.length == 3) chips.add(new ColorChip(f[0], f[1], f[2]));
        }
        return chips;
    }

    // ---------------------------------------------------------------- 상세

    public Optional<ProductDetail> detail(String productCode) {
        return detail(productCode, false);
    }

    /** member = 로그인한 회원이면 "회원만" 할인 행사도 적용 */
    public Optional<ProductDetail> detail(String productCode, boolean member) {
        record Head(long id, String code, String name, String catCode, String catName, String parentCode, String parentName,
                    Long price, String description, Integer seasonYear, String seasonName, int maxQty,
                    boolean returnable, String returnReason, long listPrice, Promo promo) {}
        Optional<Head> head = jdbc.sql("WITH " + SELLABLE_SKU + """
                SELECT p.product_id, p.product_code, p.product_name, c.category_code, c.category_name,
                       pc.category_code, pc.category_name, p.product_description,
                       p.season_year, st.customer_code_name, st.admin_code_name, p.max_order_quantity, p.is_returnable, p.return_limit_reason,
                       %s
                  FROM product p
                  JOIN category c ON c.category_id = p.category_id
                  LEFT JOIN category pc ON pc.category_id = c.parent_category_id
                  LEFT JOIN common_code st ON st.code_id = p.season_term
                  %s
                 WHERE p.product_code = ? AND p.product_id IN (SELECT product_id FROM sellable_sku)""".formatted(PRICE_COLS, priceJoins(member)))
                .param(productCode)
                .query((rs, i) -> new Head(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), (Long) rs.getObject("price", Long.class), rs.getString(8),
                        (Integer) rs.getObject(9, Integer.class), rs.getString(10) != null ? rs.getString(10) : rs.getString(11),
                        rs.getInt(12), rs.getBoolean(13), rs.getString(14), rs.getLong("list_price"), promo(rs)))
                .optional()
                .filter(h -> h.price() != null);
        if (head.isEmpty()) return Optional.empty();
        Head h = head.get();

        // 컬러 → 사진·사이즈
        record ColorRow(long pcId, String code, String name, String hex) {}
        List<ColorRow> colorRows = jdbc.sql("""
                SELECT pc.product_color_id, co.color_code, co.color_name, co.color_hex
                  FROM product_color pc JOIN color co ON co.color_id = pc.color_id
                 WHERE pc.product_id = ? AND pc.status = 'SALE_STATUS.ON_SALE'
                 ORDER BY pc.display_order""")
                .param(h.id()).query((rs, i) -> new ColorRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4))).list();
        List<Image> commonImages = jdbc.sql("""
                SELECT media_url, alt_text FROM product_media WHERE product_id = ? AND product_color_id IS NULL ORDER BY display_order""")
                .param(h.id()).query((rs, i) -> new Image(rs.getString(1), rs.getString(2), credits.find(rs.getString(1)))).list();

        boolean anyAvailable = false;
        List<ColorOption> colors = new ArrayList<>();
        for (ColorRow c : colorRows) {
            List<Image> images = new ArrayList<>(jdbc.sql("""
                    SELECT media_url, alt_text FROM product_media WHERE product_id = ? AND product_color_id = ? ORDER BY display_order""")
                    .params(h.id(), c.pcId()).query((rs, i) -> new Image(rs.getString(1), rs.getString(2), credits.find(rs.getString(1)))).list());
            images.addAll(commonImages);
            List<SizeOption> sizes = jdbc.sql("WITH " + SELLABLE_SKU + """
                    SELECT sz.size_code, sz.size_name, s.sku_code, s.available
                      FROM sellable_sku s JOIN size sz ON sz.size_id = s.size_id
                     WHERE s.product_color_id = ?
                     ORDER BY sz.display_order""")
                    .param(c.pcId())
                    .query((rs, i) -> new SizeOption(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4) <= 0))
                    .list();
            if (sizes.stream().anyMatch(s -> !s.soldOut())) anyAvailable = true;
            colors.add(new ColorOption(c.code(), c.name(), c.hex(), images, sizes));
        }

        // 실측표: 행 = 항목, 열 = 사이즈
        List<String> sizeNames = jdbc.sql("""
                SELECT sz.size_name FROM size sz JOIN product p ON p.size_group_id = sz.size_group_id
                 WHERE p.product_id = ? AND sz.status = 'USE_STATUS.ACTIVE' ORDER BY sz.display_order""")
                .param(h.id()).query(String.class).list();
        record MRow(String item, String size, BigDecimal value) {}
        List<MRow> mrows = jdbc.sql("""
                SELECT cc.admin_code_name, sz.size_name, m.measured_value
                  FROM product_measurement m
                  JOIN common_code cc ON cc.code_id = m.measurement_item_code
                  JOIN size sz ON sz.size_id = m.size_id
                 WHERE m.product_id = ?
                 ORDER BY cc.display_order, sz.display_order""")
                .param(h.id()).query((rs, i) -> new MRow(rs.getString(1), rs.getString(2), rs.getBigDecimal(3))).list();
        Map<String, Map<String, BigDecimal>> byItem = new LinkedHashMap<>();
        for (MRow r : mrows) byItem.computeIfAbsent(r.item(), k -> new LinkedHashMap<>()).put(r.size(), r.value());
        List<MeasurementRow> measurementRows = byItem.entrySet().stream()
                .map(e -> new MeasurementRow(e.getKey(), sizeNames.stream().map(s -> e.getValue().get(s)).toList()))
                .toList();

        List<Notice> notices = jdbc.sql("""
                SELECT i.notice_item_name, n.notice_value
                  FROM product_info_notice n JOIN product_info_notice_item i ON i.notice_item_id = n.notice_item_id
                 WHERE n.product_id = ? ORDER BY i.law_item_no""")
                .param(h.id()).query((rs, i) -> new Notice(rs.getString(1), rs.getString(2))).list();

        return Optional.of(new ProductDetail(h.code(), h.name(), h.catCode(), h.catName(), h.parentCode(), h.parentName(),
                h.price(), h.description(), h.seasonYear(), h.seasonName(), h.maxQty(), h.returnable(), h.returnReason(),
                colors, new Measurements(sizeNames, measurementRows), notices, !anyAvailable, h.listPrice(), h.promo()));
    }
}
