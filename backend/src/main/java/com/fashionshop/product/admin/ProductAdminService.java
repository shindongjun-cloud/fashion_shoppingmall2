package com.fashionshop.product.admin;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 상품 도메인 쓰기 함수 (관리자용). 상품 관련 테이블은 이 클래스를 거쳐서만 바꿔요 (데모 데이터도).
 * - 모든 함수는 actorAdminId(작업한 관리자)를 받아 @admin_id로 넘겨요 → 상품·가격·미디어·고시·카테고리는 감사 로그(T25)
 * - "지금"은 항상 DB의 NOW(3)를 써요 (데모는 DbClock으로 과거 시각을 흉내 내요)
 * - DB가 지키는 규칙(CHECK·UK·복합 FK·P-65 트리거)은 DB에 맡기고, 여러 행을 보는 규칙(P-04, P-23, P-28)은 여기서 검사해요
 */
@Service
@Transactional
public class ProductAdminService {

    public record SizeDef(String code, String name) {}

    public record NewProduct(String productCode, String productName, long categoryId, Integer seasonYear,
                             String seasonTerm, long sizeGroupId, String noticeCategoryCode,
                             String description, int maxOrderQuantity,
                             String returnLimitReason) {   // null이면 교환·반품 가능 (P-25)
    }

    private final JdbcClient jdbc;
    private final DbSession dbSession;

    public ProductAdminService(JdbcClient jdbc, DbSession dbSession) {
        this.jdbc = jdbc;
        this.dbSession = dbSession;
    }

    private String actor(long adminId) {
        dbSession.set(DbSession.ADMIN_ID, adminId);
        return "ADMIN:" + adminId;
    }

    private long lastId() {
        return jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
    }

    // ---------------------------------------------------------------- 기준: 카테고리·컬러·사이즈

    /** 카테고리 (parentId가 null이면 최상위). P-04: 상품이 붙은 카테고리 아래에는 하위를 만들 수 없어요 */
    public long createCategory(long adminId, Long parentId, String code, String name, int displayOrder) {
        String by = actor(adminId);
        if (parentId != null) {
            long products = jdbc.sql("SELECT COUNT(*) FROM product WHERE category_id = ?").param(parentId).query(Long.class).single();
            if (products > 0) {
                throw new BusinessRuleException("[P-04] 상품이 붙은 카테고리 아래에는 하위 카테고리를 만들 수 없어요");
            }
        }
        jdbc.sql("""
                INSERT INTO category (parent_category_id, category_code, category_name, display_order, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?)""")
                .params(parentId, code, name, displayOrder, by, by).update();
        return lastId();
    }

    public long createColor(long adminId, String code, String name, String hex, String family, int displayOrder) {
        String by = actor(adminId);
        jdbc.sql("""
                INSERT INTO color (color_code, color_name, color_hex, color_family, display_order, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?)""")
                .params(code, name, hex, family, displayOrder, by, by).update();
        return lastId();
    }

    /** 사이즈 그룹 + 사이즈들 (표시 순서는 넘긴 순서대로 1부터) */
    public long createSizeGroup(long adminId, String name, List<SizeDef> sizes) {
        String by = actor(adminId);
        jdbc.sql("INSERT INTO size_group (size_group_name, created_by, updated_by) VALUES (?, ?, ?)")
                .params(name, by, by).update();
        long groupId = lastId();
        int order = 1;
        for (SizeDef s : sizes) {
            jdbc.sql("""
                    INSERT INTO size (size_group_id, size_code, size_name, display_order, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?)""")
                    .params(groupId, s.code(), s.name(), order++, by, by).update();
        }
        return groupId;
    }

    // ---------------------------------------------------------------- 상품

