package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;

import com.fashionshop.common.security.RateLimitFilter;

/**
 * 보안 시나리오: 요청 속도 제한 (점검 02·10)
 * 테스트는 127.0.0.1에서 오는데, 127.0.0.1은 "믿는 프록시"라서 X-Forwarded-For로 고객 IP를 흉내 낼 수 있어요.
 * 테스트마다 다른 IP(문서용 주소 203.0.113.x)를 써서 서로 섞이지 않게 해요.
 */
@TestPropertySource(properties = "shop.rate-limit.enabled=true")
class RateLimitTest extends IntegrationTest {

    @LocalServerPort int port;
    @Autowired RateLimitFilter filter;
    final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void clear() {
        filter.reset();
    }

    HttpResponse<String> post(String path, String json, String ip) throws Exception {
        // CSRF 토큰이 없으면 403이지만, 속도 제한은 그보다 먼저 세요(로그인 확인 전에 거절)
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json").header("X-Forwarded-For", ip)
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void 같은_IP의_로그인은_1분에_10번까지_11번째는_429() throws Exception {
        String body = "{\"loginId\":\"nobody-rl\",\"password\":\"wrong-pass-1\"}";
        for (int i = 1; i <= 10; i++) assertThat(post("/api/auth/login", body, "203.0.113.10").statusCode()).as("%d번째", i).isNotEqualTo(429);
        var blocked = post("/api/auth/login", body, "203.0.113.10");
        assertThat(blocked.statusCode()).isEqualTo(429);
        assertThat(blocked.headers().firstValue("Retry-After")).hasValueSatisfying(v -> assertThat(Long.parseLong(v)).isBetween(1L, 60L));
        assertThat(blocked.body()).contains("로그인 시도가 너무 많아요").contains("\"problems\"");
        // 관리자 로그인·비회원 주문 조회도 같은 묶음이라 같이 막혀요 (주소를 바꿔 피할 수 없어요)
        assertThat(post("/api/admin/login", "{}", "203.0.113.10").statusCode()).isEqualTo(429);
        assertThat(post("/api/guest/lookup", "{}", "203.0.113.10").statusCode()).isEqualTo(429);
        // 다른 IP는 영향 없어요 (한 사람 때문에 모두가 막히지 않아요)
        assertThat(post("/api/auth/login", body, "203.0.113.11").statusCode()).isNotEqualTo(429);
        // 같은 IP라도 상품 보기 같은 다른 요청은 그대로 돼요
        var products = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/products"))
                .header("X-Forwarded-For", "203.0.113.10").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(products.statusCode()).isEqualTo(200);
    }

    @Test
    void 인증번호_보내기는_1분에_5번까지() throws Exception {
        for (int i = 1; i <= 5; i++) assertThat(post("/api/auth/password-reset/code", "{}", "203.0.113.20").statusCode()).isNotEqualTo(429);
        var r = post("/api/auth/phone/code", "{}", "203.0.113.20");
        assertThat(r.statusCode()).isEqualTo(429);
        assertThat(r.body()).contains("인증번호 요청이 너무 많아요");
    }

    @Test
    void 가입_주문도_묶음별_한도가_있어요() throws Exception {
        for (int i = 1; i <= 10; i++) post("/api/auth/signup", "{}", "203.0.113.30");
        assertThat(post("/api/auth/signup", "{}", "203.0.113.30").statusCode()).isEqualTo(429);
        for (int i = 1; i <= 30; i++) post("/api/guest/orders", "{}", "203.0.113.31");
        assertThat(post("/api/guest/orders", "{}", "203.0.113.31").statusCode()).isEqualTo(429);
    }

    /** 1분·1시간 창과 전체 API 한도(600회)는 시계를 바꿔 끼워 필터만 따로 확인해요 (실제로 600번 보내지 않으려고) */
    @Test
    void 창이_지나면_다시_되고_1시간_한도와_전체_API_한도도_있어요() throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        var f = new RateLimitFilterProbe(now);

        // 로그인: 1분 10번 → 11번째 막힘 → 1분 지나면 다시 됨
        for (int i = 0; i < 10; i++) assertThat(f.post("/api/auth/login", "198.51.100.1")).isEqualTo(200);
        assertThat(f.post("/api/auth/login", "198.51.100.1")).isEqualTo(429);
        now.addAndGet(60);
        assertThat(f.post("/api/auth/login", "198.51.100.1")).isEqualTo(200);

        // 1시간 50번: 1분 한도를 지켜 1분마다 10번씩 나눠 보내도, 51번째에서 막혀요 (다른 IP로 새로 시작)
        for (int m = 0; m < 5; m++) {
            for (int i = 0; i < 10; i++) assertThat(f.post("/api/auth/login", "198.51.100.3")).isEqualTo(200);
            now.addAndGet(60);
        }
        assertThat(f.post("/api/auth/login", "198.51.100.3")).isEqualTo(429);
        now.addAndGet(3600);
        assertThat(f.post("/api/auth/login", "198.51.100.3")).isEqualTo(200);

        // 전체 API: 1분 600번, 601번째 막힘 (GET도 세요)
        for (int i = 0; i < 600; i++) assertThat(f.get("/api/products", "198.51.100.2")).isEqualTo(200);
        assertThat(f.get("/api/products", "198.51.100.2")).isEqualTo(429);
        // /api 밖(화면 파일 등)은 세지 않아요
        assertThat(f.get("/robots.txt", "198.51.100.2")).isEqualTo(200);
    }

    /** 필터를 직접 불러 보는 도우미 (가짜 시계) */
    static class RateLimitFilterProbe {
        final RateLimitFilter f;

        RateLimitFilterProbe(AtomicLong now) throws Exception {
            var c = RateLimitFilter.class.getDeclaredConstructor(boolean.class, java.util.function.LongSupplier.class);
            c.setAccessible(true);
            f = c.newInstance(true, (java.util.function.LongSupplier) now::get);
        }

        int call(String method, String uri, String ip) throws Exception {
            var req = new MockHttpServletRequest(method, uri);
            req.setRemoteAddr(ip);
            var res = new MockHttpServletResponse();
            f.doFilter(req, res, new MockFilterChain());
            return res.getStatus();
        }

        int post(String uri, String ip) throws Exception { return call("POST", uri, ip); }
        int get(String uri, String ip) throws Exception { return call("GET", uri, ip); }
    }
}
