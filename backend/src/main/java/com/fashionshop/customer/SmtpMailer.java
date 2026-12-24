package com.fashionshop.customer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/**
 * SMTP 메일 (shop.mail.mode=smtp). 데모는 Mailpit(docker compose의 가짜 메일함)으로 보내서 실제로 나가지 않아요.
 * 보낸 메일은 http://localhost:8025 에서 봐요.
 * - 인증 코드 메일이 실패하면 로그만 남기고 넘어가요. 코드는 메일함으로만 가요(2026-12-24 보안 점검: 화면 표시를 없앴어요).
 *   메일 서버(Mailpit)가 꺼져 있으면 코드를 받을 수 없어요 → docker compose up -d. ⚠️ 실제 운영에서는 실패를 화면에 알려야 해요
 * - 주문 알림이 실패하면 예외를 던져요 → 알림 기록이 "발송 실패"로 남아요(OrderNotifier)
 * - 휴대폰 문자는 가짜예요: "<번호>@sms.demo" 주소로 메일을 보내 Mailpit에서 문자처럼 봐요
 */
@Component
@ConditionalOnProperty(name = "shop.mail.mode", havingValue = "smtp")
public class SmtpMailer implements ShopMailer {

    private static final Logger log = LoggerFactory.getLogger(SmtpMailer.class);
    static final String BRAND = "[SLOW ARCHIVE] ";

    private final JavaMailSender sender;
    private final String from;

    public SmtpMailer(JavaMailSender sender, @Value("${shop.mail.from:no-reply@slow-archive.demo}") String from,
                      @Value("${spring.mail.host:}") String mailHost, @Value("${shop.seo.public-base-url:}") String publicBaseUrl) {
        this.sender = sender;
        this.from = from;
        SmtpMailerGuard.check(mailHost, publicBaseUrl);   // 데모 메일함 설정으로 바깥에 배포하면 켜지지 않아요 (보안 점검 2차 A3)
    }

    void send(String to, String subject, String body) {
        SimpleMailMessage m = new SimpleMailMessage();
        m.setFrom(from);
        m.setTo(to);
        m.setSubject(subject);
        m.setText(body + "\n\n— SLOW ARCHIVE (포트폴리오용 데모 쇼핑몰, 실제로 판매하지 않아요)");
        sender.send(m);
    }

    private void sendCode(String to, String subject, String body) {
        try {
            send(to, subject, body);
        } catch (MailException e) {
            log.warn("인증 메일을 보내지 못했어요 (메일 서버가 꺼져 있나요? docker compose up -d): {}", e.getMessage());
        }
    }

    @Override
    public void sendSignupCode(String email, String code) {
        sendCode(email, BRAND + "회원가입 인증 코드 " + code, "회원가입 인증 코드는 " + code + " 예요.\n10분 안에 가입 화면에 입력해 주세요.\n직접 요청하지 않았다면 이 메일은 무시해 주세요.");
    }

    @Override
    public void sendAccountCode(String email, String purpose, String code) {
        sendCode(email, BRAND + purpose + " 인증 코드 " + code, purpose + " 인증 코드는 " + code + " 예요.\n10분 안에 입력해 주세요.\n직접 요청하지 않았다면 비밀번호를 바꿔 주세요.");
    }

    @Override
    public void sendLoginId(String email, String maskedLoginId) {
        sendCode(email, BRAND + "아이디 찾기 결과", "가입하신 아이디는 " + maskedLoginId + " 예요.\n개인정보 보호를 위해 일부를 가렸어요.");
    }

    @Override
    public String sendOrderNotice(String email, String subject, String body) {
        send(email, BRAND + subject, body);
        return null;   // Mailpit은 메시지 번호를 돌려주지 않아요
    }

    @Override
    public void sendAdminCode(String email, String purpose, String code) {
        sendCode(email, BRAND + "관리자 " + purpose + " 인증번호 " + code, "관리자 " + purpose + " 인증번호는 " + code + " 예요.\n5분 안에 입력해 주세요.\n직접 요청하지 않았다면 비밀번호를 바로 바꿔 주세요.");
    }

    @Override
    public void sendAdminNotice(String email, String subject, String body) {
        send(email, BRAND + "[관리자 알림] " + subject, body);
    }

    @Override
    public void sendPhoneCode(String phoneDigits, String code) {
        sendCode(phoneDigits + "@sms.demo", "[문자] " + CustomerAccountService.formatPhone(phoneDigits),
                "[SLOW ARCHIVE] 인증번호 [" + code + "] 3분 안에 입력해 주세요.\n(데모: 실제 문자가 아니라 가짜 문자함이에요)");
    }
}
