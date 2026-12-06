package com.fashionshop.product.admin;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.product.admin.ProductAdminService.NewProduct;
import com.fashionshop.product.catalog.ProductCatalogService;

/**
 * 관리자 상품 관리 화면 (카페24 "상품 목록·상품 등록·옵션 관리·상품 분류 관리" 참고).
 * 쓰기는 {@link ProductAdminService}(설계 규칙 P-xx)를 거쳐요. 여기는 역할 확인·화면용 조회·상품 코드 → 번호 변환.
 * - 상품 MD·최고 관리자만 고쳐요. 고객센터·물류·마케팅은 보기만
 * - 가격은 작성자와 확정자가 달라야 해요(P-67, DB CHECK): 한 사람이 올리고 다른 사람이 확정
 */
@Service
public class AdminProductService {

    static final Set<String> EDIT_ROLES = Set.of("SUPER", "PRODUCT_MD");
    static final Set<String> VIEW_ROLES = Set.of("SUPER", "PRODUCT_MD", "CS", "WAREHOUSE", "MARKETING");

    private final JdbcClient jdbc;
    private final DbSession session;
    private final ProductAdminService products;

    public AdminProductService(JdbcClient jdbc, DbSession session, ProductAdminService products) {
        this.jdbc = jdbc;
        this.session = session;
        this.products = products;
    }

    // ================================================================ 목록

    public record ProductRow(String productCode, String productName, String categoryPath, String status, Long price, Long draftPrice,
                             String imageUrl, int colorCount, int skuCount, int soldOutSkus, long stock, long available, long sold30d,
                             LocalDateTime saleStartAt, LocalDateTime createdAt) {
    }

    public record StatusCount(String status, long count) {
    }

    public record ProductPage(List<ProductRow> items, int page, int pageSize, long total, int totalPages, List<StatusCount> counts) {
    }

    /** status: ALL / DRAFT / ON_SALE / PAUSED / ENDED. keyword = 상품명·상품 코드. categoryId = 그 카테고리와 하위 */
    @Transactional(readOnly = true)
    public ProductPage list(ActiveAdmin admin, String status, String keyword, Long categoryId, String sort, int page, int size) {
        require(admin, VIEW_ROLES);
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> params = new ArrayList<>();
        String k = keyword == null ? "" : keyword.strip();
        if (!k.isEmpty()) {
            where.append(" AND (p.product_name LIKE ? OR p.product_code LIKE ?)");
            params.add("%" + k.replace("%", "") + "%");
            params.add(k.toUpperCase().replace("%", "") + "%");
        }
        if (categoryId != null) {
            where.append(" AND (p.category_id = ? OR p.category_id IN (SELECT c.category_id FROM category c WHERE c.parent_category_id = ?)"
                    + " OR p.category_id IN (SELECT c2.category_id FROM category c2 JOIN category c1 ON c1.category_id = c2.parent_category_id WHERE c1.parent_category_id = ?))");
            params.add(categoryId); params.add(categoryId); params.add(categoryId);
        }
        List<StatusCount> counts = jdbc.sql("SELECT p.status, COUNT(*) FROM product p" + where + " GROUP BY p.status").params(params)
                .query((rs, i) -> new StatusCount(code(rs.getString(1)), rs.getLong(2))).list();
        if (status != null && !status.isBlank() && !status.equals("ALL")) {
            where.append(" AND p.status = ?");
            params.add("PRODUCT_STATUS." + status);
        }
        long total = jdbc.sql("SELECT COUNT(*) FROM product p" + where).params(params).query(Long.class).single();
        int safeSize = Math.min(Math.max(size, 1), 100);
        int safePage = Math.max(page, 1);
        String order = switch (sort == null ? "" : sort) {
            case "NAME" -> "p.product_name, p.product_id";
            case "SOLD_DESC" -> "sold30d DESC, p.product_id DESC";
            case "STOCK_ASC" -> "available, p.product_id DESC";
            default -> "p.created_at DESC, p.product_id DESC";
        };
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(safeSize);
        pageParams.add((safePage - 1) * safeSize);
        List<ProductRow> rows = jdbc.sql("""
                SELECT p.product_code, p.product_name, p.status, p.sale_start_at, p.created_at,
                       CONCAT_WS(' > ', c2.category_name, c1.category_name, c.category_name) AS path,
                       %s AS price,
                       (SELECT pp.list_price FROM product_price pp WHERE pp.product_id = p.product_id AND pp.status = 'PRICE_STATUS.DRAFT'
                         ORDER BY pp.start_at DESC LIMIT 1) AS draft_price,
                       (SELECT m.media_url FROM product_media m WHERE m.product_id = p.product_id ORDER BY m.product_color_id IS NULL, m.display_order LIMIT 1) AS image,
                       (SELECT COUNT(*) FROM product_color pc WHERE pc.product_id = p.product_id) AS colors,
                       (SELECT COUNT(*) FROM sku k WHERE k.product_id = p.product_id) AS skus,
                       (SELECT COUNT(*) FROM sku k WHERE k.product_id = p.product_id AND k.status = 'SALE_STATUS.ON_SALE'
                           AND IFNULL((SELECT SUM(b.on_hand_quantity - b.reserved_quantity) FROM stock_balance b JOIN stock_location l ON l.stock_location_id = b.stock_location_id
                                        WHERE b.sku_id = k.sku_id AND b.grade_type = 'STOCK_GRADE.NORMAL' AND l.is_sellable = 1), 0) <= 0) AS sold_out,
                       IFNULL((SELECT SUM(b.on_hand_quantity) FROM stock_balance b JOIN sku k ON k.sku_id = b.sku_id
                                WHERE k.product_id = p.product_id AND b.grade_type = 'STOCK_GRADE.NORMAL'), 0) AS stock,
                       IFNULL((SELECT SUM(b.on_hand_quantity - b.reserved_quantity) FROM stock_balance b JOIN sku k ON k.sku_id = b.sku_id
                                JOIN stock_location l ON l.stock_location_id = b.stock_location_id
                                WHERE k.product_id = p.product_id AND b.grade_type = 'STOCK_GRADE.NORMAL' AND l.is_sellable = 1), 0) AS available,
                       (SELECT COUNT(*) FROM order_item oi JOIN orders o ON o.order_id = oi.order_id
                         WHERE oi.product_id = p.product_id AND o.paid_at >= NOW(3) - INTERVAL 30 DAY
                           AND oi.status NOT IN ('ORDER_ITEM_STATUS.AWAITING_PAYMENT', 'ORDER_ITEM_STATUS.CANCELED')) AS sold30d
                  FROM product p JOIN category c ON c.category_id = p.category_id
                  LEFT JOIN category c1 ON c1.category_id = c.parent_category_id
                  LEFT JOIN category c2 ON c2.category_id = c1.parent_category_id
                """.formatted(ProductCatalogService.currentPriceSql()) + where + " ORDER BY " + order + " LIMIT ? OFFSET ?")
                .params(pageParams)
                .query((rs, i) -> new ProductRow(rs.getString("product_code"), rs.getString("product_name"), rs.getString("path"),
                        code(rs.getString("status")), (Long) rs.getObject("price", Long.class), (Long) rs.getObject("draft_price", Long.class),
                        rs.getString("image"), rs.getInt("colors"), rs.getInt("skus"), rs.getInt("sold_out"), rs.getLong("stock"),
                        rs.getLong("available"), rs.getLong("sold30d"), ts(rs.getTimestamp("sale_start_at")), ts(rs.getTimestamp("created_at"))))
                .list();
        return new ProductPage(rows, safePage, safeSize, total, (int) Math.max(1, (total + safeSize - 1) / safeSize), counts);
    }

