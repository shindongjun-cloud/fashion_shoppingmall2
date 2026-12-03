package com.fashionshop.customer;

/**
 * 고객에게 메일 보내기. 지금은 진짜 발송 대신 서버 로그에 남기는 LogMailer만 있어요.
 * 메일 발송 서비스를 붙일 때 이 인터페이스를 구현한 클래스를 하나 더 만들면 돼요.
 */
public interface ShopMailer {

    void sendSignupCode(String email, String code);
}
