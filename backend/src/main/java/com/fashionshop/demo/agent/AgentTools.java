package com.fashionshop.demo.agent;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import com.fashionshop.common.error.BusinessRuleException;

/**
 * 데모용 "에이전트 쪽 도구" — 바깥 AI 서비스가 할 일을 흉내 내요.
 * 우리 공개 에이전트 API(/api/agent/**)를 진짜 HTTP로 불러요(키 검사·한도·기록을 그대로 거쳐요).
 *
 * 체험 화면의 버튼이 이 함수들을 불러요. 나중에 Claude API를 붙이면 같은 함수(searchProducts, viewCart, addToCart,
 * removeFromCart)를 Claude가 쓸 도구로 등록하면 돼요.
 */
@Component
public class AgentTools {

    /** 주고받은 요청·응답 한 쌍 (화면에 그대로 보여 줘요. 키·토큰은 앞부분만) */
    public record Exchange(String method, String path, Map<String, String> requestHeaders, String requestBody, int status, String responseBody) {
    }

    private final Environment env;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public AgentTools(Environment env) {
        this.env = env;
    }

    /** 연결 직후: 1회용 연결 코드 → 갱신 토큰 + 접근 토큰 (2026-12-24 보안 점검 2차 A1) */
    public Exchange exchangeCode(String apiKey, String code) {
        return call("POST", "/api/agent/token", apiKey, null, "{\"code\":" + json(code) + "}");
    }

    public Exchange token(String apiKey, String refreshToken) {
        return call("POST", "/api/agent/token", apiKey, null, "{\"refreshToken\":" + json(refreshToken) + "}");
    }

    /** accessToken은 없어도 돼요(null). 있으면 같이 보내서 요청 기록이 회원 방문으로 묶여요 */
    public Exchange searchProducts(String apiKey, String accessToken, String query) {
        String q = query == null || query.isBlank() ? "" : "?q=" + URLEncoder.encode(query.strip(), StandardCharsets.UTF_8);
        return call("GET", "/api/agent/products" + q, apiKey, accessToken, null);
    }

    public Exchange productDetail(String apiKey, String accessToken, String productCode) {
        return call("GET", "/api/agent/products/" + URLEncoder.encode(productCode, StandardCharsets.UTF_8), apiKey, accessToken, null);
    }

    public Exchange viewCart(String apiKey, String accessToken) {
        return call("GET", "/api/agent/cart", apiKey, accessToken, null);
    }

    public Exchange addToCart(String apiKey, String accessToken, String skuCode, int quantity) {
        return call("POST", "/api/agent/cart/items", apiKey, accessToken, "{\"skuCode\":" + json(skuCode) + ",\"quantity\":" + quantity + "}");
    }

    public Exchange removeFromCart(String apiKey, String accessToken, String skuCode) {
        return call("POST", "/api/agent/cart/remove", apiKey, accessToken, "{\"skuCode\":" + json(skuCode) + "}");
    }

    private Exchange call(String method, String path, String apiKey, String accessToken, String body) {
        Map<String, String> shown = new LinkedHashMap<>();
        var b = HttpRequest.newBuilder(URI.create(baseUrl() + path)).timeout(Duration.ofSeconds(10));
        if (body != null) {
            b.header("Content-Type", "application/json");
            shown.put("Content-Type", "application/json");
        }
        if (apiKey != null) {
            b.header("X-Agent-Key", apiKey);
            shown.put("X-Agent-Key", mask(apiKey, 12));
        }
        if (accessToken != null) {
            b.header("Authorization", "Bearer " + accessToken);
            shown.put("Authorization", "Bearer " + mask(accessToken, 10));
        }
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        try {
            HttpResponse<String> res = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Exchange(method, path, shown, maskBody(body), res.statusCode(), res.body());
        } catch (java.io.IOException e) {
            throw new BusinessRuleException("에이전트 API에 연결하지 못했어요: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessRuleException("요청이 중단됐어요");
        }
    }

    /** 이 서버 자신 (실행 중인 포트) */
    private String baseUrl() {
        String port = env.getProperty("local.server.port", env.getProperty("server.port", "8080"));
        return "http://localhost:" + port;
    }

    static String mask(String secret, int keep) {
        return secret.length() <= keep ? secret : secret.substring(0, keep) + "…";
    }

    /** 요청 본문의 갱신 토큰도 앞부분만 보여 줘요 */
    private static String maskBody(String body) {
        if (body == null) return null;
        return body.replaceAll("(\"refreshToken\":\"rt_[A-Za-z0-9_-]{6})[A-Za-z0-9_-]*", "$1…");
    }

    private static String json(String s) {
        if (s == null) return "null";
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
