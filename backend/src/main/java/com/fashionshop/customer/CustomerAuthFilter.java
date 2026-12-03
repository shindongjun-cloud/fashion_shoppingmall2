package com.fashionshop.customer;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 요청마다 쿠키(shop_session)를 보고 "로그인한 회원"인지 표시해요.
 * 스프링 빈으로 만들지 않고 SecurityConfig에서 직접 만들어 보안 필터 줄에만 넣어요 (두 번 실행되지 않게).
 */
public class CustomerAuthFilter extends OncePerRequestFilter {

    /** 컨트롤러가 @AuthenticationPrincipal로 받는 로그인 회원 */
    public record CustomerPrincipal(long memberId, long sessionId) {
    }

    private final CustomerSessionService sessions;
    private final boolean secureCookie;

    public CustomerAuthFilter(CustomerSessionService sessions, boolean secureCookie) {
        this.sessions = sessions;
        this.secureCookie = secureCookie;
    }

    /** 관리자 주소에서는 회원 쿠키를 보지 않아요 (관리자 필터만) */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/api/admin/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = null;
        if (request.getCookies() != null) {
            for (Cookie c : request.getCookies()) {
                if (AuthController.COOKIE.equals(c.getName())) token = c.getValue();
            }
        }
        if (token != null) {
            final String t = token;
            sessions.check(t).ifPresent(s -> {
                var auth = new UsernamePasswordAuthenticationToken(new CustomerPrincipal(s.memberId(), s.sessionId()), null,
                        List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
                SecurityContextHolder.getContext().setAuthentication(auth);
                if (s.extendedMaxAgeSeconds() != null) {   // 로그인 상태 유지: 쿠키도 30일 다시 채워요
                    response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(AuthController.COOKIE, t).httpOnly(true)
                            .secure(secureCookie).sameSite("Lax").path("/").maxAge(Duration.ofSeconds(s.extendedMaxAgeSeconds())).build().toString());
                }
            });
        }
        chain.doFilter(request, response);
    }
}
