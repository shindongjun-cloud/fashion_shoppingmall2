package com.fashionshop.agent;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * AI 에이전트 요청 기록 (V39 agent_request_log): /api/agent/** 요청이 끝날 때마다 1행을 적어요.
 * - 누가: 컨트롤러가 키·토큰을 확인한 뒤 요청 속성(CLIENT, GRANT)에 넣어 둔 값. 키가 무효면 비어 있어요
 * - 무엇을: 주소로 정해요(검색·상품 보기·토큰·장바구니 보기·담기·빼기). 담기·빼기의 SKU는 컨트롤러가 SKU 속성에 넣어요
 * - 결과: 응답 상태 코드와 처리 시간, 담기 거절(응답은 200이어도 규칙 때문에 못 담음)
 * 기록이 실패해도 에이전트 응답은 그대로 나가요(경고 로그만). 쿠키·IP 원문은 적지 않아요.
 */
@Component
public class AgentRequestLogFilter extends OncePerRequestFilter {

    public static final String CLIENT = "agentLog.clientId";
    public static final String GRANT = "agentLog.grantId";
    public static final String SKU = "agentLog.skuCode";
    public static final String REJECTED = "agentLog.rejected";

    private static final Logger log = LoggerFactory.getLogger(AgentRequestLogFilter.class);
    private static final String PRODUCTS = "/api/agent/products";

    private final JdbcClient jdbc;

    public AgentRequestLogFilter(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        return !req.getRequestURI().startsWith("/api/agent/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        long started = System.nanoTime();
        boolean finished = false;
        try {
            chain.doFilter(req, res);
            finished = true;
        } finally {
            record(req, finished ? res.getStatus() : 500, (int) ((System.nanoTime() - started) / 1_000_000));
        }
    }

    /** 주소 → 요청 종류. 모르는 주소면 null (기록 안 함) */
    static String action(String method, String uri) {
        if ("GET".equals(method) && uri.equals(PRODUCTS)) return "SEARCH";
        if ("GET".equals(method) && uri.startsWith(PRODUCTS + "/")) return "PRODUCT";
        if ("POST".equals(method) && uri.equals("/api/agent/token")) return "TOKEN";
        if ("GET".equals(method) && uri.equals("/api/agent/cart")) return "CART_VIEW";
        if ("POST".equals(method) && uri.equals("/api/agent/cart/items")) return "CART_ADD";
        if ("POST".equals(method) && uri.equals("/api/agent/cart/remove")) return "CART_REMOVE";
        return null;
    }

    private void record(HttpServletRequest req, int status, int ms) {
        String uri = req.getRequestURI();
        String action = action(req.getMethod(), uri);
        if (action == null) return;
        String product = null, query = null;
        if ("PRODUCT".equals(action)) product = cut(URLDecoder.decode(uri.substring(PRODUCTS.length() + 1), StandardCharsets.UTF_8), 50);
        if ("SEARCH".equals(action)) {
            String q = req.getParameter("q"), category = req.getParameter("category");
            query = q != null && !q.isBlank() ? cut(q.trim(), 100) : category != null && !category.isBlank() ? cut("분류:" + category.trim(), 100) : null;
        }
        try {
            jdbc.sql("""
                    INSERT INTO agent_request_log (agent_client_id, agent_grant_id, action_type, product_code, sku_code, search_query, status_code, is_rejected, duration_ms, created_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'agent-api')""")
                    .params(req.getAttribute(CLIENT), req.getAttribute(GRANT), action, product, cut((String) req.getAttribute(SKU), 60), query, status,
                            Boolean.TRUE.equals(req.getAttribute(REJECTED)), ms)
                    .update();
        } catch (RuntimeException e) {
            log.warn("에이전트 요청 기록 실패 (응답은 그대로 나가요): {}", e.getMessage());
        }
    }

    private static String cut(String s, int max) {
        return s == null ? null : s.length() > max ? s.substring(0, max) : s;
    }
}
