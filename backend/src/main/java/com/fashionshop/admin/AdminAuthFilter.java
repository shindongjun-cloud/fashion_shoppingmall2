package com.fashionshop.admin;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 관리자 쿠키(shop_admin_session)를 보고 "로그인한 관리자"로 표시해요. /api/admin/ 요청에만 봐요.
 * 권한 이름: 첫 설정 전 = ROLE_ADMIN_SETUP, 설정을 마치면 ROLE_ADMIN + ROLE_ADMIN_역할코드(예: ROLE_ADMIN_CS)
 */
public class AdminAuthFilter extends OncePerRequestFilter {

    public static final String COOKIE = "shop_admin_session";

    private final AdminSessionService sessions;

    public AdminAuthFilter(AdminSessionService sessions) {
        this.sessions = sessions;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/admin/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = null;
        if (request.getCookies() != null) {
            for (Cookie c : request.getCookies()) {
                if (COOKIE.equals(c.getName())) token = c.getValue();
            }
        }
        if (token != null) {
            sessions.check(token).ifPresent(a -> {
                List<GrantedAuthority> roles = new ArrayList<>();
                if (a.setup()) {
                    roles.add(new SimpleGrantedAuthority("ROLE_ADMIN_SETUP"));
                } else {
                    roles.add(new SimpleGrantedAuthority("ROLE_ADMIN"));
                    roles.add(new SimpleGrantedAuthority("ROLE_ADMIN_" + a.roleCode()));
                }
                SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(a, null, roles));
            });
        }
        chain.doFilter(request, response);
    }
}
