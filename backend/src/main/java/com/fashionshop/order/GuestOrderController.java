package com.fashionshop.order;

import java.time.Duration;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.cart.CartService;
import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.customer.CustomerAuthFilter.CustomerPrincipal;
import com.fashionshop.customer.CustomerSessionService;
import com.fashionshop.order.GuestOrderService.GuestCheckout;
import com.fashionshop.order.GuestOrderService.GuestCreateRequest;
import com.fashionshop.payment.PaymentService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** 비회원 주문 API: 주문서 → 주문(결제 세션 쿠키) → 결제는 회원과 같은 API, 주문 조회(조회 세션 쿠키) */
@RestController
public class GuestOrderController {

    private static final Logger log = LoggerFactory.getLogger(GuestOrderController.class);

    private final GuestOrderService guests;
    private final PaymentService payments;
    private final CryptoService crypto;
    private final boolean secureCookie;

    public GuestOrderController(GuestOrderService guests, PaymentService payments, CryptoService crypto,
                                @Value("${shop.cookie.secure:false}") boolean secureCookie) {
        this.guests = guests;
        this.payments = payments;
        this.crypto = crypto;
        this.secureCookie = secureCookie;
    }

    public record CheckoutForm(List<CartService.Item> items, String zipCode) {
    }

    public record GuestCheckoutResponse(GuestCheckout checkout, String tossClientKey, String paymentConfigProblem) {
    }

    @PostMapping("/api/guest/checkout")
    public GuestCheckoutResponse checkout(@RequestBody CheckoutForm form) {
        return new GuestCheckoutResponse(guests.checkout(form.items() == null ? List.of() : form.items(), form.zipCode()),
                payments.clientKey(), payments.configProblem());
    }

    @PostMapping("/api/guest/orders")
    public OrderService.Created create(@RequestBody GuestCreateRequest req, HttpServletRequest http, HttpServletResponse res) {
        String ip = http.getRemoteAddr();
        var r = guests.create(req, CustomerSessionService.maskIp(ip), ip == null ? null : crypto.hash("ip:" + ip));
        setCookie(res, r.token(), GuestOrderService.CHECKOUT_MINUTES);
        return r.order();
    }

    public record LookupForm(String orderNo, String password) {
    }

    public record LookupResult(String orderNo) {
    }

    @PostMapping("/api/guest/lookup")
    public LookupResult lookup(@RequestBody LookupForm form, HttpServletRequest http, HttpServletResponse res) {
        String token = guests.lookup(form.orderNo(), form.password(), CustomerSessionService.maskIp(http.getRemoteAddr()));
        setCookie(res, token, GuestOrderService.LOOKUP_MINUTES);
        return new LookupResult(form.orderNo().strip());
    }

    @PostMapping("/api/guest/logout")
    public void logout(@CookieValue(name = GuestOrderService.COOKIE, required = false) String token, HttpServletResponse res) {
        guests.logout(token);
        setCookie(res, "", 0);
    }

    /** 회원이 비회원 주문을 자기 계정으로 가져오기 (주문번호 + 조회 비밀번호). 돌려준 값 = 주문번호 */
    @PostMapping("/api/me/guest-orders/claim")
    public LookupResult claim(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody LookupForm form) {
        return new LookupResult(guests.claim(me.memberId(), form.orderNo(), form.password()));
    }

    /** 지금 비회원 세션이 보는 주문번호 (화면 새로고침 뒤 다시 찾기) */
    public record GuestMe(String orderNo) {
    }

    @GetMapping("/api/guest/me")
    public GuestMe me(@CookieValue(name = GuestOrderService.COOKIE, required = false) String token, @AuthenticationPrincipal CustomerPrincipal me) {
        return new GuestMe(guests.check(token).map(GuestOrderService.ActiveGuest::orderNo).orElse(null));
    }

    private void setCookie(HttpServletResponse res, String value, int minutes) {
        res.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(GuestOrderService.COOKIE, value).httpOnly(true).secure(secureCookie)
                .sameSite("Lax").path("/").maxAge(Duration.ofMinutes(minutes)).build().toString());
    }

    /** 1시간마다 비회원 개인정보 파기 예정 정하기·파기. 테스트에서는 끄고 purge()를 직접 불러요 */
    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "shop.jobs.enabled", havingValue = "true", matchIfMissing = true)
    static class Schedule {
        private final GuestOrderService guests;

        Schedule(GuestOrderService guests) {
            this.guests = guests;
        }

        @Scheduled(fixedDelay = 3_600_000, initialDelay = 120_000)
        void run() {
            if (com.fashionshop.common.SeedGate.busy()) return;   // 데모 데이터를 만드는 중이면 건너뛰어요
            try {
                int n = guests.purge(OrderJobs.BY);
                if (n > 0) log.info("비회원 개인정보 {}명 파기", n);
            } catch (RuntimeException e) {
                log.error("비회원 개인정보 파기 실패: {}", e.getMessage());
            }
        }
    }
}
