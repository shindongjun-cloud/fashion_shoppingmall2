package com.fashionshop;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import com.fashionshop.customer.LogMailer;

/**
 * 테스트용 메일함: 보낸 인증 코드를 받는 주소별로 기억해요.
 * 2026-12-24 보안 점검 뒤 인증 코드가 응답에 없어서, 테스트도 진짜 사용자처럼 "메일함"에서 코드를 꺼내 써요.
 * 개발용 메일(LogMailer)을 이어받아 로그도 그대로 찍어요(로그를 읽는 테스트가 있어요).
 * (테스트 폴더에만 있어서 실제 서버에는 들어가지 않아요)
 */
@Component
@Primary
public class CapturingMailer extends LogMailer {

    private final Map<String, String> last = new ConcurrentHashMap<>();
    private final Map<String, String> notices = new ConcurrentHashMap<>();

    /** 테스트는 로그에서 코드를 읽는 것도 있어서 코드를 로그에 찍어요 (실제 서버 기본값은 숨김) */
    public CapturingMailer() {
        super(true);
    }

    /** 이 주소(이메일, 또는 휴대폰 숫자)로 마지막에 보낸 코드·내용. 없으면 null */
    public String last(String to) {
        return last.get(to.toLowerCase());
    }

    /** 이 관리자 이메일로 마지막에 보낸 관리자 알림 (제목 + 줄바꿈 + 본문). 없으면 null */
    public String lastNotice(String to) {
        return notices.get(to.toLowerCase());
    }

    public void clear(String to) {
        last.remove(to.toLowerCase());
    }

    private void put(String to, String value) {
        last.put(to.toLowerCase(), value);
    }

    @Override
    public void sendSignupCode(String email, String code) {
        super.sendSignupCode(email, code);
        put(email, code);
    }

    @Override
    public void sendAccountCode(String email, String purpose, String code) {
        super.sendAccountCode(email, purpose, code);
        put(email, code);
    }

    @Override
    public void sendLoginId(String email, String maskedLoginId) {
        super.sendLoginId(email, maskedLoginId);
        put(email, maskedLoginId);
    }

    @Override
    public String sendOrderNotice(String email, String subject, String body) {
        return super.sendOrderNotice(email, subject, body);
    }

    @Override
    public void sendAdminCode(String email, String purpose, String code) {
        super.sendAdminCode(email, purpose, code);
        put(email, code);
    }

    @Override
    public void sendAdminNotice(String email, String subject, String body) {
        super.sendAdminNotice(email, subject, body);
        notices.put(email.toLowerCase(), subject + "\n" + body);
    }

    @Override
    public void sendPhoneCode(String phoneDigits, String code) {
        super.sendPhoneCode(phoneDigits, code);
        put(phoneDigits, code);
    }
}
