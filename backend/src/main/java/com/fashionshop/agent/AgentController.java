package com.fashionshop.agent;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.agent.AgentService.AgentDenied;
import com.fashionshop.customer.CustomerAuthFilter.CustomerPrincipal;

import jakarta.servlet.http.HttpServletRequest;

/**
 * AI 에이전트 API 3묶음
 * - /api/admin/agents/... 관리자(최고 관리자): 등록·승인·키·단계·정지
 * - /api/agent-connect/..., /api/me/agents/... 회원: 연결 동의·목록·철회
 * - /api/agent/... 에이전트(X-Agent-Key, Bearer 접근 토큰): 상품 조회·토큰·장바구니 보기·담기·빼기. CSRF 없음(서버 대 서버)
 */
@RestController
public class AgentController {

    private final AgentService agents;
    private final AgentCartStatsService cartStats;
    private final AgentActivityService activity;

    public AgentController(AgentService agents, AgentCartStatsService cartStats, AgentActivityService activity) {
        this.agents = agents;
        this.cartStats = cartStats;
        this.activity = activity;
    }

    // ---------------------------------------------------------------- 관리자

    @GetMapping("/api/admin/agents")
    public List<AgentService.ClientRow> clients(@AuthenticationPrincipal ActiveAdmin admin) {
        return agents.clients(admin);
    }

    /** 에이전트 장바구니 통계 (기본: 최근 30일) */
    @GetMapping("/api/admin/agents/cart-stats")
    public AgentCartStatsService.CartStats cartStats(@AuthenticationPrincipal ActiveAdmin admin,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return cartStats.stats(admin, from, to);
    }

    /** 에이전트 요청 기록: 어디에 들렀고 다음 행동까지 얼마나 걸렸나 (기본 최근 7일, client = 에이전트 코드로 좁히기) */
    @GetMapping("/api/admin/agents/activity")
    public AgentActivityService.Activity activity(@AuthenticationPrincipal ActiveAdmin admin,
            @RequestParam(defaultValue = "7") int days, @RequestParam(required = false) String client) {
        return activity.activity(admin, days, client);
    }

    @PostMapping("/api/admin/agents")
    public Map<String, String> register(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody AgentService.NewClient f) {
        return Map.of("clientCode", agents.register(admin, f));
    }

    @PostMapping("/api/admin/agents/{code}/approve")
    public void approve(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code) {
        agents.approve(admin, code);
    }

    @PostMapping("/api/admin/agents/{code}/keys")
    public AgentService.IssuedKey issueKey(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code) {
        return agents.issueKey(admin, code);
    }

    public record ReasonForm(String reason, String level, String action) {
    }

    @PostMapping("/api/admin/agents/{code}/keys/revoke")
    public void revokeKeys(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code, @RequestBody ReasonForm f) {
        agents.revokeKeys(admin, code, f.reason());
    }

    @PostMapping("/api/admin/agents/{code}/level")
    public void level(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code, @RequestBody ReasonForm f) {
        agents.setLevel(admin, code, f.level());
    }

    @PostMapping("/api/admin/agents/{code}/status")
    public void status(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code, @RequestBody ReasonForm f) {
        agents.changeStatus(admin, code, f.action() == null ? "" : f.action(), f.reason());
    }

    // ---------------------------------------------------------------- 회원

    /** 연결 화면 (로그인한 회원만): 동의 표(consentTicket)를 같이 줘요 */
    @GetMapping("/api/agent-connect/{code}")
    public AgentService.ConnectInfo connectInfo(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String code,
                                                @RequestParam(required = false) String level,
                                                @RequestParam(name = "redirect_uri", required = false) String redirectUri) {
        return agents.consentScreen(me.memberId(), code, level, redirectUri);
    }

    /** consentTicket = 연결 화면에서 받은 동의 표. level은 보내지 않아도 돼요(보내면 표와 같아야 해요) */
    public record ConnectForm(String consentTicket, String level, Integer days, Integer dailyLimit, String state) {
    }

    @PostMapping("/api/agent-connect/{code}")
    public AgentService.Connected connect(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String code, @RequestBody ConnectForm f) {
        return agents.connect(me.memberId(), code, f.consentTicket(), f.level(), f.days() == null ? AgentService.GRANT_DEFAULT_DAYS : f.days(),
                f.dailyLimit() == null ? 30 : f.dailyLimit(), f.state());
    }

    @GetMapping("/api/me/agents")
    public List<AgentService.MyGrant> myGrants(@AuthenticationPrincipal CustomerPrincipal me) {
        return agents.myGrants(me.memberId());
    }

    @PostMapping("/api/me/agents/{grantId}/revoke")
    public List<AgentService.MyGrant> revoke(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable long grantId) {
        agents.revokeMine(me.memberId(), grantId);
        return agents.myGrants(me.memberId());
    }

    // ---------------------------------------------------------------- 에이전트 API
    // 요청마다 "누가(키·위임)·어떤 SKU"를 요청 속성에 넣어 두면 AgentRequestLogFilter가 끝날 때 기록해요

    private AgentService.Caller who(String key, HttpServletRequest http) {
        var c = agents.caller(key, http.getRemoteAddr());
        if (c.clientId() != null) http.setAttribute(AgentRequestLogFilter.CLIENT, c.clientId());
        return c;
    }