    /** 상품은 "작성 중"으로 만들어요. 판매는 openSale()의 관문을 통과해야 시작돼요 */
    public long createProduct(long adminId, NewProduct p) {
        String by = actor(adminId);
        long children = jdbc.sql("SELECT COUNT(*) FROM category WHERE parent_category_id = ?").param(p.categoryId()).query(Long.class).single();
        if (children > 0) {
            throw new BusinessRuleException("[P-23] 상품은 맨 아래 단계 카테고리에만 붙일 수 있어요");
        }
        jdbc.sql("""
                INSERT INTO product (product_code, product_name, category_id, season_year, season_term, size_group_id,
                                     notice_category_code, product_description, max_order_quantity,
                                     is_returnable, return_limit_reason, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(p.productCode(), p.productName(), p.categoryId(), p.seasonYear(), p.seasonTerm(), p.sizeGroupId(),
                        p.noticeCategoryCode(), p.description(), p.maxOrderQuantity(),
                        p.returnLimitReason() == null ? 1 : 0, p.returnLimitReason(), by, by)
                .update();
        return lastId();
    }

    /** 상품 컬러 (표시 순서는 다음 번호. 1번 = 대표 컬러) */
    public long addColor(long adminId, long productId, long colorId) {
        String by = actor(adminId);
        jdbc.sql("""
                INSERT INTO product_color (product_id, color_id, display_order, created_by, updated_by)
                SELECT ?, ?, COALESCE(MAX(display_order), 0) + 1, ?, ? FROM product_color WHERE product_id = ?""")
                .params(productId, colorId, by, by, productId).update();
        return lastId();
    }

    /** SKU. 코드 = 상품 코드-컬러 코드-사이즈 코드 (P-35). 사이즈 그룹은 상품에서 복사 (복합 FK가 소속을 보장) */
    public long addSku(long adminId, long productId, long productColorId, long sizeId) {
        String by = actor(adminId);
        jdbc.sql("""
                INSERT INTO sku (product_id, product_color_id, size_group_id, size_id, sku_code, created_by, updated_by)
                SELECT p.product_id, pc.product_color_id, p.size_group_id, s.size_id,
                       CONCAT(p.product_code, '-', c.color_code, '-', s.size_code), ?, ?
                  FROM product p
                  JOIN product_color pc ON pc.product_id = p.product_id AND pc.product_color_id = ?
                  JOIN color c ON c.color_id = pc.color_id
                  JOIN size s ON s.size_id = ?
                 WHERE p.product_id = ?""")
                .params(by, by, productColorId, sizeId, productId).update();
        return lastId();
    }

    /** 상품의 사이즈 그룹에 있는 사용 중인 사이즈 전부로 SKU를 만들어요 */
    public List<Long> addSkusForAllSizes(long adminId, long productId, long productColorId) {
        List<Long> sizeIds = jdbc.sql("""
                SELECT s.size_id FROM size s JOIN product p ON p.size_group_id = s.size_group_id
                 WHERE p.product_id = ? AND s.status = 'USE_STATUS.ACTIVE' ORDER BY s.display_order""")
                .param(productId).query(Long.class).list();
        List<Long> skuIds = new ArrayList<>();
        for (long sizeId : sizeIds) {
            skuIds.add(addSku(adminId, productId, productColorId, sizeId));
        }
        return skuIds;
    }

    /** 사진. productColorId가 null이면 공통 사진. (상품, 컬러) 안에서 다음 순서 (1번 = 대표 사진) */
    public void addMedia(long adminId, long productId, Long productColorId, String url, String altText) {
        String by = actor(adminId);
        jdbc.sql("""
                INSERT INTO product_media (product_id, media_seq, product_color_id, media_url, alt_text, display_order, created_by, updated_by)
                SELECT ?, (SELECT COALESCE(MAX(media_seq), 0) + 1 FROM product_media WHERE product_id = ?), ?, ?, ?,
                       (SELECT COALESCE(MAX(display_order), 0) + 1 FROM product_media WHERE product_id = ? AND product_color_id <=> ?),
                       ?, ?""")
                .params(productId, productId, productColorId, url, altText, productId, productColorId, by, by).update();
    }

    /** 실측 (항목 × 사이즈). 같은 칸이 있으면 값을 바꿔요 */
    public void setMeasurement(long adminId, long productId, String itemCode, long sizeId, BigDecimal value) {
        String by = actor(adminId);
        jdbc.sql("""
                INSERT INTO product_measurement (product_id, measurement_item_code, size_group_id, size_id, measured_value, created_by, updated_by)
                SELECT product_id, ?, size_group_id, ?, ?, ?, ? FROM product WHERE product_id = ?
                ON DUPLICATE KEY UPDATE measured_value = VALUES(measured_value), updated_by = VALUES(updated_by)""")
                .params(itemCode, sizeId, value, by, by, productId).update();
    }

    /** 상품정보제공고시: 법령 항목 번호 → 내용. 상품의 고시 품목에 속한 항목만 (복합 FK) */
    public void setNotices(long adminId, long productId, Map<Integer, String> valuesByLawItemNo) {
        String by = actor(adminId);
        for (var e : valuesByLawItemNo.entrySet()) {
            int updated = jdbc.sql("""
                    INSERT INTO product_info_notice (product_id, notice_item_id, notice_category_code, notice_value, created_by, updated_by)
                    SELECT p.product_id, i.notice_item_id, p.notice_category_code, ?, ?, ?
                      FROM product p
                      JOIN product_info_notice_item i ON i.notice_category_code = p.notice_category_code
                                                     AND i.law_item_no = ? AND i.status = 'USE_END_STATUS.ACTIVE'
                     WHERE p.product_id = ?
                    ON DUPLICATE KEY UPDATE notice_value = VALUES(notice_value), updated_by = VALUES(updated_by)""")
                    .params(e.getValue(), by, by, e.getKey(), productId).update();
            if (updated == 0) {
                throw new BusinessRuleException("[P-51] 이 상품의 고시 품목에 " + e.getKey() + "번 항목이 없어요");
            }
        }
    }

    // ---------------------------------------------------------------- 가격 (작성자 ≠ 확정자)

    /** 가격 작성 (작성 중). startAt이 null이면 "확정하는 즉시 적용" */
    public void createPriceDraft(long adminId, long productId, LocalDateTime startAt, long listPrice, String reason) {
        String by = actor(adminId);
        jdbc.sql("""
                INSERT INTO product_price (product_id, start_at, list_price, price_reason, created_by, updated_by)
                VALUES (?, COALESCE(?, NOW(3)), ?, ?, ?, ?)""")
                .params(productId, startAt, listPrice, reason, by, by).update();
    }

    /**
     * 가격 확정. 작성자와 다른 관리자만 (P-67, DB CHECK).
     * 시작 일시가 이미 지났으면 확정 시각으로 당겨요 (P-69: 확정 가격의 시작 ≥ 확정 시각)
     */
    public void confirmPrice(long confirmerAdminId, long productId, LocalDateTime draftStartAt) {
        String by = actor(confirmerAdminId);
        int n = jdbc.sql("""
                UPDATE product_price
                   SET status = 'PRICE_STATUS.CONFIRMED', price_confirmed_by_id = ?, start_at = GREATEST(start_at, NOW(3)), updated_by = ?
                 WHERE product_id = ? AND start_at = ? AND status = 'PRICE_STATUS.DRAFT'""")
                .params(confirmerAdminId, by, productId, draftStartAt).update();
        if (n == 0) {
            throw new BusinessRuleException("확정할 작성 중 가격이 없어요");
        }
    }

    // ---------------------------------------------------------------- 판매 시작 (P-28 판매 관문)

    /**
     * 판매 시작. saleStartAt이 null이면 지금. 관문 5가지를 모두 확인하고, 안 맞는 것을 한꺼번에 알려 줘요.
     * ① 판매 시작 시점에 적용되는 확정 가격 ② 판매 중 컬러 ≥ 1 ③ 판매 중 컬러마다 판매 중 SKU ≥ 1 + 순서 1번 사진
     * ④ 필수 고시 모두 ⑤ 사이즈 그룹의 모든 사이즈에 실측 ≥ 1
     */
    public void openSale(long adminId, long productId, LocalDateTime saleStartAt) {
        String by = actor(adminId);
        LocalDateTime start = saleStartAt != null ? saleStartAt
                : jdbc.sql("SELECT NOW(3)").query(LocalDateTime.class).single();
        List<String> problems = new ArrayList<>();

        long price = jdbc.sql("""
                SELECT COUNT(*) FROM product_price
                 WHERE product_id = ? AND status = 'PRICE_STATUS.CONFIRMED' AND start_at <= ?""")
                .params(productId, start).query(Long.class).single();
        if (price == 0) problems.add("[P-28①] 판매 시작 시점에 적용되는 확정 가격이 없어요");

        List<Long> colors = jdbc.sql("SELECT product_color_id FROM product_color WHERE product_id = ? AND status = 'SALE_STATUS.ON_SALE'")
                .param(productId).query(Long.class).list();
        if (colors.isEmpty()) problems.add("[P-28②] 판매 중인 컬러가 없어요");
        for (long pc : colors) {
            long skus = jdbc.sql("SELECT COUNT(*) FROM sku WHERE product_color_id = ? AND status = 'SALE_STATUS.ON_SALE'")
                    .param(pc).query(Long.class).single();
            if (skus == 0) problems.add("[P-28③] 컬러(" + pc + ")에 판매 중인 SKU가 없어요");
            long photo = jdbc.sql("SELECT COUNT(*) FROM product_media WHERE product_id = ? AND product_color_id = ? AND display_order = 1")
                    .params(productId, pc).query(Long.class).single();
            if (photo == 0) problems.add("[P-28③] 컬러(" + pc + ")에 대표 사진(1번)이 없어요");
        }

        long missingNotices = jdbc.sql("""
                SELECT COUNT(*) FROM product p
                  JOIN product_info_notice_item i ON i.notice_category_code = p.notice_category_code
                                                 AND i.is_required = 1 AND i.status = 'USE_END_STATUS.ACTIVE'
                  LEFT JOIN product_info_notice n ON n.product_id = p.product_id AND n.notice_item_id = i.notice_item_id
                 WHERE p.product_id = ? AND n.product_id IS NULL""")
                .param(productId).query(Long.class).single();
        if (missingNotices > 0) problems.add("[P-28④] 필수 상품정보제공고시 " + missingNotices + "개가 비어 있어요");

        long sizesWithout = jdbc.sql("""
                SELECT COUNT(*) FROM product p
                  JOIN size s ON s.size_group_id = p.size_group_id AND s.status = 'USE_STATUS.ACTIVE'
                 WHERE p.product_id = ?
                   AND NOT EXISTS (SELECT 1 FROM product_measurement m WHERE m.product_id = p.product_id AND m.size_id = s.size_id)""")
                .param(productId).query(Long.class).single();
        if (sizesWithout > 0) problems.add("[P-28⑤] 실측이 없는 사이즈가 " + sizesWithout + "개 있어요");

        if (!problems.isEmpty()) {
            throw new BusinessRuleException(problems);
        }
        jdbc.sql("""
                UPDATE product SET status = 'PRODUCT_STATUS.ON_SALE', sale_start_at = ?, updated_by = ?
                 WHERE product_id = ? AND status IN ('PRODUCT_STATUS.DRAFT', 'PRODUCT_STATUS.PAUSED')""")
                .params(start, by, productId).update();
    }
}
