package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.admin.AdminAccountService;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.inventory.InventoryAdminService;
import com.fashionshop.product.admin.ProductAdminService;
import com.fashionshop.product.admin.ProductAdminService.NewProduct;
import com.fashionshop.product.admin.ProductAdminService.SizeDef;
import com.fashionshop.product.catalog.ProductCatalogService;

/** 상품 규칙: 판매 관문(P-28), 가격 작성자 ≠ 확정자(P-67), 확정 가격 수정 금지(P-65), 판매 가능 판정(P-32), 품절, 페이지 */
class ProductTest extends IntegrationTest {

    static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired ProductAdminService products;
    @Autowired ProductCatalogService catalog;
    @Autowired InventoryAdminService inventory;
    @Autowired AdminAccountService admins;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;

    long writer;    // 작성 관리자
    long approver;  // 확정 관리자 (다른 사람)
    long leafCategory;
    long sizeGroup;
    long black;
    long warehouse;
    String tag;

    @BeforeEach
    void setUp() {
        long system = admins.systemAdminId();
        if (admins.countStaff() == 0) {
            long a = admins.createActiveStaff(system, "t1@example.com", "시험1", null, "SUPER", "test-admin-password-1234");
            admins.createActiveStaff(a, "t2@example.com", "시험2", null, "SUPER", "test-admin-password-1234");
        }
        List<Long> staff = jdbc.queryForList("SELECT admin_id FROM admin WHERE admin_type = 'ADMIN_TYPE.STAFF' ORDER BY admin_id LIMIT 2", Long.class);
        writer = staff.get(0);
        approver = staff.get(1);
        tag = "T" + SEQ.incrementAndGet() + System.nanoTime() % 100000;
        long top = products.createCategory(writer, null, "TOP-" + tag, "상의 " + tag, 1);
        leafCategory = products.createCategory(writer, top, "TOP-TS-" + tag, "반팔티 " + tag, 1);
        sizeGroup = products.createSizeGroup(writer, "알파벳 " + tag, List.of(new SizeDef("M", "M"), new SizeDef("L", "L")));
        black = products.createColor(writer, ("B" + tag).substring(0, Math.min(10, tag.length() + 1)), "블랙", "#111111", "블랙", 1);
        warehouse = inventory.createWarehouse(writer, ("W" + tag).substring(0, Math.min(20, tag.length() + 1)), "창고", "12345", "경기도 시험시 1");
    }

    /** 관문을 모두 채운 상품 (가격만 선택) */
    private long readyProduct(boolean withPrice) {
        long id = products.createProduct(writer, new NewProduct("P-" + tag, "시험 티셔츠 " + tag, leafCategory, 2026, "SEASON_TERM.SS",
                sizeGroup, "NOTICE_CATEGORY.CLOTHING", "설명", 3, null));
        long pc = products.addColor(writer, id, black);
        List<Long> skus = products.addSkusForAllSizes(writer, id, pc);
        products.addMedia(writer, id, pc, "https://images.example.com/a.jpg", "블랙 티셔츠");
        for (long sizeId : jdbc.queryForList("SELECT size_id FROM size WHERE size_group_id = ?", Long.class, sizeGroup)) {
            products.setMeasurement(writer, id, "MEASUREMENT_ITEM.LENGTH", sizeId, new BigDecimal("70.5"));
        }
        products.setNotices(writer, id, Map.of(1, "면 100%", 2, "블랙", 3, "M, L", 4, "시험상사", 5, "대한민국",
                6, "찬물 손세탁", 7, "2026-03", 8, "관련 법 및 소비자분쟁해결기준에 따름", 9, "고객센터 1588-0000"));
        if (withPrice) {
            LocalDateTime start = jdbc.queryForObject("SELECT NOW(3)", LocalDateTime.class);
            products.createPriceDraft(writer, id, start, 29000, "첫 출시");
            products.confirmPrice(approver, id, start);
        }
        inventory.receiveOpeningStock(writer, warehouse, Map.of(skus.get(0), 5));   // M만 5개, L은 품절
        return id;
    }

