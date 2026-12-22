package com.fashionshop.demo.agent;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.customer.CustomerAuthFilter.CustomerPrincipal;
import com.fashionshop.demo.agent.AgentTools.Exchange;

/**
 * AI 에이전트 체험 화면(/agent/demo)용 API. 데모에서만 켜져요(꺼져 있으면 모두 404).
 * 로그인한 회원 본인의 체험만 다뤄요. 실제 에이전트 API 호출은 DemoAgentPlayground → AgentTools가 해요.
 */
@RestController
public class DemoAgentController {

    private final DemoAgentPlayground playground;

    public DemoAgentController(DemoAgentPlayground playground) {
        this.playground = playground;
    }

    @GetMapping("/api/demo/agent/status")
    public DemoAgentPlayground.Status status(@AuthenticationPrincipal CustomerPrincipal me) {
        return playground.status(me.memberId());
    }

    public record ReceiveForm(String redirectTo) {
    }

    @PostMapping("/api/demo/agent/receive")
    public DemoAgentPlayground.Status receive(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody ReceiveForm f) {
        return playground.receive(me.memberId(), f.redirectTo());
    }

    @PostMapping("/api/demo/agent/token")
    public Exchange token(@AuthenticationPrincipal CustomerPrincipal me) {
        return playground.token(me.memberId());
    }

    @GetMapping("/api/demo/agent/products")
    public Exchange products(@AuthenticationPrincipal CustomerPrincipal me, @RequestParam(required = false) String q) {
        return playground.searchProducts(me.memberId(), q);
    }

    @GetMapping("/api/demo/agent/products/{code}")
    public Exchange product(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String code) {
        return playground.productDetail(me.memberId(), code);
    }

    @GetMapping("/api/demo/agent/cart")
    public Exchange cart(@AuthenticationPrincipal CustomerPrincipal me) {
        return playground.viewCart(me.memberId());
    }

    public record CartForm(String skuCode, Integer quantity) {
    }

    @PostMapping("/api/demo/agent/cart/add")
    public Exchange add(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody CartForm f) {
        return playground.addToCart(me.memberId(), f.skuCode(), f.quantity() == null ? 1 : f.quantity());
    }

    @PostMapping("/api/demo/agent/cart/remove")
    public Exchange remove(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody CartForm f) {
        return playground.removeFromCart(me.memberId(), f.skuCode());
    }

    @PostMapping("/api/demo/agent/reset")
    public void reset(@AuthenticationPrincipal CustomerPrincipal me) {
        playground.reset(me.memberId());
    }
}
