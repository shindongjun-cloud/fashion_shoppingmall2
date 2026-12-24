package com.fashionshop.common.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import com.fashionshop.admin.AdminAuthFilter;
import com.fashionshop.admin.AdminSessionService;
import com.fashionshop.customer.CustomerAuthFilter;
import com.fashionshop.customer.CustomerSessionService;
import com.fashionshop.order.GuestOrderService;

/**
 * 보안 설정
 * - 공개: 상품·카테고리·공통 코드 조회, 회원가입·로그인 API
 * - 회원 로그인 필요: /api/me (로그인 쿠키 shop_session → CustomerAuthFilter)
 * - 관리자: /api/admin/... (관리자 쿠키 shop_admin_session → AdminAuthFilter)
 * - 나머지는 모두 막아요
 * - CSRF: 화면(SPA)용 기본 설정. 쓰기 요청은 XSRF-TOKEN 쿠키 값을 X-XSRF-TOKEN 헤더로 보내야 해요.
 *   (다른 사이트가 몰래 우리 사이트로 로그인한 사용자 이름으로 요청을 보내는 것을 막아요)
 * - 스프링 세션(JSESSIONID)은 쓰지 않아요. 로그인 상태는 세션 테이블이 기억해요.
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, CustomerSessionService sessions, AdminSessionService adminSessions,
                                            GuestOrderService guestOrders,
                                            @Value("${shop.cookie.secure:false}") boolean secureCookie,
                                            @Value("${shop.seo.public-base-url:}") String publicBaseUrl) throws Exception {
        CookieSecureGuard.check(secureCookie, publicBaseUrl);
        http
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.GET, "/api/common-codes", "/api/common-code-groups",
                        "/api/categories", "/api/products", "/api/products/*",
                        "/api/csrf", "/api/terms/signup", "/api/shop-info", "/api/terms/view/*").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/auth/signup/code", "/api/auth/signup", "/api/auth/phone/code", "/api/auth/phone/verify",
                        "/api/auth/login", "/api/auth/logout", "/api/auth/find-id", "/api/auth/password-reset/code", "/api/auth/password-reset").permitAll()
                // 내 계정 관리: 비밀번호·휴대폰·이메일·마케팅 동의·배송지
                .requestMatchers(HttpMethod.GET, "/api/me/addresses").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.POST, "/api/me/password", "/api/me/phone", "/api/me/phone/code", "/api/me/email/code", "/api/me/email", "/api/me/marketing",
                        "/api/me/addresses/*", "/api/me/addresses/*/delete", "/api/me/addresses/*/default").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.GET, "/api/me").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.GET, "/api/me/withdrawal").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.POST, "/api/me/withdrawal", "/api/me/withdrawal/cancel").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.GET, "/api/me/refund-accounts").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.POST, "/api/me/refund-accounts/*").hasRole("CUSTOMER")
                // 장바구니: 비회원 미리보기만 공개, 나머지는 회원
                .requestMatchers(HttpMethod.POST, "/api/cart/preview").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/cart").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.POST, "/api/cart/items", "/api/cart/items/*", "/api/cart/selection",
                        "/api/cart/remove", "/api/cart/merge").hasRole("CUSTOMER")
                // 비회원 주문: 주문서·주문·조회 로그인은 누구나, 지금 비회원 세션 확인은 비회원만
                .requestMatchers(HttpMethod.POST, "/api/guest/checkout", "/api/guest/orders", "/api/guest/lookup", "/api/guest/logout").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/guest/me").hasRole("GUEST")
                // 주문서·주문 만들기·주문 목록·배송지: 회원만
                .requestMatchers(HttpMethod.GET, "/api/checkout", "/api/orders", "/api/me/order-summary").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.POST, "/api/me/addresses", "/api/orders", "/api/me/guest-orders/claim").hasRole("CUSTOMER")
                // 주문 1건·결제·확정·못 받았어요: 회원 + 비회원(자기 주문 1건, 서비스가 고객ID로 확인)
                .requestMatchers(HttpMethod.GET, "/api/orders/*", "/api/payments/*/status").hasAnyRole("CUSTOMER", "GUEST")
                .requestMatchers(HttpMethod.POST, "/api/orders/*/abandon", "/api/orders/*/payment", "/api/orders/*/confirm", "/api/orders/*/not-received",
                        "/api/payments/confirm", "/api/payments/fail").hasAnyRole("CUSTOMER", "GUEST")
                // 관리자: 로그인은 누구나, 첫 설정은 설정 중 세션만, 나머지는 설정을 마친 관리자만
                .requestMatchers(HttpMethod.POST, "/api/admin/login", "/api/admin/logout", "/api/admin/login/code").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/admin/login-options").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/admin/me").hasAnyRole("ADMIN", "ADMIN_SETUP")
                .requestMatchers("/api/admin/setup").hasRole("ADMIN_SETUP")
                .requestMatchers(HttpMethod.POST, "/api/admin/reverify/code").hasRole("ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/admin/customers", "/api/admin/privacy-logs").hasRole("ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/admin/staff").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/staff/*/unlock", "/api/admin/staff/*/reissue").hasRole("ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/admin/roles").hasRole("ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/admin/payments/reconcile").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/payments/reconcile/run").hasRole("ADMIN")
                .requestMatchers("/api/admin/master/**").hasRole("ADMIN")   // 기준 정보 (서비스에서 최고 관리자만)
                .requestMatchers(HttpMethod.GET, "/api/admin/refund-transfers").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/refund-transfers/*/approve", "/api/admin/refund-transfers/*/execute",
                        "/api/admin/refund-transfers/*/convert").hasRole("ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/admin/additional-refunds", "/api/admin/sold-out-cancel", "/api/admin/unrequested-returns").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/additional-refunds", "/api/admin/additional-refunds/*/approve", "/api/admin/additional-refunds/*/reject",
                        "/api/admin/sold-out-cancel", "/api/admin/unrequested-returns", "/api/admin/unrequested-returns/*/link").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/payments/toss/webhook").permitAll()   // 토스 서버가 불러요. 내용은 믿지 않고 토스에 다시 물어 반영
                .requestMatchers(HttpMethod.POST, "/api/admin/roles/*/permissions/*", "/api/admin/roles/*/status").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/customers/*/privacy").hasRole("ADMIN")
                // 관리자 주문 관리: 역할(보기·출고)은 AdminOrderService가 다시 확인해요
                .requestMatchers(HttpMethod.GET, "/api/admin/orders/dashboard", "/api/admin/orders/prepare", "/api/admin/orders/waiting").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/orders/instruct", "/api/admin/orders/hold", "/api/admin/orders/release",
                        "/api/admin/shipments/cancel").hasRole("ADMIN")
                // 배송중 처리: 피킹·포장·송장·집하·배송 완료 (역할은 AdminShippingService가 다시 확인)
                .requestMatchers(HttpMethod.GET, "/api/admin/orders/shipping", "/api/admin/shipments/*", "/api/admin/shipments/*/photo").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/shipments/*/scan", "/api/admin/shipments/*/manual-pick",
                        "/api/admin/shipments/*/pack", "/api/admin/shipments/*/repack", "/api/admin/shipments/*/tracking",
                        "/api/admin/shipments/pick-up", "/api/admin/deliveries/deliver", "/api/admin/deliveries/*/not-received/resolve").hasRole("ADMIN")
                // 배송 사고: 분실·재발송·분실 환불·반송 (역할은 DeliveryAccidentService가 다시 확인)
                .requestMatchers(HttpMethod.GET, "/api/admin/deliveries/*/accident").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/deliveries/*/lost", "/api/admin/deliveries/*/resend", "/api/admin/deliveries/*/lost-refund",
                        "/api/admin/deliveries/*/bounce").hasRole("ADMIN")
                // 결제 전액 취소·결제 확인 (역할은 AdminPaymentCancelService가 다시 확인)
                .requestMatchers(HttpMethod.GET, "/api/admin/payments/issues", "/api/admin/claims").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/orders/*/cancel-payment", "/api/admin/payments/*/recheck",
                        "/api/admin/payment-cancels/*/*/retry").hasRole("ADMIN")
                // 클레임: 고객 취소·교환·반품 / 관리자 반품·교환 관리
                .requestMatchers(HttpMethod.GET, "/api/orders/*/claim-form", "/api/orders/*/claims").hasAnyRole("CUSTOMER", "GUEST")
                .requestMatchers(HttpMethod.POST, "/api/orders/*/claims/quote", "/api/orders/*/claims", "/api/orders/*/cancel", "/api/orders/*/cancel/quote",
                        "/api/claims/*/withdraw").hasAnyRole("CUSTOMER", "GUEST")
                .requestMatchers(HttpMethod.GET, "/api/admin/returns", "/api/admin/returns/counts", "/api/admin/returns/*",
                        "/api/admin/returns/*/attachments/*").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/returns/*/pickup", "/api/admin/returns/*/pickup-failed", "/api/admin/returns/*/picked-up",
                        "/api/admin/returns/*/arrive", "/api/admin/returns/*/items/*/inspect", "/api/admin/returns/*/items/*/judge",
                        "/api/admin/returns/*/process", "/api/admin/returns/*/send-back", "/api/admin/returns/*/withdraw").hasRole("ADMIN")
                // 전체 주문 조회
                .requestMatchers(HttpMethod.GET, "/api/admin/orders/all", "/api/admin/orders/detail/*").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/orders/detail/*/memos", "/api/admin/orders/detail/*/memos/*/done").hasRole("ADMIN")
                // 상품 관리
                .requestMatchers(HttpMethod.GET, "/api/admin/products", "/api/admin/products/masters", "/api/admin/products/*").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/products", "/api/admin/products/*", "/api/admin/products/*/colors",
                        "/api/admin/products/*/colors/*/status", "/api/admin/products/*/skus/*/status", "/api/admin/products/*/media",
                        "/api/admin/products/*/media/*/delete", "/api/admin/products/*/measurements", "/api/admin/products/*/notices",
                        "/api/admin/products/*/prices", "/api/admin/products/*/prices/confirm", "/api/admin/products/*/prices/cancel",
                        "/api/admin/products/*/sale", "/api/admin/categories", "/api/admin/categories/*", "/api/admin/colors",
                        "/api/admin/size-groups").hasRole("ADMIN")
                // 재고 관리
                .requestMatchers(HttpMethod.GET, "/api/admin/inventory", "/api/admin/inventory/skus/*", "/api/admin/inventory/locations",
                        "/api/admin/inventory/adjustments").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/inventory/safety-stock", "/api/admin/inventory/receipts", "/api/admin/inventory/adjustments",
                        "/api/admin/inventory/adjustments/*/approve", "/api/admin/inventory/adjustments/*/cancel").hasRole("ADMIN")
                // 거래처·발주·발주 입고 (역할은 PartnerService·PurchaseOrderService가 다시 확인)
                .requestMatchers(HttpMethod.GET, "/api/admin/partners", "/api/admin/purchase-orders", "/api/admin/purchase-orders/suggest",
                        "/api/admin/purchase-orders/*").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/partners", "/api/admin/partners/*", "/api/admin/partners/*/active",
                        "/api/admin/purchase-orders", "/api/admin/purchase-orders/*",
                        "/api/admin/purchase-orders/*/confirm", "/api/admin/purchase-orders/*/expected-date", "/api/admin/purchase-orders/*/close",
                        "/api/admin/purchase-orders/*/cancel", "/api/admin/purchase-orders/*/receipts").hasRole("ADMIN")
                // 통계·탈퇴 회원
                .requestMatchers(HttpMethod.GET, "/api/admin/stats/*", "/api/admin/withdrawals").hasRole("ADMIN")
                // 리뷰
                .requestMatchers(HttpMethod.GET, "/api/products/*/reviews", "/api/reviews/images/*").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/me/reviews", "/api/me/reviews/writable").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.POST, "/api/me/reviews", "/api/me/reviews/*", "/api/me/reviews/*/delete").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.GET, "/api/admin/reviews").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/reviews/*/hide", "/api/admin/reviews/*/unhide", "/api/admin/reviews/*/reply").hasRole("ADMIN")
                // 혜택
                .requestMatchers(HttpMethod.GET, "/api/me/benefits").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.GET, "/api/admin/coupons", "/api/admin/coupons/*/issues", "/api/admin/points", "/api/admin/points/members/*",
                        "/api/admin/points/search").hasRole("ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/admin/members/overview", "/api/admin/members/order-members", "/api/admin/members/logins",
                        "/api/admin/refunds", "/api/admin/payment-cancels").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/coupons", "/api/admin/coupons/*/status", "/api/admin/coupons/*/issue", "/api/admin/coupon-issues/*/revoke",
                        "/api/admin/points/members/*/grant", "/api/admin/points/members/*/deduct").hasRole("ADMIN")
                // 할인 행사 (2026-12-17)
                .requestMatchers(HttpMethod.GET, "/api/admin/promotions", "/api/admin/promotions/*").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/promotions", "/api/admin/promotions/*/products", "/api/admin/promotions/*/products/*/remove",
                        "/api/admin/promotions/*/status", "/api/admin/promotions/*/edit").hasRole("ADMIN")
                // AI 에이전트: 에이전트 API는 키·토큰을 AgentService가 직접 확인해요 / 회원 연결 / 관리자(최고 관리자는 AgentService가 확인)
                .requestMatchers(HttpMethod.GET, "/api/agent/products", "/api/agent/products/*", "/api/agent/cart").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/agent/token", "/api/agent/cart/items", "/api/agent/cart/remove").permitAll()
                // 연결 화면도 로그인한 회원만: 동의 표(consentTicket)를 그 회원에게 묶어요 (2026-12-24 보안 점검 2차 A2)
                .requestMatchers(HttpMethod.GET, "/api/agent-connect/*").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.POST, "/api/agent-connect/*").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.GET, "/api/me/agents").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.POST, "/api/me/agents/*/revoke").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.GET, "/api/admin/agents", "/api/admin/agents/cart-stats", "/api/admin/agents/activity").hasRole("ADMIN")
                // 데이터 점검 카드 (최고 관리자인지는 서비스가 확인)
                .requestMatchers(HttpMethod.GET, "/api/admin/integrity").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/integrity/run").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/agents", "/api/admin/agents/*/approve", "/api/admin/agents/*/keys", "/api/admin/agents/*/keys/revoke",
                        "/api/admin/agents/*/level", "/api/admin/agents/*/status").hasRole("ADMIN")
                // AI 에이전트 체험 (데모 전용, 꺼져 있으면 DemoAgentPlayground가 404)
                .requestMatchers(HttpMethod.GET, "/api/demo/agent/status", "/api/demo/agent/products", "/api/demo/agent/products/*",
                        "/api/demo/agent/cart").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.POST, "/api/demo/agent/receive", "/api/demo/agent/token", "/api/demo/agent/cart/add",
                        "/api/demo/agent/cart/remove", "/api/demo/agent/reset").hasRole("CUSTOMER")
                // 검색엔진·AI 수집기 안내 (SeoController)
                .requestMatchers(HttpMethod.GET, "/robots.txt", "/sitemap.xml").permitAll()
                .requestMatchers("/error").permitAll()   // 404 같은 오류 응답이 403으로 바뀌지 않게
                .anyRequest().denyAll())
            .csrf(c -> c.spa().ignoringRequestMatchers("/api/agent/**", "/api/payments/toss/webhook"))   // 에이전트 API·토스 웹훅은 브라우저가 아니라 서버가 불러요
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .addFilterBefore(new CustomerAuthFilter(sessions, secureCookie,
                    t -> guestOrders.check(t).map(g -> new long[] { g.guestId(), g.sessionId() })), UsernamePasswordAuthenticationFilter.class)
            .addFilterAfter(new AdminAuthFilter(adminSessions), CustomerAuthFilter.class)
            .exceptionHandling(e -> e
                .authenticationEntryPoint((req, res, ex) -> res.sendError(
                        loginArea(req.getRequestURI()) ? HttpStatus.UNAUTHORIZED.value() : HttpStatus.FORBIDDEN.value()))
                // 비회원 세션으로 회원 화면(/api/me, 장바구니, 주문 목록…)에 오면 "로그인 안 함"과 같게 401 → 화면이 로그인으로 보내요
                .accessDeniedHandler((req, res, ex) -> {
                    var a = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
                    boolean guest = a != null && a.getAuthorities().stream().anyMatch(g -> "ROLE_GUEST".equals(g.getAuthority()));
                    res.sendError(guest && loginArea(req.getRequestURI()) ? HttpStatus.UNAUTHORIZED.value() : HttpStatus.FORBIDDEN.value());
                }))
            .httpBasic(b -> b.disable())
            .formLogin(f -> f.disable());
        return http.build();
    }

    /** 로그인이 필요한 주소(/api/me, /api/cart, /api/admin/...): 401 → 화면이 로그인 페이지로 보내요. 아직 열지 않은 주소는 그대로 403 */
    private static boolean loginArea(String uri) {
        return "/api/me".equals(uri) || uri.startsWith("/api/me/") || uri.startsWith("/api/admin/") || uri.startsWith("/api/cart")
                || uri.startsWith("/api/checkout") || uri.startsWith("/api/orders") || uri.startsWith("/api/payments")
                || uri.startsWith("/api/agent-connect/")
                || uri.startsWith("/api/claims") || uri.startsWith("/api/guest");
    }

    /** 비밀번호 해시 (BCrypt). 관리자·회원 비밀번호에 써요. */
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
