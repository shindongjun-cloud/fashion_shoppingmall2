package com.fashionshop.agent;

import java.util.List;
import java.util.Map;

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

    public AgentController(AgentService agents) {
        this.agents = agents;
    }

    // ---------------------------------------------------------------- 관리자

    @GetMapping("/api/admin/agents")
    public List<AgentService.ClientRow> clients(@AuthenticationPrincipal ActiveAdmin admin) {
        return agents.clients(admin);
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

    @GetMapping("/api/agent-connect/{code}")
    public AgentService.ConnectInfo connectInfo(@PathVariable String code, @RequestParam(required = false) String level,
                                                @RequestParam(name = "redirect_uri", required = false) String redirectUri) {
        return agents.connectInfo(code, level, redirectUri);
    }

    public record ConnectForm(String level, Integer days, Integer dailyLimit, String state) {
    }

    @PostMapping("/api/agent-connect/{code}")
    public AgentService.Connected connect(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String code, @RequestBody ConnectForm f) {
        return agents.connect(me.memberId(), code, f.level(), f.days() == null ? AgentService.GRANT_DEFAULT_DAYS : f.days(),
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

    @GetMapping("/api/agent/products")
    public Object products(@RequestHeader(name = "X-Agent-Key", required = false) String key, HttpServletRequest http,
                           @RequestParam(required = false) String q, @RequestParam(required = false) String category,
                           @RequestParam(defaultValue = "1") int page) {
        return agents.products(agents.caller(key, http.getRemoteAddr()), q, category, page);
    }

    @GetMapping("/api/agent/products/{code}")
    public Object product(@RequestHeader(name = "X-Agent-Key", required = false) String key, HttpServletRequest http, @PathVariable String code) {
        return agents.product(agents.caller(key, http.getRemoteAddr()), code)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "상품을 찾을 수 없어요"));
    }

    public record TokenForm(String refreshToken) {
    }

    @PostMapping("/api/agent/token")
    public Map<String, Object> token(@RequestHeader(name = "X-Agent-Key", required = false) String key, HttpServletRequest http, @RequestBody TokenForm f) {
        return agents.token(agents.caller(key, http.getRemoteAddr()), f.refreshToken());
    }

    @GetMapping("/api/agent/cart")
    public Map<String, Object> cart(@RequestHeader(name = "X-Agent-Key", required = false) String key,
                                    @RequestHeader(name = "Authorization", required = false) String bearer, HttpServletRequest http) {
        var c = agents.caller(key, http.getRemoteAddr());
        return agents.viewCart(c, agents.grant(c, bearer));
    }

    public record CartForm(String skuCode, Integer quantity) {
    }

    @PostMapping("/api/agent/cart/items")
    public AgentService.AgentCartResult add(@RequestHeader(name = "X-Agent-Key", required = false) String key,
                                            @RequestHeader(name = "Authorization", required = false) String bearer, HttpServletRequest http,
                                            @RequestBody CartForm f) {
        var c = agents.caller(key, http.getRemoteAddr());
        return agents.add(c, agents.grant(c, bearer), f.skuCode(), f.quantity() == null ? 1 : f.quantity());
    }

    @PostMapping("/api/agent/cart/remove")
    public AgentService.AgentCartResult remove(@RequestHeader(name = "X-Agent-Key", required = false) String key,
                                               @RequestHeader(name = "Authorization", required = false) String bearer, HttpServletRequest http,
                                               @RequestBody CartForm f) {
        var c = agents.caller(key, http.getRemoteAddr());
        return agents.remove(c, agents.grant(c, bearer), f.skuCode());
    }

    @ExceptionHandler(AgentDenied.class)
    public ResponseEntity<Map<String, Object>> denied(AgentDenied e) {
        return ResponseEntity.status(e.status).body(Map.of("problems", List.of(e.getMessage())));
    }
}
