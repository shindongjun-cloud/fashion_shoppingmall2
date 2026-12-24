package com.fashionshop.common.security;

/**
 * 안전장치 (2026-12-24 보안 점검 3차 9번 권고): https 주소로 서비스하는데 로그인 쿠키에 Secure가 꺼져 있으면 켜지지 않아요.
 * Secure가 없으면 누군가 http:// 주소로 한 번만 유도해도 로그인 쿠키가 암호 없이 오갈 수 있어요.
 * 내 PC(데모)는 http라서 꺼 두고, 배포할 때 SHOP_COOKIE_SECURE=true를 넣어요.
 * (XSRF-TOKEN 쿠키는 Spring이 요청이 https일 때 자동으로 Secure를 붙여요. 프록시 뒤면 X-Forwarded-Proto를 믿는 설정이 있어야 해요)
 */
public final class CookieSecureGuard {

    private CookieSecureGuard() {
    }

    public static void check(boolean secureCookie, String publicBaseUrl) {
        String site = publicBaseUrl == null ? "" : publicBaseUrl.strip().toLowerCase();
        if (!secureCookie && site.startsWith("https://")) {
            throw new IllegalStateException("https 주소(" + publicBaseUrl + ")로 서비스하는데 로그인 쿠키의 Secure가 꺼져 있어요. "
                    + "SHOP_COOKIE_SECURE=true(shop.cookie.secure)를 넣어 주세요");
        }
    }
}
