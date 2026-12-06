package com.fashionshop.customer;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.customer.CustomerAccountService.LoginType;
import com.fashionshop.customer.CustomerAccountService.SignupForm;
import com.fashionshop.customer.CustomerSessionService.LoginResult;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 회원가입·로그인 API. 로그인 쿠키 이름은 shop_session (HttpOnly: 화면 스크립트가 읽을 수 없어요).
 * 쓰기 요청(POST)은 CSRF 토큰 헤더가 있어야 해요 (SecurityConfig).
 */
@RestController
public class AuthController {

    public static final String COOKIE = "shop_session";

    private final CustomerAccountService accounts;
    private final CustomerSessionService sessions;
    private final ShopMailer mailer;
    private final PhoneVerificationService phones;
    private final boolean secureCookie;
    /** 데모에서만 true: 인증 코드를 응답에도 담아 화면에 보여 줘요 (application-demo.yml) */
    private final boolean showCodeOnScreen;

    public AuthController(CustomerAccountService accounts, CustomerSessionService sessions, ShopMailer mailer, PhoneVerificationService phones,
                          @Value("${shop.cookie.secure:false}") boolean secureCookie,
                          @Value("${shop.mail.show-code-on-screen:false}") boolean showCodeOnScreen) {
        this.accounts = accounts;
        this.sessions = sessions;
        this.mailer = mailer;
        this.phones = phones;
        this.secureCookie = secureCookie;
        this.showCodeOnScreen = showCodeOnScreen;
    }

    /** 화면이 처음 쓰기 요청을 하기 전에 불러서 CSRF 쿠키(XSRF-TOKEN)를 받아요 */
    @GetMapping("/api/csrf")
    public Map<String, String> csrf(CsrfToken token) {
        return Map.of("headerName", token.getHeaderName());
    }

    @GetMapping("/api/terms/signup")
    public List<CustomerAccountService.TermsView> signupTerms() {
        return accounts.signupTerms();
    }

    public record CodeRequest(String email) {
    }

    /** 인증 코드 보내기. 응답에는 인증ID만 (코드는 메일로만) */
    @PostMapping("/api/auth/signup/code")
    public Map<String, Object> sendCode(@RequestBody CodeRequest req) {
        String email = CustomerAccountService.normalizeEmail(req.email());
        if (accounts.signupCodeSentRecently(email)) {
            throw new BusinessRuleException("인증 코드는 1분에 한 번만 받을 수 있어요. 잠시 뒤에 다시 눌러 주세요");
        }
        var code = accounts.requestSignupCode(email);
        mailer.sendSignupCode(email, code.code());
        if (showCodeOnScreen) {
            return Map.of("verificationId", code.verificationId(), "expiresInSeconds", 600, "demoCode", code.code());
        }
        return Map.of("verificationId", code.verificationId(), "expiresInSeconds", 600);
    }

    public record SignupRequest(long verificationId, String code, String email, String name, LocalDate birthDate, String phone,
                                String loginId, String password, boolean agreeService, boolean agreePrivacy,
                                boolean agreePurchase, boolean agreeMarketing, Long phoneVerificationId) {
    }

    public record PhoneCodeRequest(String phone) {
    }

    /** 가입용 휴대폰 인증번호 보내기 (데모: 가짜 문자). 응답에는 인증ID만, 데모는 번호도 */
    @PostMapping("/api/auth/phone/code")
    public Map<String, Object> sendPhoneCode(@RequestBody PhoneCodeRequest req, HttpServletRequest http) {
        var sent = phones.send(req.phone(), "SIGNUP", null, CustomerSessionService.maskIp(http.getRemoteAddr()));
        return phoneSent(sent, showCodeOnScreen);
    }

    static Map<String, Object> phoneSent(PhoneVerificationService.Sent sent, boolean showCode) {
        return showCode
                ? Map.of("verificationId", sent.verificationId(), "expiresInSeconds", PhoneVerificationService.CODE_MINUTES * 60, "demoCode", sent.code())
                : Map.of("verificationId", sent.verificationId(), "expiresInSeconds", PhoneVerificationService.CODE_MINUTES * 60);
    }

    public record PhoneVerifyRequest(long verificationId, String phone, String code) {
    }

    /** 휴대폰 인증번호 확인 (가입·변경 공통). 맞으면 30분 안에 가입·변경에 써요 */
    @PostMapping("/api/auth/phone/verify")
    public Map<String, Object> verifyPhone(@RequestBody PhoneVerifyRequest req) {
        phones.verify(req.verificationId(), req.phone(), req.code());
        return Map.of("verified", true);
    }

