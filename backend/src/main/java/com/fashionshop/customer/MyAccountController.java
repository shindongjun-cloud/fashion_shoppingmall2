package com.fashionshop.customer;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.customer.CustomerAccountService.AddressForm;
import com.fashionshop.customer.CustomerAuthFilter.CustomerPrincipal;
import com.fashionshop.customer.MyAccountService.Address;

import jakarta.servlet.http.HttpServletRequest;

/** 내 계정 관리 API (회원) + 아이디 찾기·비밀번호 재설정 (로그인 전, 누구나) */
@RestController
public class MyAccountController {

    private final MyAccountService my;
    private final CustomerAccountService accounts;
    private final CustomerSessionService sessions;
    private final ShopMailer mailer;
    private final PhoneVerificationService phones;

    // 인증 코드는 응답에 담지 않고 메일·문자(데모: Mailpit)로만 보내요 (2026-12-24 보안 점검 V1)
    public MyAccountController(MyAccountService my, CustomerAccountService accounts, CustomerSessionService sessions, ShopMailer mailer,
                               PhoneVerificationService phones) {
        this.my = my;
        this.accounts = accounts;
        this.sessions = sessions;
        this.mailer = mailer;
        this.phones = phones;
    }

    public record PasswordForm(String current, String next) {
    }

    @PostMapping("/api/me/password")
    public void changePassword(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody PasswordForm f) {
        my.changePassword(me.memberId(), me.sessionId(), f.current(), f.next());
    }

    public record PhoneForm(String phone, Long verificationId) {
    }

    /** 휴대폰 변경용 인증번호 보내기 (새 번호로, 데모: 가짜 문자) */
    @PostMapping("/api/me/phone/code")
    public java.util.Map<String, Object> phoneCode(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody PhoneForm f,
                                                  jakarta.servlet.http.HttpServletRequest http) {
        return AuthController.phoneSent(phones.send(f.phone(), "CHANGE_PHONE", me.memberId(), CustomerSessionService.maskIp(http.getRemoteAddr())));
    }

    /** 휴대폰 변경: 새 번호로 받은 인증번호를 먼저 확인해야 해요 (/api/auth/phone/verify) */
    @PostMapping("/api/me/phone")
    public CustomerSessionService.Me changePhone(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody PhoneForm f) {
        my.changePhone(me.memberId(), f.phone(), () -> phones.use(f.verificationId(), f.phone(), "CHANGE_PHONE", me.memberId()));
        return sessions.me(me.memberId());
    }

    public record EmailForm(String email, Long verificationId, String code) {
    }

    @PostMapping("/api/me/email/code")
    public Map<String, Object> emailCode(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody EmailForm f) {
        var sent = my.requestEmailChange(me.memberId(), f.email());
        mailer.sendAccountCode(CustomerAccountService.normalizeEmail(f.email()), "이메일 변경", sent.code());
        return codeResponse(sent.verificationId());
    }

    @PostMapping("/api/me/email")
    public CustomerSessionService.Me changeEmail(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody EmailForm f) {
        my.confirmEmailChange(me.memberId(), f.verificationId() == null ? 0 : f.verificationId(), f.email(), f.code());
        return sessions.me(me.memberId());
    }

    public record MarketingForm(boolean agree) {
    }

    @PostMapping("/api/me/marketing")
    public CustomerSessionService.Me marketing(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody MarketingForm f, HttpServletRequest http) {
        accounts.setMarketingConsent(me.memberId(), f.agree(), CustomerSessionService.maskIp(http.getRemoteAddr()));
        return sessions.me(me.memberId());
    }

    // ---------------------------------------------------------------- 배송지

    @GetMapping("/api/me/addresses")
    public List<Address> addresses(@AuthenticationPrincipal CustomerPrincipal me) {
        return my.addresses(me.memberId());
    }

    @PostMapping("/api/me/addresses/{seq}")
    public List<Address> updateAddress(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable int seq, @RequestBody AddressForm f) {
        my.updateAddress(me.memberId(), seq, f);
        return my.addresses(me.memberId());
    }

    @PostMapping("/api/me/addresses/{seq}/delete")
    public List<Address> deleteAddress(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable int seq) {
        my.deleteAddress(me.memberId(), seq);
        return my.addresses(me.memberId());
    }

    @PostMapping("/api/me/addresses/{seq}/default")
    public List<Address> defaultAddress(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable int seq) {
        my.setDefaultAddress(me.memberId(), seq);
        return my.addresses(me.memberId());
    }

    // ---------------------------------------------------------------- 아이디 찾기·비밀번호 재설정

    public record FindIdForm(String name, String email) {
    }

    /**
     * 맞으면 가린 아이디를 가입 이메일로만 보내요. 화면 응답은 맞든 틀리든 똑같아요
     * (2026-12-24 보안 점검 V3: 응답으로 회원인지·아이디 일부를 알려 주면 아이디를 모을 수 있어요)
     */
    @PostMapping("/api/auth/find-id")
    public Map<String, Object> findId(@RequestBody FindIdForm f) {
        my.findLoginId(f.name(), f.email()).ifPresent(masked -> mailer.sendLoginId(CustomerAccountService.normalizeEmail(f.email()), masked));
        return Map.of("sent", true);
    }

    public record ResetForm(String loginId, String email, String code, String password) {
    }

    /**
     * 코드 요청: 회원이든 아니든, 1분 안에 다시 눌렀든 응답이 똑같아요(인증ID도 주지 않아요).
     * 2026-12-24 보안 점검 V1·V3: 응답에 코드나 인증ID가 있으면 회원인지 알 수 있거나 계정을 빼앗을 수 있어요
     */
    @PostMapping("/api/auth/password-reset/code")
    public Map<String, Object> resetCode(@RequestBody ResetForm f) {
        my.requestPasswordReset(f.loginId(), f.email())
                .ifPresent(s -> mailer.sendAccountCode(CustomerAccountService.normalizeEmail(f.email()), "비밀번호 재설정", s.code()));
        return Map.of("expiresInSeconds", 600);
    }

    /** 아이디 + 이메일 + 메일로 받은 코드 + 새 비밀번호. 틀린 곳이 어디든 같은 안내예요 */
    @PostMapping("/api/auth/password-reset")
    public void reset(@RequestBody ResetForm f) {
        my.resetPassword(f.loginId(), f.email(), f.code(), f.password());
    }

    private static Map<String, Object> codeResponse(long verificationId) {
        Map<String, Object> r = new HashMap<>();
        r.put("verificationId", verificationId);
        r.put("expiresInSeconds", 600);
        return r;
    }
}
