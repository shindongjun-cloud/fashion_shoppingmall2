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

    /**
     * 컨트롤러가 @AuthenticationPrincipal로 받는 로그인 회원. 비회원(주문 결제·조회 세션)이면 guest = true이고 memberId에 비회원 고객ID가 들어가요.
     * 주문·결제·클레임 서비스는 "고객ID = 주문의 고객ID"로 자기 주문만 보게 해서, 비회원은 자기 주문 1건만 볼 수 있어요
     */
    public record CustomerPrincipal(long memberId, long sessionId, boolean guest) {
        public CustomerPrincipal(long memberId, long sessionId) {
            this(memberId, sessionId, false);
        }
    }

    /** 비회원 쿠키 → (고객ID, 세션ID). 비회원 주문 쪽(order 패키지)에서 넣어 줘요 */
    public interface GuestCheck {
        java.util.Optional<long[]> check(String token);
    }

    /** 비회원 주문 쿠키 이름 (결제·조회 세션) */
    public static final String GUEST_COOKIE = "shop_guest";

    private final CustomerSessionService sessions;
    private final boolean secureCookie;
    private final GuestCheck guests;

    public CustomerAuthFilter(CustomerSessionService sessions, boolean secureCookie, GuestCheck guests) {
        this.sessions = sessions;
        this.secureCookie = secureCookie;
        this.guests = guests;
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
        String guestToken = null;
        if (request.getCookies() != null) {
            for (Cookie c : request.getCookies()) {
                if (AuthController.COOKIE.equals(c.getName())) token = c.getValue();
                if (GUEST_COOKIE.equals(c.getName())) guestToken = c.getValue();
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
        // 회원 로그인이 없을 때만 비회원 세션을 봐요 (둘 다 있으면 회원이 먼저)
        if (guestToken != null && guests != null && SecurityContextHolder.getContext().getAuthentication() == null) {
            guests.check(guestToken).ifPresent(g -> SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    new CustomerPrincipal(g[0], g[1], true), null, List.of(new SimpleGrantedAuthority("ROLE_GUEST")))));
        }
        chain.doFilter(request, response);
    }
}
