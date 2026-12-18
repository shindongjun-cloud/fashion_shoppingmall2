package com.fashionshop.admin;

import java.time.Duration;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 관리자 로그인 API. 쿠키 shop_admin_session (HttpOnly, SameSite=Strict: 다른 사이트에서 온 요청에는 아예 안 실려요).
 * 브라우저를 닫으면 사라지는 쿠키이고, 서버 쪽 세션도 최대 8시간이에요.
 */
@RestController
public class AdminAuthController {

    private final AdminSessionService sessions;
    private final AdminAccountService accounts;
    private final JdbcClient jdbc;
    private final boolean secureCookie;

    public AdminAuthController(AdminSessionService sessions, AdminAccountService accounts, JdbcClient jdbc,
                               @Value("${shop.cookie.secure:false}") boolean secureCookie) {
        this.sessions = sessions;
        this.accounts = accounts;
        this.jdbc = jdbc;
        this.secureCookie = secureCookie;
    }

    public record LoginRequest(String email, String password, String otp) {
    }

    /** 로그인 화면용: OTP(앱) 또는 CODE(데모 인증번호). CODE면 데모 계정 이메일도 알려 줘요 (비밀번호는 알려 주지 않아요) */
    public record LoginOptions(String mode, String demoEmail) {
    }

    @GetMapping("/api/admin/login-options")
    public LoginOptions loginOptions() {
        boolean code = "CODE".equals(sessions.loginMode());
        return new LoginOptions(sessions.loginMode(), code ? "admin1@example.com" : null);
    }

    public record CodeRequest(String email, String password) {
    }

    /** 데모 로그인 1단계: 아이디·비밀번호 확인 → 인증번호 */
    @PostMapping("/api/admin/login/code")
    public AdminSessionService.CodeIssued loginCode(@RequestBody CodeRequest req) {
        return sessions.requestLoginCode(req.email(), req.password());
    }

    /** 데모: 개인정보 보기 전 재인증 번호 */
    @PostMapping("/api/admin/reverify/code")
    public AdminSessionService.CodeIssued reverifyCode(@AuthenticationPrincipal ActiveAdmin admin) {
        return sessions.requestReverifyCode(admin);
    }

    /** @return stage: DONE(바로 사용) 또는 SETUP(첫 설정 화면으로) */
    @PostMapping("/api/admin/login")
    public ResponseEntity<Map<String, String>> login(@RequestBody LoginRequest req, HttpServletRequest http) {
        var r = sessions.login(req.email(), req.password(), req.otp(), http.getRemoteAddr(), device(http.getHeader("User-Agent")));
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie(r.token(), null).toString())
                .body(Map.of("stage", r.stage().name()));
    }

    @PostMapping("/api/admin/logout")
    public ResponseEntity<Void> logout(@CookieValue(name = AdminAuthFilter.COOKIE, required = false) String token) {
        sessions.logout(token);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", 0L).toString()).build();
    }

    /** 로그인한 관리자 (첫 설정 중이어도 돼요). 아니면 401 */
    @GetMapping("/api/admin/me")
    public AdminSessionService.Me me(@AuthenticationPrincipal ActiveAdmin admin) {
        return sessions.me(admin);
    }

    public record SetupInfo(String email, String otpSecret, String otpauthUri, String pledgeTitle, String pledgeContent) {
    }

    /** 첫 설정 화면: OTP 앱에 넣을 비밀값과 보안 서약문 */
    @GetMapping("/api/admin/setup")
    public SetupInfo setupInfo(@AuthenticationPrincipal ActiveAdmin admin) {
        String secret = accounts.pendingOtpSecret(admin.adminId());
        String email = jdbc.sql("SELECT login_email FROM admin WHERE admin_id = ?").param(admin.adminId()).query(String.class).single();
        var pledge = jdbc.sql("""
                SELECT terms_title, terms_content FROM terms
                 WHERE terms_type = 'TERMS_TYPE.ADMIN_PLEDGE' AND status = 'TERMS_STATUS.FINAL' AND start_at <= NOW(3)
                 ORDER BY start_at DESC LIMIT 1""").query().singleRow();
        return new SetupInfo(email, secret, Totp.otpauthUri("SLOW ARCHIVE 관리자", email, secret),
                (String) pledge.get("terms_title"), (String) pledge.get("terms_content"));
    }

    public record SetupRequest(String newPassword, String otp, boolean agreePledge) {
    }

    @PostMapping("/api/admin/setup")
    public ResponseEntity<Void> completeSetup(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody SetupRequest req) {
        accounts.completeFirstLogin(admin.adminId(), admin.sessionId(), req.newPassword(), req.otp(), req.agreePledge());
        return ResponseEntity.noContent().build();
    }

    private ResponseCookie cookie(String value, Long maxAgeSeconds) {
        var b = ResponseCookie.from(AdminAuthFilter.COOKIE, value).httpOnly(true).secure(secureCookie).sameSite("Strict").path("/");
        if (maxAgeSeconds != null) b.maxAge(Duration.ofSeconds(maxAgeSeconds));
        return b.build();
    }

    /** "Chrome / Windows" 정도만 (전체 User-Agent는 길고 쓸모가 적어요) */
    static String device(String ua) {
        if (ua == null) return null;
        String browser = ua.contains("Edg/") ? "Edge" : ua.contains("Chrome/") ? "Chrome" : ua.contains("Firefox/") ? "Firefox"
                : ua.contains("Safari/") ? "Safari" : "기타";
        String os = ua.contains("Windows") ? "Windows" : ua.contains("Android") ? "Android" : ua.contains("iPhone") || ua.contains("iPad") ? "iOS"
                : ua.contains("Mac OS") ? "macOS" : ua.contains("Linux") ? "Linux" : "기타";
        return browser + " / " + os;
    }
}
