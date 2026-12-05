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
                                            @Value("${shop.cookie.secure:false}") boolean secureCookie) throws Exception {
        http
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.GET, "/api/common-codes", "/api/common-code-groups",
                        "/api/categories", "/api/products", "/api/products/*",
                        "/api/csrf", "/api/terms/signup").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/auth/signup/code", "/api/auth/signup",
                        "/api/auth/login", "/api/auth/logout").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/me").hasRole("CUSTOMER")
                // 장바구니: 비회원 미리보기만 공개, 나머지는 회원
                .requestMatchers(HttpMethod.POST, "/api/cart/preview").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/cart").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.POST, "/api/cart/items", "/api/cart/items/*", "/api/cart/selection",
                        "/api/cart/remove", "/api/cart/merge").hasRole("CUSTOMER")
                // 주문·결제: 회원만 (비회원 주문은 다음 단계)
                .requestMatchers(HttpMethod.GET, "/api/checkout", "/api/orders", "/api/orders/*", "/api/payments/*/status").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.POST, "/api/me/addresses", "/api/orders", "/api/orders/*/abandon", "/api/orders/*/payment", "/api/orders/*/confirm", "/api/orders/*/not-received",
                        "/api/payments/confirm", "/api/payments/fail").hasRole("CUSTOMER")
                // 관리자: 로그인은 누구나, 첫 설정은 설정 중 세션만, 나머지는 설정을 마친 관리자만
                .requestMatchers(HttpMethod.POST, "/api/admin/login", "/api/admin/logout").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/admin/me").hasAnyRole("ADMIN", "ADMIN_SETUP")
                .requestMatchers("/api/admin/setup").hasRole("ADMIN_SETUP")
                .requestMatchers(HttpMethod.GET, "/api/admin/customers", "/api/admin/privacy-logs").hasRole("ADMIN")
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
                // 결제 전액 취소·결제 확인 (역할은 AdminPaymentCancelService가 다시 확인)
                .requestMatchers(HttpMethod.GET, "/api/admin/payments/issues", "/api/admin/claims").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/admin/orders/*/cancel-payment", "/api/admin/payments/*/recheck",
                        "/api/admin/payment-cancels/*/*/retry").hasRole("ADMIN")
                .requestMatchers("/error").permitAll()   // 404 같은 오류 응답이 403으로 바뀌지 않게
                .anyRequest().denyAll())
            .csrf(c -> c.spa())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .addFilterBefore(new CustomerAuthFilter(sessions, secureCookie), UsernamePasswordAuthenticationFilter.class)
            .addFilterAfter(new AdminAuthFilter(adminSessions), CustomerAuthFilter.class)
            // 로그인이 필요한 주소(/api/me, /api/cart, /api/admin/...)는 401 → 화면이 로그인 페이지로 보내요. 아직 열지 않은 주소는 그대로 403
            .exceptionHandling(e -> e.authenticationEntryPoint((req, res, ex) -> res.sendError(
                    "/api/me".equals(req.getRequestURI()) || req.getRequestURI().startsWith("/api/me/") || req.getRequestURI().startsWith("/api/admin/")
                            || req.getRequestURI().startsWith("/api/cart")
                            || req.getRequestURI().startsWith("/api/checkout") || req.getRequestURI().startsWith("/api/orders")
                            || req.getRequestURI().startsWith("/api/payments")
                            ? HttpStatus.UNAUTHORIZED.value() : HttpStatus.FORBIDDEN.value())))
            .httpBasic(b -> b.disable())
            .formLogin(f -> f.disable());
        return http.build();
    }

    /** 비밀번호 해시 (BCrypt). 관리자·회원 비밀번호에 써요. */
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
