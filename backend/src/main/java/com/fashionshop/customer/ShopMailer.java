package com.fashionshop.customer;

/**
 * 고객에게 메일 보내기. 지금은 진짜 발송 대신 서버 로그에 남기는 LogMailer만 있어요.
 * 메일 발송 서비스를 붙일 때 이 인터페이스를 구현한 클래스를 하나 더 만들면 돼요.
 */
public interface ShopMailer {

    void sendSignupCode(String email, String code);

    /** 비밀번호 재설정·이메일 변경 인증 코드 */
    void sendAccountCode(String email, String purpose, String code);

    /** 아이디 찾기: 가린 아이디를 메일로 */
    void sendLoginId(String email, String maskedLoginId);

    /** 주문 알림(배송 완료·구매 확정 예정 등). 돌려준 값 = 발송 업체 메시지 번호(없으면 null) */
    String sendOrderNotice(String email, String subject, String body);
}
