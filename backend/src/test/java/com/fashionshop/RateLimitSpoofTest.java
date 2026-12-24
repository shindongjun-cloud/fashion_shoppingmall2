package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;

/**
 * 보안 시나리오: IP 꾸미기로 속도 제한 피하기 (점검 02·10)
 * 이 테스트에서는 127.0.0.1을 "믿는 프록시"에서 뺐어요(실제 운영에서 고객이 직접 접속하는 상황과 같아요).
 * 그러면 요청마다 X-Forwarded-For를 다른 값으로 꾸며도 서버는 진짜 접속 주소로 세서 11번째에 막아요.
 */
@TestPropertySource(properties = {
        "shop.rate-limit.enabled=true",
        "server.tomcat.remoteip.internal-proxies=10\\.255\\.255\\.254"
})
class RateLimitSpoofTest extends IntegrationTest {

    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    @Test
    void 믿지_않는_곳에서_온_X_Forwarded_For는_무시해서_IP를_바꿔도_막혀요() throws Exception {
        String body = "{\"loginId\":\"nobody-spoof\",\"password\":\"wrong-pass-1\"}";
        int last = 0;
        for (int i = 1; i <= 11; i++) {
            last = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/login"))
                    .header("Content-Type", "application/json")
                    .header("X-Forwarded-For", "198.51.100." + i)   // 매번 다른 IP인 척
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString()).statusCode();
            if (i <= 10) assertThat(last).as("%d번째", i).isNotEqualTo(429);
        }
        assertThat(last).isEqualTo(429);
    }
}