    private AgentService.Grant grantOf(AgentService.Caller c, String bearer, HttpServletRequest http) {
        var g = agents.grant(c, bearer);
        http.setAttribute(AgentRequestLogFilter.GRANT, g.grantId());
        return g;
    }

    /** 상품 조회는 토큰이 없어도 돼요. 토큰을 같이 보내면 그 회원의 흐름으로 묶어서 기록해요(토큰이 틀려도 조회는 그대로) */
    private void tagOptionalGrant(AgentService.Caller c, String bearer, HttpServletRequest http) {
        if (bearer == null || bearer.isBlank() || c.clientId() == null) return;
        try {
            grantOf(c, bearer, http);
        } catch (AgentDenied ignored) {
            // 조회에는 토큰이 필요 없어서 무시해요
        }
    }

    @GetMapping("/api/agent/products")
    public Object products(@RequestHeader(name = "X-Agent-Key", required = false) String key,
                           @RequestHeader(name = "Authorization", required = false) String bearer, HttpServletRequest http,
                           @RequestParam(required = false) String q, @RequestParam(required = false) String category,
                           @RequestParam(defaultValue = "1") int page) {
        var c = who(key, http);
        tagOptionalGrant(c, bearer, http);
        return agents.products(c, q, category, page);
    }

    @GetMapping("/api/agent/products/{code}")
    public Object product(@RequestHeader(name = "X-Agent-Key", required = false) String key,
                          @RequestHeader(name = "Authorization", required = false) String bearer, HttpServletRequest http, @PathVariable String code) {
        var c = who(key, http);
        tagOptionalGrant(c, bearer, http);
        return agents.product(c, code)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "상품을 찾을 수 없어요"));
    }

    /** code(연결 직후 1번) 또는 refreshToken(그 뒤) 중 하나 */
    public record TokenForm(String code, String refreshToken) {
    }

    /**
     * 토큰 받기 (X-Agent-Key 필수).
     * - {"code":"ac_…"}: 연결 동의로 받은 1회용 코드 → 갱신 토큰 + 접근 토큰 (갱신 토큰은 이 응답에서만 받아요)
     * - {"refreshToken":"rt_…"}: 접근 토큰만 새로
     */
    @PostMapping("/api/agent/token")
    public Map<String, Object> token(@RequestHeader(name = "X-Agent-Key", required = false) String key, HttpServletRequest http, @RequestBody TokenForm f) {
        var caller = who(key, http);
        Map<String, Object> res;
        if (f.code() != null && !f.code().isBlank()) {
            String refresh = agents.exchangeCode(caller, f.code());
            res = new java.util.LinkedHashMap<>(agents.token(caller, refresh));
            res.put("refreshToken", refresh);
        } else {
            res = agents.token(caller, f.refreshToken());
        }
        // 기록용: 방금 만든 접근 토큰 안의 위임 번호 (토큰 = at_<base64(위임.발급.만료)>.<서명>)
        String at = (String) res.get("accessToken");
        try {
            String payload = new String(java.util.Base64.getUrlDecoder().decode(at.substring(3, at.lastIndexOf('.'))), java.nio.charset.StandardCharsets.UTF_8);
            http.setAttribute(AgentRequestLogFilter.GRANT, Long.parseLong(payload.substring(0, payload.indexOf('.'))));
        } catch (RuntimeException ignored) {
            // 기록만 못 묶을 뿐 응답은 그대로
        }
        return res;
    }

    @GetMapping("/api/agent/cart")
    public Map<String, Object> cart(@RequestHeader(name = "X-Agent-Key", required = false) String key,
                                    @RequestHeader(name = "Authorization", required = false) String bearer, HttpServletRequest http) {
        var c = who(key, http);
        return agents.viewCart(c, grantOf(c, bearer, http));
    }

    public record CartForm(String skuCode, Integer quantity) {
    }

    @PostMapping("/api/agent/cart/items")
    public AgentService.AgentCartResult add(@RequestHeader(name = "X-Agent-Key", required = false) String key,
                                            @RequestHeader(name = "Authorization", required = false) String bearer, HttpServletRequest http,
                                            @RequestBody CartForm f) {
        http.setAttribute(AgentRequestLogFilter.SKU, f.skuCode());
        var c = who(key, http);
        var result = agents.add(c, grantOf(c, bearer, http), f.skuCode(), f.quantity() == null ? 1 : f.quantity());
        if (!result.ok()) http.setAttribute(AgentRequestLogFilter.REJECTED, true);
        return result;
    }

    @PostMapping("/api/agent/cart/remove")
    public AgentService.AgentCartResult remove(@RequestHeader(name = "X-Agent-Key", required = false) String key,
                                               @RequestHeader(name = "Authorization", required = false) String bearer, HttpServletRequest http,
                                               @RequestBody CartForm f) {
        http.setAttribute(AgentRequestLogFilter.SKU, f.skuCode());
        var c = who(key, http);
        return agents.remove(c, grantOf(c, bearer, http), f.skuCode());
    }

    @ExceptionHandler(AgentDenied.class)
    public ResponseEntity<Map<String, Object>> denied(AgentDenied e) {
        return ResponseEntity.status(e.status).body(Map.of("problems", List.of(e.getMessage())));
    }
}
