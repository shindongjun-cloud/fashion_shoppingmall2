package com.fashionshop.cart;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.cart.CartService.CartView;
import com.fashionshop.cart.CartService.Item;
import com.fashionshop.cart.CartService.MergeResult;
import com.fashionshop.customer.CustomerAuthFilter.CustomerPrincipal;

/**
 * 장바구니 API. 회원 장바구니는 로그인 필요, 비회원 미리보기(/preview)만 공개.
 * 바꾸는 요청은 모두 POST (CSRF 토큰 필요)이고, 바뀐 장바구니 전체를 돌려줘요.
 */
@RestController
public class CartController {

    private final CartService cart;

    public CartController(CartService cart) {
        this.cart = cart;
    }

    @GetMapping("/api/cart")
    public CartView view(@AuthenticationPrincipal CustomerPrincipal me) {
        return cart.view(me.memberId());
    }

    public record AddRequest(String skuCode, int quantity) {
    }

    @PostMapping("/api/cart/items")
    public CartView add(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody AddRequest req) {
        return cart.add(me.memberId(), req.skuCode(), req.quantity());
    }

    public record UpdateRequest(Integer quantity, Boolean selected) {
    }

    @PostMapping("/api/cart/items/{skuCode}")
    public CartView update(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String skuCode, @RequestBody UpdateRequest req) {
        return cart.update(me.memberId(), skuCode, req.quantity(), req.selected());
    }

    public record SelectRequest(boolean selected) {
    }

    @PostMapping("/api/cart/selection")
    public CartView selectAll(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody SelectRequest req) {
        return cart.selectAll(me.memberId(), req.selected());
    }

    public record RemoveRequest(List<String> skuCodes) {
    }

    @PostMapping("/api/cart/remove")
    public CartView remove(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody RemoveRequest req) {
        return cart.remove(me.memberId(), req.skuCodes());
    }

    public record ItemsRequest(List<Item> items) {
    }

    /** 로그인 직후: 브라우저 장바구니 → 회원 장바구니 */
    @PostMapping("/api/cart/merge")
    public MergeResult merge(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody ItemsRequest req) {
        return cart.merge(me.memberId(), req.items());
    }

    /** 비회원: 브라우저에 저장된 목록을 지금 가격·재고로 */
    @PostMapping("/api/cart/preview")
    public CartView preview(@RequestBody ItemsRequest req) {
        return cart.preview(req.items());
    }
}
