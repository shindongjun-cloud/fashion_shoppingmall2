package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;

/** 검색엔진·AI 수집기 안내: robots.txt, sitemap.xml (로그인 없이 열려요) */
class SeoTest extends AdminOrderTestBase {

    @org.springframework.beans.factory.annotation.Autowired org.springframework.transaction.PlatformTransactionManager txManager;

    HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void robots와_sitemap이_로그인_없이_열리고_판매_중_상품만_담겨요() throws Exception {
        var robots = get("/robots.txt");
        assertThat(robots.statusCode()).isEqualTo(200);
        assertThat(robots.headers().firstValue("Content-Type").orElse("")).startsWith("text/plain");
        assertThat(robots.body()).contains("User-agent: *").contains("User-agent: GPTBot").contains("User-agent: ClaudeBot")
                .contains("Disallow: /admin").contains("Disallow: /api/").contains("Disallow: /cart")
                .contains("Sitemap: http://localhost:" + port + "/sitemap.xml");

        var map = get("/sitemap.xml");
        assertThat(map.statusCode()).isEqualTo(200);
        assertThat(map.headers().firstValue("Content-Type").orElse("")).contains("xml");
        String pcode = jdbc.queryForObject("SELECT p.product_code FROM sku k JOIN product p ON p.product_id = k.product_id WHERE k.sku_code = ?", String.class, sku);
        assertThat(map.body()).startsWith("<?xml").contains("<loc>http://localhost:" + port + "/products/" + pcode + "</loc><lastmod>")
                .contains("/shop</loc>").doesNotContain("/admin").doesNotContain("/cart");

        // 판매 중지 상품은 빠져요
        new org.springframework.transaction.support.TransactionTemplate(txManager).executeWithoutResult(s -> {   // 상품 변경은 처리 관리자가 있어야 해요(T25)
            jdbc.update("SET @admin_id = ?", superA.adminId());
            jdbc.update("UPDATE product SET status = 'PRODUCT_STATUS.PAUSED' WHERE product_code = ?", pcode);
            jdbc.update("SET @admin_id = NULL");
        });
        assertThat(get("/sitemap.xml").body()).doesNotContain("/products/" + pcode + "<");
    }
}
