package com.fashionshop.seo;

import java.time.LocalDate;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.product.catalog.ProductCatalogService;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 검색엔진·AI 수집기 안내 (GEO 작은 부분, 2026-12-22)
 * - /robots.txt: 상품·분류 페이지는 읽어도 되고, 관리자·마이 페이지·장바구니·주문·API는 읽지 말라고 알려요. AI 수집기 이름도 적어서 허용을 분명히 해요
 * - /sitemap.xml: 판매 중인 상품·분류 페이지 목록과 마지막 수정일. DB에서 바로 만들어서 상품이 바뀌면 따라가요
 * 주소의 앞부분(https://도메인)은 shop.seo.public-base-url(SHOP_PUBLIC_BASE_URL)이 있으면 그걸, 없으면 요청 주소를 써요.
 * 개발 서버(5173)는 vite.config.ts가 이 두 주소를 백엔드로 넘겨요.
 */
@RestController
public class SeoController {

    /** AI 검색·쇼핑 도우미 수집기 (2026-12 기준 각 회사 안내 이름, 바뀔 수 있어서 검증 필요) */
    static final List<String> AI_BOTS = List.of("GPTBot", "OAI-SearchBot", "ChatGPT-User", "ClaudeBot", "Claude-SearchBot", "Claude-User",
            "PerplexityBot", "Google-Extended");

    /** 사람 전용·개인 화면: 수집하지 않게 */
    static final List<String> PRIVATE = List.of("/admin", "/api/", "/my", "/cart", "/checkout", "/orders", "/guest/", "/payment/", "/agent/",
            "/dev/", "/login", "/signup", "/find-id", "/password-reset");

    private final JdbcClient jdbc;
    private final String publicBaseUrl;

    public SeoController(JdbcClient jdbc, @Value("${shop.seo.public-base-url:}") String publicBaseUrl) {
        this.jdbc = jdbc;
        this.publicBaseUrl = publicBaseUrl == null ? "" : publicBaseUrl.replaceAll("/+$", "");
    }

    String base(HttpServletRequest req) {
        if (!publicBaseUrl.isBlank()) return publicBaseUrl;
        String host = req.getHeader("Host");
        if (host == null || !host.matches("[A-Za-z0-9.\\-]+(:\\d+)?")) host = req.getServerName() + ":" + req.getServerPort();   // 이상한 Host는 쓰지 않아요
        return req.getScheme() + "://" + host;
    }

    @GetMapping(value = "/robots.txt", produces = "text/plain;charset=UTF-8")
    public ResponseEntity<String> robots(HttpServletRequest req) {
        StringBuilder rules = new StringBuilder("Allow: /\n");
        for (String p : PRIVATE) rules.append("Disallow: ").append(p).append('\n');
        StringBuilder b = new StringBuilder();
        b.append("# SLOW ARCHIVE - search engines and AI assistants may read product and category pages.\n");
        b.append("# Private pages (admin, my page, cart, checkout, orders, API) are excluded.\n\n");
        b.append("User-agent: *\n").append(rules).append('\n');
        // 이름을 적은 수집기는 * 묶음을 보지 않아서 같은 규칙을 다시 적어요
        for (String bot : AI_BOTS) b.append("User-agent: ").append(bot).append('\n');
        b.append(rules).append('\n');
        b.append("Sitemap: ").append(base(req)).append("/sitemap.xml\n");
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(java.time.Duration.ofHours(1))).body(b.toString());
    }

    @GetMapping(value = "/sitemap.xml", produces = MediaType.APPLICATION_XML_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> sitemap(HttpServletRequest req) {
        String base = base(req);
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">\n");
        url(b, base + "/", null);
        url(b, base + "/shop", null);
        for (String code : jdbc.sql("SELECT category_code FROM category WHERE status = 'CATEGORY_STATUS.ACTIVE' ORDER BY category_code")
                .query(String.class).list()) url(b, base + "/category/" + code, null);
        jdbc.sql("WITH " + ProductCatalogService.sellableSkuSql() + """
                SELECT p.product_code, DATE(p.updated_at) FROM product p
                 WHERE p.product_id IN (SELECT product_id FROM sellable_sku) ORDER BY p.product_code""")
                .query((rs, i) -> new Object[] { rs.getString(1), rs.getObject(2, LocalDate.class) }).list()
                .forEach(r -> url(b, base + "/products/" + r[0], (LocalDate) r[1]));
        url(b, base + "/policy/guide", null);
        b.append("</urlset>\n");
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(java.time.Duration.ofHours(1))).body(b.toString());
    }

    private static void url(StringBuilder b, String loc, LocalDate lastmod) {
        b.append("  <url><loc>").append(xml(loc)).append("</loc>");
        if (lastmod != null) b.append("<lastmod>").append(lastmod).append("</lastmod>");
        b.append("</url>\n");
    }

    private static String xml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;");
    }
}
