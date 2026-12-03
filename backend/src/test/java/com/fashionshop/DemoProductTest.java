package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

import com.fashionshop.admin.AdminAccountService;
import com.fashionshop.demo.DemoProductSeeder;
import com.fashionshop.product.catalog.PhotoCredits;
import com.fashionshop.product.catalog.ProductCatalogService;

/** 데모 상품 넣기: 쓰기 함수만 거치고, 두 번 돌려도 늘지 않고, 가격 확정자 ≠ 작성자, 날짜가 과거로 기록돼요 */
class DemoProductTest extends IntegrationTest {

    @Autowired DemoProductSeeder seeder;
    @Autowired ProductCatalogService catalog;
    @Autowired AdminAccountService admins;
    @Autowired JdbcTemplate jdbc;
    @Autowired PhotoCredits credits;
    @Autowired tools.jackson.databind.json.JsonMapper json;

    @Test
    void 데모_상품은_한_번만_들어가고_모두_판매_중이다() {
        long system = admins.systemAdminId();
        if (admins.countStaff() == 0) {
            long a = admins.createActiveStaff(system, "d1@example.com", "데모1", null, "SUPER", "test-admin-password-1234");
            admins.createActiveStaff(a, "d2@example.com", "데모2", null, "SUPER", "test-admin-password-1234");
        }
        List<Long> staff = jdbc.queryForList("SELECT admin_id FROM admin WHERE admin_type = 'ADMIN_TYPE.STAFF' ORDER BY admin_id LIMIT 2", Long.class);
        var file = new ClassPathResource("demo/test-products.json");

        assertThat(seeder.seed(file, staff.get(0), staff.get(1))).isEqualTo(6);
        assertThat(seeder.seed(file, staff.get(0), staff.get(1))).isZero();   // 두 번째는 건너뜀

        String demo = "p.product_code LIKE '26%'";
        assertThat(count("SELECT COUNT(*) FROM product p WHERE " + demo + " AND p.status = 'PRODUCT_STATUS.ON_SALE'")).isEqualTo(6);
        // 가격: 작성 = 관리자1, 확정 = 관리자2, 판매 시작은 2026-01-05 ~ 2026-11-30
        assertThat(count("SELECT COUNT(*) FROM product_price pp JOIN product p USING (product_id) WHERE " + demo
                + " AND pp.created_by = 'ADMIN:" + staff.get(0) + "' AND pp.price_confirmed_by_id = " + staff.get(1))).isEqualTo(6);
        assertThat(count("SELECT COUNT(*) FROM product p WHERE " + demo
                + " AND p.sale_start_at BETWEEN '2026-01-05' AND '2026-11-30 23:59:59'")).isEqualTo(6);
        // 작성 일시도 판매 시작 3일 전으로 기록돼요 (DB 시계 돌리기)
        assertThat(count("SELECT COUNT(*) FROM product p WHERE " + demo
                + " AND TIMESTAMPDIFF(DAY, p.created_at, p.sale_start_at) = 3")).isEqualTo(6);
        // 컬러가 여럿인 상품: 컬러마다 사진 1장 + 사이즈별 SKU + 재고 (첫 코트 = 블랙·네이비)
        assertThat(count("SELECT COUNT(*) FROM product_color pc JOIN product p USING (product_id) WHERE " + demo)).isEqualTo(7);
        assertThat(count("SELECT COUNT(*) FROM product p WHERE " + demo
                + " AND (SELECT COUNT(*) FROM product_color c WHERE c.product_id = p.product_id) = 2")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM product_color pc JOIN product p USING (product_id) WHERE " + demo
                + " AND NOT EXISTS (SELECT 1 FROM product_media m WHERE m.product_color_id = pc.product_color_id)")).isZero();
        assertThat(count("SELECT COUNT(*) FROM product_color pc JOIN product p USING (product_id) WHERE " + demo
                + " AND NOT EXISTS (SELECT 1 FROM sku s WHERE s.product_color_id = pc.product_color_id)")).isZero();
        assertThat(jdbc.queryForObject("SELECT product_description FROM product p WHERE " + demo + " AND p.product_code LIKE '%OUTERCT%'"
                + " AND (SELECT COUNT(*) FROM product_color c WHERE c.product_id = p.product_id) = 2", String.class)).startsWith("블랙, 네이비 컬러로");
        // 양말은 위생 상품이라 반품 제한
        assertThat(count("SELECT COUNT(*) FROM product p WHERE " + demo + " AND p.product_code LIKE '%ACCSK%' AND p.is_returnable = 0")).isEqualTo(1);
        // 고객 화면: 대분류로 찾으면 그 아래 상품이 다 나와요
        assertThat(catalog.list("XOUTER", "priceDesc", 1).total()).isEqualTo(2);
        var cards = catalog.list("XACC", "priceAsc", 1).items();
        assertThat(cards).hasSize(2);
        assertThat(cards.get(0).price()).isLessThanOrEqualTo(cards.get(1).price());
        // 돈은 10원 단위
        assertThat(count("SELECT COUNT(*) FROM product_price pp JOIN product p USING (product_id) WHERE " + demo + " AND MOD(pp.list_price, 10) <> 0")).isZero();
        // 시간 되돌리기는 끝나면 풀려요
        assertThat(jdbc.queryForObject("SELECT YEAR(NOW()) >= 2026 AND ABS(TIMESTAMPDIFF(MINUTE, NOW(), UTC_TIMESTAMP() + INTERVAL 9 HOUR)) < 5", Boolean.class)).isTrue();
    }

    @Test
    void 실제_데모_사진은_모두_작가_출처를_찾을_수_있다() throws Exception {
        // products.json 모양이 바뀌어도 출처(작가 + Unsplash)가 사라지지 않게 (사진 아래 표시 = 라이선스 조건, 검증 필요)
        var root = json.readTree(new ClassPathResource("demo/products.json").getInputStream());
        int n = 0;
        for (var top : root.path("categories")) for (var leaf : top.path("children")) for (var product : leaf.path("products"))
            for (var photo : product.path("colors")) {
                assertThat(credits.find(photo.path("url").asString())).as(photo.path("photoId").asString()).isNotNull();
                n++;
            }
        assertThat(n).isGreaterThan(100);
    }

    private long count(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }
}