    // ================================================================ 기준 정보 (등록 화면 선택지)

    public record Option(long id, String code, String name, String extra) {
    }

    public record CategoryNode(long id, Long parentId, String code, String name, int depth, int displayOrder, boolean leaf, long productCount) {
    }

    public record Masters(List<CategoryNode> categories, List<Option> colors, List<Option> sizeGroups, List<Option> noticeCategories,
                         List<Option> measurementItems) {
    }

    @Transactional(readOnly = true)
    public Masters masters(ActiveAdmin admin) {
        require(admin, VIEW_ROLES);
        List<Option> colors = jdbc.sql("SELECT color_id, color_code, color_name, color_hex FROM color ORDER BY display_order, color_id")
                .query((rs, i) -> new Option(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4))).list();
        List<Option> groups = jdbc.sql("""
                SELECT g.size_group_id, '', g.size_group_name,
                       (SELECT GROUP_CONCAT(s.size_name ORDER BY s.display_order SEPARATOR ', ') FROM size s WHERE s.size_group_id = g.size_group_id)
                  FROM size_group g ORDER BY g.size_group_id""")
                .query((rs, i) -> new Option(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4))).list();
        List<Option> notices = codes("NOTICE_CATEGORY");
        List<Option> measures = codes("MEASUREMENT_ITEM");
        return new Masters(categories(), colors, groups, notices, measures);
    }

    private List<Option> codes(String group) {
        return jdbc.sql("SELECT code_value, admin_code_name FROM common_code WHERE code_group_id = ? AND status = 'ACTIVE' ORDER BY display_order")
                .param(group).query((rs, i) -> new Option(0, rs.getString(1), rs.getString(2), null)).list();
    }

    List<CategoryNode> categories() {
        List<Map<String, Object>> all = jdbc.sql("""
                SELECT c.category_id, c.parent_category_id, c.category_code, c.category_name, c.display_order,
                       (SELECT COUNT(*) FROM category x WHERE x.parent_category_id = c.category_id) AS children,
                       (SELECT COUNT(*) FROM product p WHERE p.category_id = c.category_id) AS products
                  FROM category c ORDER BY c.display_order, c.category_id""").query().listOfRows();
        Map<Long, List<Map<String, Object>>> byParent = new LinkedHashMap<>();
        for (var r : all) byParent.computeIfAbsent(r.get("parent_category_id") == null ? 0L : ((Number) r.get("parent_category_id")).longValue(),
                x -> new ArrayList<>()).add(r);
        List<CategoryNode> out = new ArrayList<>();
        walk(byParent, 0L, 0, out);
        return out;
    }

    private void walk(Map<Long, List<Map<String, Object>>> byParent, long parent, int depth, List<CategoryNode> out) {
        for (var r : byParent.getOrDefault(parent, List.of())) {
            long id = ((Number) r.get("category_id")).longValue();
            out.add(new CategoryNode(id, parent == 0 ? null : parent, (String) r.get("category_code"), (String) r.get("category_name"), depth,
                    ((Number) r.get("display_order")).intValue(), ((Number) r.get("children")).longValue() == 0, ((Number) r.get("products")).longValue()));
            walk(byParent, id, depth + 1, out);
        }
    }

    // ================================================================ 상세

    public record SkuRow(long skuId, String skuCode, String sizeName, String status, long stock, long reserved, long available) {
    }

    public record ColorRow(long productColorId, long colorId, String colorName, String colorHex, int displayOrder, String status, List<SkuRow> skus) {
    }

    public record Media(int seq, Long productColorId, String url, String alt, int displayOrder) {
    }

    public record Measure(String itemCode, String itemName, long sizeId, String sizeName, BigDecimal value) {
    }

    public record Notice(int lawItemNo, String name, boolean required, String value) {
    }

    public record Price(LocalDateTime startAt, long listPrice, String reason, String status, String createdBy, String confirmedBy, boolean current) {
    }

    public record SizeOption(long sizeId, String code, String name) {
    }

    public record ProductDetail(String productCode, String productName, long categoryId, String categoryPath, Integer seasonYear, String seasonTerm,
                                long sizeGroupId, String sizeGroupName, List<SizeOption> sizes, String noticeCategory, String description,
                                int maxOrderQuantity, String returnLimitReason, String status, LocalDateTime saleStartAt, List<ColorRow> colors,
                                List<Media> media, List<Measure> measurements, List<Notice> notices, List<Price> prices, List<String> gateProblems,
                                boolean canEdit) {
    }

    @Transactional(readOnly = true)
    public ProductDetail detail(ActiveAdmin admin, String productCode) {
        require(admin, VIEW_ROLES);
        Map<String, Object> p = jdbc.sql("""
                SELECT p.*, g.size_group_name, CONCAT_WS(' > ', c2.category_name, c1.category_name, c.category_name) AS path
                  FROM product p JOIN size_group g ON g.size_group_id = p.size_group_id JOIN category c ON c.category_id = p.category_id
                  LEFT JOIN category c1 ON c1.category_id = c.parent_category_id LEFT JOIN category c2 ON c2.category_id = c1.parent_category_id
                 WHERE p.product_code = ?""").param(productCode).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("상품을 찾을 수 없어요"));
        long id = num(p, "product_id");
        long groupId = num(p, "size_group_id");
        List<SizeOption> sizes = jdbc.sql("SELECT size_id, size_code, size_name FROM size WHERE size_group_id = ? AND status = 'USE_STATUS.ACTIVE' ORDER BY display_order")
                .param(groupId).query((rs, i) -> new SizeOption(rs.getLong(1), rs.getString(2), rs.getString(3))).list();
        List<ColorRow> colors = new ArrayList<>();
        for (var c : jdbc.sql("""
                SELECT pc.product_color_id, c.color_id, c.color_name, c.color_hex, pc.display_order, pc.status FROM product_color pc
                  JOIN color c ON c.color_id = pc.color_id WHERE pc.product_id = ? ORDER BY pc.display_order""").param(id).query().listOfRows()) {
            List<SkuRow> skus = jdbc.sql("""
                    SELECT k.sku_id, k.sku_code, z.size_name, k.status,
                           IFNULL(SUM(b.on_hand_quantity), 0), IFNULL(SUM(b.reserved_quantity), 0),
                           IFNULL(SUM(IF(l.is_sellable = 1, b.on_hand_quantity - b.reserved_quantity, 0)), 0)
                      FROM sku k JOIN size z ON z.size_id = k.size_id
                      LEFT JOIN stock_balance b ON b.sku_id = k.sku_id AND b.grade_type = 'STOCK_GRADE.NORMAL'
                      LEFT JOIN stock_location l ON l.stock_location_id = b.stock_location_id
                     WHERE k.product_color_id = ? GROUP BY k.sku_id, k.sku_code, z.size_name, k.status, z.display_order ORDER BY z.display_order""")
                    .param(c.get("product_color_id"))
                    .query((rs, i) -> new SkuRow(rs.getLong(1), rs.getString(2), rs.getString(3), code(rs.getString(4)), rs.getLong(5), rs.getLong(6), rs.getLong(7)))
                    .list();
            colors.add(new ColorRow(num(c, "product_color_id"), num(c, "color_id"), (String) c.get("color_name"), (String) c.get("color_hex"),
                    (int) num(c, "display_order"), code((String) c.get("status")), skus));
        }
        List<Media> media = jdbc.sql("""
                SELECT media_seq, product_color_id, media_url, alt_text, display_order FROM product_media WHERE product_id = ?
                 ORDER BY product_color_id, display_order""").param(id)
                .query((rs, i) -> new Media(rs.getInt(1), (Long) rs.getObject(2, Long.class), rs.getString(3), rs.getString(4), rs.getInt(5))).list();
        List<Measure> measures = jdbc.sql("""
                SELECT m.measurement_item_code, cc.admin_code_name, m.size_id, z.size_name, m.measured_value FROM product_measurement m
                  JOIN size z ON z.size_id = m.size_id JOIN common_code cc ON cc.code_id = m.measurement_item_code
                 WHERE m.product_id = ? ORDER BY cc.display_order, z.display_order""").param(id)
                .query((rs, i) -> new Measure(code(rs.getString(1)), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getBigDecimal(5))).list();
        List<Notice> notices = jdbc.sql("""
                SELECT i.law_item_no, i.notice_item_name, i.is_required, n.notice_value FROM product_info_notice_item i
                  LEFT JOIN product_info_notice n ON n.notice_item_id = i.notice_item_id AND n.product_id = ?
                 WHERE i.notice_category_code = ? AND i.status = 'USE_END_STATUS.ACTIVE' ORDER BY i.law_item_no""")
                .params(id, p.get("notice_category_code"))
                .query((rs, i) -> new Notice(rs.getInt(1), rs.getString(2), rs.getBoolean(3), rs.getString(4))).list();
        LocalDateTime currentStart = jdbc.sql("""
                SELECT MAX(start_at) FROM product_price WHERE product_id = ? AND status = 'PRICE_STATUS.CONFIRMED' AND start_at <= NOW(3)""")
                .param(id).query(LocalDateTime.class).optional().orElse(null);
        List<Price> prices = jdbc.sql("""
                SELECT pp.start_at, pp.list_price, pp.price_reason, pp.status, w.admin_name, cf.admin_name FROM product_price pp
                  LEFT JOIN admin w ON CONCAT('ADMIN:', w.admin_id) = pp.created_by LEFT JOIN admin cf ON cf.admin_id = pp.price_confirmed_by_id
                 WHERE pp.product_id = ? ORDER BY pp.start_at DESC""").param(id)
                .query((rs, i) -> {
                    LocalDateTime start = ts(rs.getTimestamp(1));
                    return new Price(start, rs.getLong(2), rs.getString(3), code(rs.getString(4)), rs.getString(5), rs.getString(6),
                            start != null && start.equals(currentStart) && "PRICE_STATUS.CONFIRMED".equals(rs.getString(4)));
                }).list();
        return new ProductDetail(productCode, (String) p.get("product_name"), num(p, "category_id"), (String) p.get("path"),
                p.get("season_year") == null ? null : ((Number) p.get("season_year")).intValue(), code((String) p.get("season_term")), groupId,
                (String) p.get("size_group_name"), sizes, code((String) p.get("notice_category_code")), (String) p.get("product_description"),
                (int) num(p, "max_order_quantity"), (String) p.get("return_limit_reason"), code((String) p.get("status")),
                (LocalDateTime) p.get("sale_start_at"), colors, media, measures, notices, prices, gate(id), EDIT_ROLES.contains(admin.roleCode()));
    }

    /** 판매 관문(P-28) 미리 보기: 지금 판매 시작하면 막히는 이유들 */
    private List<String> gate(long productId) {
        List<String> problems = new ArrayList<>();
        if (jdbc.sql("SELECT COUNT(*) FROM product_price WHERE product_id = ? AND status = 'PRICE_STATUS.CONFIRMED' AND start_at <= NOW(3)")
                .param(productId).query(Long.class).single() == 0) problems.add("확정된 판매가가 없어요 (가격을 올리고 다른 관리자가 확정)");
        if (jdbc.sql("SELECT COUNT(*) FROM product_color WHERE product_id = ? AND status = 'SALE_STATUS.ON_SALE'").param(productId).query(Long.class).single() == 0) {
            problems.add("판매 중인 컬러가 없어요");
        }
        long noPhoto = jdbc.sql("""
                SELECT COUNT(*) FROM product_color pc WHERE pc.product_id = ? AND pc.status = 'SALE_STATUS.ON_SALE'
                   AND NOT EXISTS (SELECT 1 FROM product_media m WHERE m.product_id = pc.product_id AND m.product_color_id = pc.product_color_id AND m.display_order = 1)""")
                .param(productId).query(Long.class).single();
        if (noPhoto > 0) problems.add("대표 사진(1번)이 없는 컬러가 " + noPhoto + "개 있어요");
        long notices = jdbc.sql("""
                SELECT COUNT(*) FROM product p JOIN product_info_notice_item i ON i.notice_category_code = p.notice_category_code
                   AND i.is_required = 1 AND i.status = 'USE_END_STATUS.ACTIVE'
                  LEFT JOIN product_info_notice n ON n.product_id = p.product_id AND n.notice_item_id = i.notice_item_id
                 WHERE p.product_id = ? AND n.product_id IS NULL""").param(productId).query(Long.class).single();
        if (notices > 0) problems.add("필수 상품정보제공고시 " + notices + "개가 비어 있어요");
        long sizes = jdbc.sql("""
                SELECT COUNT(*) FROM product p JOIN size s ON s.size_group_id = p.size_group_id AND s.status = 'USE_STATUS.ACTIVE'
                 WHERE p.product_id = ? AND NOT EXISTS (SELECT 1 FROM product_measurement m WHERE m.product_id = p.product_id AND m.size_id = s.size_id)""")
                .param(productId).query(Long.class).single();
        if (sizes > 0) problems.add("실측이 없는 사이즈가 " + sizes + "개 있어요");
        return problems;
    }

    // ================================================================ 쓰기 (상품 MD·최고 관리자)

    public record ProductForm(String productCode, String productName, Long categoryId, Integer seasonYear, String seasonTerm, Long sizeGroupId,
                              String noticeCategory, String description, Integer maxOrderQuantity, String returnLimitReason) {
    }

    /** 상품 등록 (작성 중). 코드는 대문자·숫자·- */
    @Transactional
    public String create(ActiveAdmin admin, ProductForm f) {
        require(admin, EDIT_ROLES);
        String code = f.productCode() == null ? "" : f.productCode().strip().toUpperCase();
        if (!code.matches("[A-Z0-9][A-Z0-9-]{1,29}")) throw new BusinessRuleException("상품 코드는 영문 대문자·숫자·- 로 2~30자예요");
        String name = required(f.productName(), "상품명", 200);
        if (f.categoryId() == null) throw new BusinessRuleException("카테고리를 골라 주세요");
        if (f.sizeGroupId() == null) throw new BusinessRuleException("사이즈 그룹을 골라 주세요");
        if (f.noticeCategory() == null || f.noticeCategory().isBlank()) throw new BusinessRuleException("상품정보제공고시 품목을 골라 주세요");
        if ((f.seasonYear() == null) != (f.seasonTerm() == null || f.seasonTerm().isBlank())) throw new BusinessRuleException("시즌은 연도와 봄여름/가을겨울을 함께 넣어 주세요");
        try {
            products.createProduct(admin.adminId(), new NewProduct(code, name, f.categoryId(), f.seasonYear(),
                    f.seasonTerm() == null || f.seasonTerm().isBlank() ? null : "SEASON_TERM." + f.seasonTerm(), f.sizeGroupId(),
                    "NOTICE_CATEGORY." + f.noticeCategory(), blankToNull(f.description()), f.maxOrderQuantity() == null ? 5 : f.maxOrderQuantity(),
                    blankToNull(f.returnLimitReason())));
        } catch (DuplicateKeyException e) {
            throw new BusinessRuleException("이미 있는 상품 코드예요 (" + code + ")");
        } catch (DataAccessException e) {
            throw new BusinessRuleException("상품을 저장하지 못했어요: " + rootMessage(e));
        }
        return code;
    }

    /** 기본 정보 고치기 (코드·카테고리·사이즈 그룹·고시 품목은 판매 시작 뒤 못 바꿔요: 주문·고시와 맞물려서) */
    @Transactional
    public void update(ActiveAdmin admin, String productCode, ProductForm f) {
        require(admin, EDIT_ROLES);
        Map<String, Object> p = product(productCode);
        boolean draft = "PRODUCT_STATUS.DRAFT".equals(p.get("status"));
        String name = required(f.productName(), "상품명", 200);
        int maxQty = f.maxOrderQuantity() == null ? (int) num(p, "max_order_quantity") : f.maxOrderQuantity();
        if (maxQty < 1 || maxQty > 99) throw new BusinessRuleException("1회 최대 주문 수량은 1~99개예요");
        String limit = blankToNull(f.returnLimitReason());
        String by = actor(admin);
        jdbc.sql("""
                UPDATE product SET product_name = ?, product_description = ?, max_order_quantity = ?, season_year = ?, season_term = ?,
                       is_returnable = ?, return_limit_reason = ?, updated_by = ? WHERE product_id = ?""")
                .params(name, blankToNull(f.description()), maxQty, f.seasonYear(),
                        f.seasonTerm() == null || f.seasonTerm().isBlank() ? null : "SEASON_TERM." + f.seasonTerm(),
                        limit == null ? 1 : 0, limit, by, p.get("product_id")).update();
        if (draft && f.categoryId() != null && f.categoryId() != num(p, "category_id")) {
            long children = jdbc.sql("SELECT COUNT(*) FROM category WHERE parent_category_id = ?").param(f.categoryId()).query(Long.class).single();
            if (children > 0) throw new BusinessRuleException("[P-23] 상품은 맨 아래 단계 카테고리에만 붙일 수 있어요");
            jdbc.sql("UPDATE product SET category_id = ?, updated_by = ? WHERE product_id = ?").params(f.categoryId(), by, p.get("product_id")).update();
        }
    }

    /** 컬러 추가 → 사이즈 그룹의 모든 사이즈로 SKU를 같이 만들어요 */
    @Transactional
    public void addColor(ActiveAdmin admin, String productCode, long colorId) {
        require(admin, EDIT_ROLES);
        long id = num(product(productCode), "product_id");
        if (jdbc.sql("SELECT COUNT(*) FROM product_color WHERE product_id = ? AND color_id = ?").params(id, colorId).query(Long.class).single() > 0) {
            throw new BusinessRuleException("이미 넣은 컬러예요");
        }
        long pc = products.addColor(admin.adminId(), id, colorId);
        products.addSkusForAllSizes(admin.adminId(), id, pc);
    }

    /** 컬러·SKU 판매 상태: ON_SALE / PAUSED(일시 중지) / ENDED(단종) */
    @Transactional
    public void setColorStatus(ActiveAdmin admin, String productCode, long productColorId, String status) {
        require(admin, EDIT_ROLES);
        String st = saleStatus(status);
        long id = num(product(productCode), "product_id");
        int n = jdbc.sql("UPDATE product_color SET status = ?, updated_by = ? WHERE product_color_id = ? AND product_id = ?")
                .params(st, actor(admin), productColorId, id).update();
        if (n == 0) throw new BusinessRuleException("컬러를 찾을 수 없어요");
    }

    @Transactional
    public void setSkuStatus(ActiveAdmin admin, String productCode, long skuId, String status) {
        require(admin, EDIT_ROLES);
        String st = saleStatus(status);
        long id = num(product(productCode), "product_id");
        int n = jdbc.sql("UPDATE sku SET status = ?, updated_by = ? WHERE sku_id = ? AND product_id = ?").params(st, actor(admin), skuId, id).update();
        if (n == 0) throw new BusinessRuleException("SKU를 찾을 수 없어요");
    }

    /** 사진 추가: https 주소 또는 /products/... (사이트 안 파일). 컬러별 순서는 다음 번호 */
    @Transactional
    public void addMedia(ActiveAdmin admin, String productCode, Long productColorId, String url, String alt) {
        require(admin, EDIT_ROLES);
        String u = url == null ? "" : url.strip();
        if (!(u.startsWith("https://") || u.startsWith("/"))) throw new BusinessRuleException("사진 주소는 https:// 또는 / 로 시작해야 해요");
        String a = required(alt, "사진 설명(대체 텍스트)", 300);
        long id = num(product(productCode), "product_id");
        products.addMedia(admin.adminId(), id, productColorId, u, a);
    }

    @Transactional
    public void removeMedia(ActiveAdmin admin, String productCode, int mediaSeq) {
        require(admin, EDIT_ROLES);
        Map<String, Object> p = product(productCode);
        actor(admin);
        Map<String, Object> m = jdbc.sql("SELECT product_color_id, display_order FROM product_media WHERE product_id = ? AND media_seq = ?")
                .params(p.get("product_id"), mediaSeq).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("사진을 찾을 수 없어요"));
        if ("PRODUCT_STATUS.ON_SALE".equals(p.get("status")) && num(m, "display_order") == 1) {
            throw new BusinessRuleException("판매 중인 상품의 대표 사진은 다른 사진을 먼저 올린 뒤 지울 수 있어요");
        }
        jdbc.sql("DELETE FROM product_media WHERE product_id = ? AND media_seq = ?").params(p.get("product_id"), mediaSeq).update();
        // 뒤 사진을 한 칸씩 당겨요 (대표 사진 = 1번 유지)
        jdbc.sql("""
                UPDATE product_media SET display_order = display_order - 1, updated_by = ?
                 WHERE product_id = ? AND product_color_id <=> ? AND display_order > ? ORDER BY display_order""")
                .params("ADMIN:" + admin.adminId(), p.get("product_id"), m.get("product_color_id"), m.get("display_order")).update();
    }

    /** 실측 저장: 항목 코드 → (사이즈 번호 → 값 cm). 빈 값은 지워요 */
    @Transactional
    public void saveMeasurements(ActiveAdmin admin, String productCode, Map<String, Map<Long, BigDecimal>> values) {
        require(admin, EDIT_ROLES);
        long id = num(product(productCode), "product_id");
        String by = actor(admin);
        for (var item : values.entrySet()) {
            String itemCode = "MEASUREMENT_ITEM." + item.getKey();
            for (var v : item.getValue().entrySet()) {
                if (v.getValue() == null) {
                    jdbc.sql("DELETE FROM product_measurement WHERE product_id = ? AND measurement_item_code = ? AND size_id = ?")
                            .params(id, itemCode, v.getKey()).update();
                    continue;
                }
                if (v.getValue().signum() <= 0 || v.getValue().compareTo(new BigDecimal("999.9")) > 0) {
                    throw new BusinessRuleException("실측 값은 0보다 크고 999.9cm 이하예요");
                }
                jdbc.sql("""
                        INSERT INTO product_measurement (product_id, measurement_item_code, size_group_id, size_id, measured_value, created_by, updated_by)
                        SELECT p.product_id, ?, p.size_group_id, ?, ?, ?, ? FROM product p WHERE p.product_id = ?
                        ON DUPLICATE KEY UPDATE measured_value = VALUES(measured_value), updated_by = VALUES(updated_by)""")
                        .params(itemCode, v.getKey(), v.getValue(), by, by, id).update();
            }
        }
    }

    /** 고시 저장: 법정 항목 번호 → 값 */
    @Transactional
    public void saveNotices(ActiveAdmin admin, String productCode, Map<Integer, String> values) {
        require(admin, EDIT_ROLES);
        long id = num(product(productCode), "product_id");
        Map<Integer, String> clean = new LinkedHashMap<>();
        values.forEach((k, v) -> { if (v != null && !v.isBlank()) clean.put(k, v.strip()); });
        products.setNotices(admin.adminId(), id, clean);
    }

    /** 가격 올리기(작성 중). startAt이 비면 확정하는 즉시. 10원 단위 */
    @Transactional
    public void draftPrice(ActiveAdmin admin, String productCode, long listPrice, LocalDateTime startAt, String reason) {
        require(admin, EDIT_ROLES);
        if (listPrice <= 0 || listPrice % 10 != 0) throw new BusinessRuleException("판매가는 10원 단위로 넣어 주세요");
        long id = num(product(productCode), "product_id");
        if (jdbc.sql("SELECT COUNT(*) FROM product_price WHERE product_id = ? AND status = 'PRICE_STATUS.DRAFT'").param(id).query(Long.class).single() > 0) {
            throw new BusinessRuleException("확정 기다리는 가격이 이미 있어요. 확정하거나 취소한 뒤 올려 주세요");
        }
        try {
            products.createPriceDraft(admin.adminId(), id, startAt, listPrice, required(reason, "가격 사유", 300));
        } catch (DuplicateKeyException e) {
            throw new BusinessRuleException("같은 시작 시각의 가격이 이미 있어요");
        }
    }

    /** 가격 확정: 올린 사람과 다른 관리자만 (P-67) */
    @Transactional
    public void confirmPrice(ActiveAdmin admin, String productCode) {
        require(admin, EDIT_ROLES);
        long id = num(product(productCode), "product_id");
        Map<String, Object> d = jdbc.sql("SELECT start_at, created_by FROM product_price WHERE product_id = ? AND status = 'PRICE_STATUS.DRAFT'")
                .param(id).query().listOfRows().stream().findFirst().orElseThrow(() -> new BusinessRuleException("확정할 가격이 없어요"));
        if (("ADMIN:" + admin.adminId()).equals(d.get("created_by"))) throw new BusinessRuleException("가격은 올린 사람이 아닌 다른 관리자가 확정해야 해요");
        try {
            products.confirmPrice(admin.adminId(), id, (LocalDateTime) d.get("start_at"));
        } catch (DataAccessException e) {
            throw new BusinessRuleException("가격을 확정하지 못했어요: " + rootMessage(e));
        }
    }

    @Transactional
    public void cancelPrice(ActiveAdmin admin, String productCode) {
        require(admin, EDIT_ROLES);
        long id = num(product(productCode), "product_id");
        int n = jdbc.sql("UPDATE product_price SET status = 'PRICE_STATUS.CANCELED', updated_by = ? WHERE product_id = ? AND status = 'PRICE_STATUS.DRAFT'")
                .params(actor(admin), id).update();
        if (n == 0) throw new BusinessRuleException("취소할 가격이 없어요");
    }

    /** 판매 상태: OPEN(판매 시작, 관문 확인) / PAUSE(일시 중지) / END(판매 종료) */
    @Transactional
    public void setSaleStatus(ActiveAdmin admin, String productCode, String action) {
        require(admin, EDIT_ROLES);
        Map<String, Object> p = product(productCode);
        long id = num(p, "product_id");
        String st = (String) p.get("status");
        switch (action == null ? "" : action) {
            case "OPEN" -> products.openSale(admin.adminId(), id, null);
            case "PAUSE" -> {
                if (!"PRODUCT_STATUS.ON_SALE".equals(st)) throw new BusinessRuleException("판매 중인 상품만 일시 중지할 수 있어요");
                jdbc.sql("UPDATE product SET status = 'PRODUCT_STATUS.PAUSED', updated_by = ? WHERE product_id = ?").params(actor(admin), id).update();
            }
            case "END" -> {
                if ("PRODUCT_STATUS.ENDED".equals(st)) throw new BusinessRuleException("이미 판매 종료된 상품이에요");
                jdbc.sql("UPDATE product SET status = 'PRODUCT_STATUS.ENDED', updated_by = ? WHERE product_id = ?").params(actor(admin), id).update();
            }
            default -> throw new BusinessRuleException("판매 상태 변경을 골라 주세요");
        }
    }

    // ================================================================ 기준 정보 쓰기 (분류·컬러·사이즈 그룹)

    @Transactional
    public long createCategory(ActiveAdmin admin, Long parentId, String code, String name, Integer order) {
        require(admin, EDIT_ROLES);
        String c = code == null ? "" : code.strip().toUpperCase();
        if (!c.matches("[A-Z0-9][A-Z0-9-]{0,29}")) throw new BusinessRuleException("분류 코드는 영문 대문자·숫자·- 예요");
        if (parentId != null) {
            int depth = 0;
            Long cur = parentId;
            while (cur != null) {
                depth++;
                cur = jdbc.sql("SELECT parent_category_id FROM category WHERE category_id = ?").param(cur).query(Long.class).optional().orElse(null);
            }
            if (depth >= 3) throw new BusinessRuleException("분류는 3단계까지 만들 수 있어요");
        }
        try {
            return products.createCategory(admin.adminId(), parentId, c, required(name, "분류 이름", 50), order == null ? 1 : order);
        } catch (DuplicateKeyException e) {
            throw new BusinessRuleException("이미 있는 분류 코드예요");
        }
    }

    @Transactional
    public void renameCategory(ActiveAdmin admin, long categoryId, String name, Integer order) {
        require(admin, EDIT_ROLES);
        int n = jdbc.sql("UPDATE category SET category_name = ?, display_order = COALESCE(?, display_order), updated_by = ? WHERE category_id = ?")
                .params(required(name, "분류 이름", 50), order, actor(admin), categoryId).update();
        if (n == 0) throw new BusinessRuleException("분류를 찾을 수 없어요");
    }

    @Transactional
    public long createColor(ActiveAdmin admin, String code, String name, String hex) {
        require(admin, EDIT_ROLES);
        String c = code == null ? "" : code.strip().toUpperCase();
        if (!c.matches("[A-Z0-9]{1,10}")) throw new BusinessRuleException("컬러 코드는 영문 대문자·숫자 10자까지예요");
        String h = hex == null ? "" : hex.strip();
        if (!h.matches("#[0-9A-Fa-f]{6}")) throw new BusinessRuleException("색상 값은 #RRGGBB 형식이에요");
        String n = required(name, "컬러 이름", 50);
        try {
            int order = jdbc.sql("SELECT IFNULL(MAX(display_order), 0) + 1 FROM color").query(Integer.class).single();
            return products.createColor(admin.adminId(), c, n, h.toUpperCase(), n, order);
        } catch (DuplicateKeyException e) {
            throw new BusinessRuleException("이미 있는 컬러 코드예요");
        }
    }

    @Transactional
    public long createSizeGroup(ActiveAdmin admin, String name, List<String> sizes) {
        require(admin, EDIT_ROLES);
        List<ProductAdminService.SizeDef> defs = new ArrayList<>();
        for (String s : sizes == null ? List.<String>of() : sizes) {
            String v = s == null ? "" : s.strip();
            if (v.isEmpty()) continue;
            if (!v.matches("[A-Za-z0-9]{1,10}")) throw new BusinessRuleException("사이즈는 영문·숫자 10자까지예요 (" + v + ")");
            defs.add(new ProductAdminService.SizeDef(v.toUpperCase(), v.toUpperCase()));
        }
        if (defs.isEmpty()) throw new BusinessRuleException("사이즈를 1개 이상 넣어 주세요");
        try {
            return products.createSizeGroup(admin.adminId(), required(name, "사이즈 그룹 이름", 50), defs);
        } catch (DuplicateKeyException e) {
            throw new BusinessRuleException("이미 있는 사이즈 그룹 이름이거나 사이즈가 겹쳐요");
        }
    }

    // ================================================================ 도우미

    private Map<String, Object> product(String productCode) {
        return jdbc.sql("SELECT product_id, status, category_id, max_order_quantity FROM product WHERE product_code = ? FOR UPDATE").param(productCode)
                .query().listOfRows().stream().findFirst().orElseThrow(() -> new BusinessRuleException("상품을 찾을 수 없어요"));
    }

    private String actor(ActiveAdmin admin) {
        session.set(DbSession.ADMIN_ID, admin.adminId());
        return "ADMIN:" + admin.adminId();
    }

    static void require(ActiveAdmin admin, Set<String> roles) {
        if (admin == null || !roles.contains(admin.roleCode())) {
            throw new BusinessRuleException(roles == EDIT_ROLES ? "상품을 고치는 일은 최고 관리자·상품 MD 역할만 할 수 있어요"
                    : "상품 관리는 최고 관리자·상품 MD·고객센터·물류센터·마케팅 역할만 볼 수 있어요");
        }
    }

    private static String saleStatus(String s) {
        return switch (s == null ? "" : s) {
            case "ON_SALE", "PAUSED", "ENDED" -> "SALE_STATUS." + s;
            default -> throw new BusinessRuleException("판매 상태가 올바르지 않아요");
        };
    }

    static String required(String v, String name, int max) {
        String s = v == null ? "" : v.strip();
        if (s.isEmpty()) throw new BusinessRuleException(name + "을(를) 넣어 주세요");
        if (s.length() > max) throw new BusinessRuleException(name + "은(는) " + max + "자까지예요");
        return s;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    static String code(String id) {
        return id == null ? null : id.substring(id.indexOf('.') + 1);
    }

    private static long num(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v == null ? 0 : ((Number) v).longValue();
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) t = t.getCause();
        return t.getMessage();
    }

    private static LocalDateTime ts(java.sql.Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }
}
