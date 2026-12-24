package com.fashionshop.customer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 개발용 메일: 실제로 보내지 않고 서버 로그에 인증 코드를 찍어요.
 * ⚠️ 운영에 올리기 전에 진짜 발송기로 바꿔야 해요.
 * 2026-12-24 보안 점검 2차 뒤: 인증 코드·아이디는 기본으로 로그에 찍지 않아요(설정을 빠뜨리고 운영에 올려도 로그에 코드가 안 남게).
 * 꼭 보려면 shop.mail.log-codes=true (내 PC 개발용)
 */
@Component
@ConditionalOnProperty(name = "shop.mail.mode", havingValue = "log", matchIfMissing = true)
public class LogMailer implements ShopMailer {

    private static final Logger log = LoggerFactory.getLogger(LogMailer.class);

    private final boolean logCodes;

    public LogMailer(@Value("${shop.mail.log-codes:false}") boolean logCodes) {
        this.logCodes = logCodes;
    }

    private String show(String secret) {
        return logCodes ? secret : "(숨김: shop.mail.log-codes=false)";
    }

    @Override
    public void sendSignupCode(String email, String code) {
        log.info("[개발용 메일] {} 로 보낼 가입 인증 코드: {} (10분 안에 입력)", CustomerAccountService.maskEmail(email), show(code));
    }

    @Override
    public void sendAccountCode(String email, String purpose, String code) {
        log.info("[개발용 메일] {} 로 보낼 {} 인증 코드: {} (10분 안에 입력)", CustomerAccountService.maskEmail(email), purpose, show(code));
    }

    @Override
    public void sendLoginId(String email, String maskedLoginId) {
        log.info("[개발용 메일] {} 로 보낼 아이디 찾기 결과: {}", CustomerAccountService.maskEmail(email), show(maskedLoginId));
    }

    @Override
    public String sendOrderNotice(String email, String subject, String body) {
        log.info("[개발용 메일] {} 로 보낼 주문 알림: {} / {}", CustomerAccountService.maskEmail(email), subject, body);
        return null;
    }

    @Override
    public void sendAdminCode(String email, String purpose, String code) {
        log.info("[개발용 메일] {} 로 보낼 관리자 {} 인증번호: {} (5분 안에 입력)", CustomerAccountService.maskEmail(email), purpose, show(code));
    }

    @Override
    public void sendAdminNotice(String email, String subject, String body) {
        log.info("[개발용 메일] {} 로 보낼 관리자 알림: {}", CustomerAccountService.maskEmail(email), subject);
    }

    @Override
    public void sendPhoneCode(String phoneDigits, String code) {
        log.info("[개발용 문자] {} 로 보낼 인증번호: {} (3분 안에 입력)", CustomerAccountService.maskPhone(phoneDigits), show(code));
    }
}
