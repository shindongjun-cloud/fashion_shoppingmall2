package com.fashionshop.customer;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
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
    private final boolean showCodeOnScreen;

    public MyAccountController(MyAccountService my, CustomerAccountService accounts, CustomerSessionService sessions, ShopMailer mailer,
                               PhoneVerificationService phones, @Value("${shop.mail.show-code-on-screen:false}") boolean showCodeOnScreen) {
        this.my = my;
        this.accounts = accounts;
        this.sessions = sessions;
        this.mailer = mailer;
        this.phones = phones;
        this.showCodeOnScreen = showCodeOnScreen;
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
        return AuthController.phoneSent(phones.send(f.phone(), "CHANGE_PHONE", me.memberId(), CustomerSessionService.maskIp(http.getRemoteAddr())),
                showCodeOnScreen);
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
        mailer.sendAccountCode(CustomerAccountService.normalizeEmail(f.email()), "이메일 변경", sent.demoCode());
        return codeResponse(sent.verificationId(), sent.demoCode());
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

    /** 맞으면 가린 아이디를 화면에 보여 주고 메일로도 보내요. 안 맞으면 "찾지 못했어요" */
    @PostMapping("/api/auth/find-id")
    public Map<String, Object> findId(@RequestBody FindIdForm f) {
        var id = my.findLoginId(f.name(), f.email());
        id.ifPresent(masked -> mailer.sendLoginId(CustomerAccountService.normalizeEmail(f.email()), masked));
        Map<String, Object> r = new HashMap<>();
        r.put("found", id.isPresent());
        r.put("maskedLoginId", id.orElse(null));
        return r;
    }

    public record ResetForm(String loginId, String email, Long verificationId, String code, String password) {
    }

    /** 코드 요청: 회원이 아니어도 같은 응답 모양이에요(verificationId만 없어요) */
    @PostMapping("/api/auth/password-reset/code")
    public Map<String, Object> resetCode(@RequestBody ResetForm f) {
        var sent = my.requestPasswordReset(f.loginId(), f.email());
        sent.ifPresent(s -> mailer.sendAccountCode(CustomerAccountService.normalizeEmail(f.email()), "비밀번호 재설정", s.demoCode()));
        return sent.map(s -> codeResponse(s.verificationId(), s.demoCode()))
                .orElseGet(() -> { Map<String, Object> r = new HashMap<>(); r.put("verificationId", null); r.put("expiresInSeconds", 600); return r; });
    }

    @PostMapping("/api/auth/password-reset")
    public void reset(@RequestBody ResetForm f) {
        if (f.verificationId() == null) throw new com.fashionshop.common.error.BusinessRuleException("아이디와 이메일을 확인하고 코드를 다시 받아 주세요");
        my.resetPassword(f.verificationId(), f.email(), f.code(), f.password());
    }

    private Map<String, Object> codeResponse(long verificationId, String code) {
        Map<String, Object> r = new HashMap<>();
        r.put("verificationId", verificationId);
        r.put("expiresInSeconds", 600);
        if (showCodeOnScreen) r.put("demoCode", code);   // 개발용: 실제 메일이 없어서 화면에 보여 줘요
        return r;
    }
}