    @Test
    void 판매_관문은_빠진_것을_모두_알려_주고_막는다() {
        long id = products.createProduct(writer, new NewProduct("E-" + tag, "빈 상품", leafCategory, null, null,
                sizeGroup, "NOTICE_CATEGORY.CLOTHING", null, 1, null));
        assertThatThrownBy(() -> products.openSale(writer, id, null))
                .isInstanceOf(BusinessRuleException.class)
                .satisfies(e -> assertThat(((BusinessRuleException) e).getProblems())
                        .anyMatch(p -> p.startsWith("[P-28①]"))
                        .anyMatch(p -> p.startsWith("[P-28②]"))
                        .anyMatch(p -> p.startsWith("[P-28④]"))
                        .anyMatch(p -> p.startsWith("[P-28⑤]")));

        long noPrice = readyProduct(false);
        assertThatThrownBy(() -> products.openSale(writer, noPrice, null)).hasMessageContaining("[P-28①]");
    }

    @Test
    void 컬러에_대표_사진이_없으면_판매_못_한다() {
        long id = products.createProduct(writer, new NewProduct("N-" + tag, "사진 없음", leafCategory, null, null,
                sizeGroup, "NOTICE_CATEGORY.CLOTHING", null, 1, null));
        long pc = products.addColor(writer, id, black);
        products.addSkusForAllSizes(writer, id, pc);
        assertThatThrownBy(() -> products.openSale(writer, id, null)).hasMessageContaining("대표 사진");
    }

    @Test
    void 가격_작성자가_스스로_확정하면_DB가_막는다() {
        long id = readyProduct(false);
        LocalDateTime start = jdbc.queryForObject("SELECT NOW(3)", LocalDateTime.class);
        products.createPriceDraft(writer, id, start, 19000, "첫 출시");
        assertThatThrownBy(() -> products.confirmPrice(writer, id, start)).hasMessageContaining("ck_product_price_confirmed_by");
    }

    @Test
    void 확정된_가격은_고칠_수_없다() {
        long id = readyProduct(true);
        assertThatThrownBy(() -> tx.execute(s -> {
            jdbc.update("SET @admin_id = ?", writer);
            return jdbc.update("UPDATE product_price SET list_price = 10000 WHERE product_id = ?", id);
        })).hasMessageContaining("P-65");
        jdbc.execute("SET @admin_id = NULL");
    }

    @Test
    void 판매를_시작한_상품만_보이고_사이즈별_품절이_계산된다() {
        long id = readyProduct(true);
        String code = "P-" + tag;
        assertThat(catalog.detail(code)).isEmpty();                     // 아직 작성 중

        products.openSale(writer, id, null);
        var detail = catalog.detail(code).orElseThrow();
        assertThat(detail.price()).isEqualTo(29000);
        assertThat(detail.colors()).hasSize(1);
        assertThat(detail.colors().get(0).sizes()).extracting(s -> s.sizeCode() + ":" + s.soldOut())
                .containsExactly("M:false", "L:true");                  // L은 입고 0개
        assertThat(detail.soldOut()).isFalse();
        assertThat(detail.notices()).hasSize(9);
        assertThat(detail.measurements().rows()).hasSize(1);

        var page = catalog.list("TOP-" + tag, "new", 1);              // 대분류로 찾아도 소분류 상품이 나와요
        assertThat(page.items()).extracting(c -> c.productCode()).containsExactly(code);
        assertThat(page.items().get(0).imageUrl()).isEqualTo("https://images.example.com/a.jpg");

        long skuL = jdbc.queryForObject("SELECT sku_id FROM sku WHERE sku_code = ?", Long.class, code + "-" + jdbc.queryForObject(
                "SELECT color_code FROM color WHERE color_id = ?", String.class, black) + "-L");
        assertThat(catalog.findSellableSku(skuL)).get().extracting(s -> s.available()).isEqualTo(0);
    }

    @Test
    void 판매_시작_일시가_미래면_아직_안_보인다() {
        long id = readyProduct(true);
        LocalDateTime future = jdbc.queryForObject("SELECT NOW(3) + INTERVAL 7 DAY", LocalDateTime.class);
        products.openSale(writer, id, future);
        assertThat(catalog.detail("P-" + tag)).isEmpty();
    }

    @Test
    void 상품이_붙은_카테고리_아래에는_하위를_못_만든다() {
        readyProduct(false);
        assertThatThrownBy(() -> products.createCategory(writer, leafCategory, "SUB-" + tag, "하위", 1)).hasMessageContaining("P-04");
    }

    @Test
    void 목록은_24개씩_나뉜다() {
        var page = catalog.list(null, "priceAsc", 1);
        assertThat(page.pageSize()).isEqualTo(24);
        assertThat(page.items().size()).isLessThanOrEqualTo(24);
        assertThat(page.totalPages()).isGreaterThanOrEqualTo(1);
    }
}