    /** 가입 + 바로 로그인 */
    @PostMapping("/api/auth/signup")
    public ResponseEntity<CustomerSessionService.Me> signup(@RequestBody SignupRequest req, HttpServletRequest http) {
        List<String> problems = new ArrayList<>();
        if (!req.agreeService() || !req.agreePrivacy() || !req.agreePurchase()) {
            problems.add("[C-64] 필수 약관(이용약관, 개인정보 수집·이용, 구매 조건)에 모두 동의해 주세요");
        }
        if (req.birthDate() == null) problems.add("생년월일을 적어 주세요");
        if (!problems.isEmpty()) throw new BusinessRuleException(problems);
        phones.requireVerified(req.phoneVerificationId(), req.phone(), "SIGNUP");   // 휴대폰 인증 (데모: 가짜 문자)
        String ip = CustomerSessionService.maskIp(http.getRemoteAddr());
        long memberId = accounts.completeSignup(req.verificationId(), req.code(), new SignupForm(
                req.email(), req.name(), req.birthDate(), req.phone(), LoginType.OWN, req.loginId(), req.password(), null,
                req.agreeMarketing(), ip)).memberId();
        phones.use(req.phoneVerificationId(), req.phone(), "SIGNUP", memberId);
        return withSession(sessions.loginAfterSignup(memberId, ip));
    }

    public record LoginRequest(String loginId, String password, boolean remember) {
    }

    @PostMapping("/api/auth/login")
    public ResponseEntity<CustomerSessionService.Me> login(@RequestBody LoginRequest req, HttpServletRequest http) {
        return withSession(sessions.login(req.loginId(), req.password(), req.remember(), CustomerSessionService.maskIp(http.getRemoteAddr())));
    }

    @PostMapping("/api/auth/logout")
    public ResponseEntity<Void> logout(@CookieValue(name = COOKIE, required = false) String token) {
        sessions.logout(token);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", 0L).toString()).build();
    }

    /** 내 정보 (로그인 필요). 로그인하지 않았으면 401 */
    @GetMapping("/api/me")
    public CustomerSessionService.Me me(@AuthenticationPrincipal CustomerAuthFilter.CustomerPrincipal principal) {
        return sessions.me(principal.memberId());
    }

    // ---------------------------------------------------------------- 탈퇴 (신청·철회·내 상태)

    public record WithdrawRequest(String reasonType, String reason) {
    }

    /** 진행 중인 내 탈퇴 (없으면 빈 응답) */
    @GetMapping("/api/me/withdrawal")
    public ResponseEntity<CustomerAccountService.MyWithdrawal> myWithdrawal(@AuthenticationPrincipal CustomerAuthFilter.CustomerPrincipal principal) {
        var w = accounts.myWithdrawal(principal.memberId());
        return w == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(w);
    }

    /** 탈퇴 신청: 진행 중인 주문·환불이 있으면 보류, 없으면 유예 7일 (C-51) */
    @PostMapping("/api/me/withdrawal")
    public CustomerAccountService.MyWithdrawal requestWithdrawal(@AuthenticationPrincipal CustomerAuthFilter.CustomerPrincipal principal,
                                                                 @RequestBody WithdrawRequest req) {
        if (req == null || req.reasonType() == null || !java.util.Set.of("PRODUCT", "DELIVERY", "LOW_USE", "PRIVACY", "ETC").contains(req.reasonType())) {
            throw new com.fashionshop.common.error.BusinessRuleException("탈퇴 사유를 골라 주세요");
        }
        String reason = req.reason() == null || req.reason().isBlank() ? null : req.reason().strip();
        if (reason != null && reason.length() > 500) reason = reason.substring(0, 500);
        accounts.requestWithdrawal(principal.memberId(), req.reasonType(), reason);
        return accounts.myWithdrawal(principal.memberId());
    }

    /** 탈퇴 철회 (보류·유예 중에만) */
    @PostMapping("/api/me/withdrawal/cancel")
    public ResponseEntity<Void> cancelWithdrawal(@AuthenticationPrincipal CustomerAuthFilter.CustomerPrincipal principal) {
        accounts.cancelWithdrawal(principal.memberId());
        return ResponseEntity.noContent().build();
    }

    private ResponseEntity<CustomerSessionService.Me> withSession(LoginResult r) {
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie(r.token(), r.cookieMaxAgeSeconds()).toString())
                .body(sessions.me(r.memberId()));
    }

    /** maxAgeSeconds가 null이면 브라우저를 닫을 때 사라지는 쿠키, 0이면 지우기 */
    ResponseCookie cookie(String value, Long maxAgeSeconds) {
        var b = ResponseCookie.from(COOKIE, value).httpOnly(true).secure(secureCookie).sameSite("Lax").path("/");
        if (maxAgeSeconds != null) b.maxAge(Duration.ofSeconds(maxAgeSeconds));
        return b.build();
    }
}
