package com.fashionshop.customer;

/**
 * 고객에게 메일·문자 보내기. shop.mail.mode로 골라요.
 * - log(기본): LogMailer, 서버 로그에만 남겨요 (테스트)
 * - smtp: SmtpMailer, SMTP로 보내요. 데모는 Mailpit(가짜 메일함, http://localhost:8025)이라 실제로 나가지 않아요
 * 실제 발송 업체를 붙일 때도 이 인터페이스를 구현한 클래스를 하나 더 만들면 돼요.
 */
public interface ShopMailer {

    void sendSignupCode(String email, String code);

    /** 비밀번호 재설정·이메일 변경 인증 코드 */
    void sendAccountCode(String email, String purpose, String code);

    /** 아이디 찾기: 가린 아이디를 메일로 */
    void sendLoginId(String email, String maskedLoginId);

    /** 주문 알림(배송 완료·구매 확정 예정 등). 돌려준 값 = 발송 업체 메시지 번호(없으면 null) */
    String sendOrderNotice(String email, String subject, String body);

    /** 관리자 로그인·재인증 인증번호 (데모 CODE 방식). 관리자 로그인 이메일로 보내요 (2026-12-24 보안 점검: 화면 표시 대신) */
    void sendAdminCode(String email, String purpose, String code);

    /** 관리자 보안 알림(계정 잠김 등). 관리자 로그인 이메일로 보내요 (2026-12-24 잠금 자동 해제와 함께) */
    void sendAdminNotice(String email, String subject, String body);

    /** 휴대폰 인증번호 문자. ⚠️ 데모: 문자 업체 대신 가짜 문자(로그·Mailpit)예요. 본인 인증(PASS 등)은 사업자 계약이 필요해요 */
    void sendPhoneCode(String phoneDigits, String code);
}
