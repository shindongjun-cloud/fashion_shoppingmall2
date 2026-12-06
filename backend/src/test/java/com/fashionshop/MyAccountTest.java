package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.customer.CustomerAccountService.AddressForm;
import com.fashionshop.customer.MyAccountService;

/** 내 계정 관리: 비밀번호 변경(다른 기기 로그아웃), 휴대폰·이메일 변경, 배송지 관리, 아이디 찾기, 비밀번호 재설정(잠금 풀림), 상품 검색 */
class MyAccountTest extends AdminOrderTestBase {

    @org.springframework.beans.factory.annotation.Autowired com.fashionshop.customer.PhoneVerificationService phones;

    @Autowired MyAccountService my;

    String loginId(long memberId) {
        return jdbc.queryForObject("SELECT login_id FROM login_method WHERE member_id = ? AND login_id IS NOT NULL", String.class, memberId);
    }

    @Test
    void 비밀번호를_바꾸면_다른_기기는_로그아웃되고_새_비밀번호로_로그인된다() throws Exception {
        Member m = member();
        String id = loginId(m.id());
        TestBrowser other = new TestBrowser(port);
        assertThat(other.post("/api/auth/login", "{\"loginId\":\"" + id + "\",\"password\":\"" + PW + "\",\"remember\":false}").statusCode()).isEqualTo(200);

        assertThat(m.b().post("/api/me/password", "{\"current\":\"wrongPass999\",\"next\":\"brandNew123\"}").body()).contains("지금 비밀번호");
        assertThat(m.b().post("/api/me/password", "{\"current\":\"" + PW + "\",\"next\":\"short\"}").statusCode()).isEqualTo(400);
        assertThat(m.b().post("/api/me/password", "{\"current\":\"" + PW + "\",\"next\":\"brandNew123\"}").statusCode()).isEqualTo(200);

        assertThat(m.b().get("/api/me").statusCode()).isEqualTo(200);         // 바꾼 기기는 그대로
        assertThat(other.get("/api/me").statusCode()).isEqualTo(401);         // 다른 기기는 로그아웃
        TestBrowser again = new TestBrowser(port);
        assertThat(again.post("/api/auth/login", "{\"loginId\":\"" + id + "\",\"password\":\"brandNew123\",\"remember\":false}").statusCode()).isEqualTo(200);
    }

    @Test
    void 휴대폰_이메일_마케팅_배송지를_바꾼다() throws Exception {
        Member m = member();
        // 휴대폰 변경: 새 번호로 인증번호(가짜 문자) → 확인 → 변경. 인증 없이 바꾸면 거부
        assertThat(m.b().post("/api/me/phone", "{\"phone\":\"010-9876-5432\"}").body()).contains("휴대폰 인증을 먼저");
        var sentPhone = m.b().post("/api/me/phone/code", "{\"phone\":\"010-9876-1111\"}");
        assertThat(sentPhone.statusCode()).as(sentPhone.body()).isEqualTo(200);
        assertThat(sentPhone.body()).contains("verificationId").doesNotContain("demoCode");
        var ps = phones.send("010-9876-5432", "CHANGE_PHONE", m.id(), null);   // 코드를 보려고 서비스로 (문자는 개발용 로그)
        long pid = ps.verificationId();
        String pcode = ps.code();
        assertThat(m.b().post("/api/auth/phone/verify", "{\"verificationId\":" + pid + ",\"phone\":\"010-9876-5432\",\"code\":\"" + pcode + "\"}").statusCode())
                .isEqualTo(200);
        assertThat(m.b().post("/api/me/phone", "{\"phone\":\"010-9876-5432\",\"verificationId\":" + pid + "}").body()).contains("5432");
        // 같은 인증으로 또 바꿀 수 없어요
        assertThat(m.b().post("/api/me/phone", "{\"phone\":\"010-9876-5432\",\"verificationId\":" + pid + "}").body()).contains("휴대폰 인증을 먼저");

        String newEmail = "chg" + System.nanoTime() % 1000000 + "@example.com";
        var sent = my.requestEmailChange(m.id(), newEmail);
        assertThatThrownBy(() -> my.confirmEmailChange(m.id(), sent.verificationId(), newEmail, "000000".equals(sent.demoCode()) ? "111111" : "000000"))
                .hasMessageContaining("코드");
        my.confirmEmailChange(m.id(), sent.verificationId(), newEmail, sent.demoCode());
        assertThat(m.b().get("/api/me").body()).contains(newEmail.substring(newEmail.indexOf('@')));

        assertThat(m.b().post("/api/me/marketing", "{\"agree\":true}").statusCode()).isEqualTo(200);

        // 배송지: 하나 더 → 기본으로 → 기본을 지우면 남은 것이 기본
        accounts.addAddress(m.id(), new AddressForm("회사", "이영희", "010-4444-5555", "04524", "서울특별시 회사로 2", "5층", null, false));
        assertThat(my.addresses(m.id())).hasSize(2);
        assertThat(m.b().post("/api/me/addresses/2/default", "{}").statusCode()).isEqualTo(200);
        assertThat(my.addresses(m.id()).stream().filter(a -> a.isDefault()).findFirst().orElseThrow().addressSeq()).isEqualTo(2);
        assertThat(m.b().post("/api/me/addresses/2/delete", "{}").statusCode()).isEqualTo(200);
        var left = my.addresses(m.id());
        assertThat(left).hasSize(1);
        assertThat(left.get(0).isDefault()).isTrue();
    }

    @Test
    void 아이디를_찾고_비밀번호를_재설정하면_잠금도_풀린다() throws Exception {
        Member m = member();
        String id = loginId(m.id());
        String email = id + "@example.com";
        TestBrowser anon = new TestBrowser(port);

        String found = anon.post("/api/auth/find-id", "{\"name\":\"홍길동\",\"email\":\"" + email + "\"}").body();
        assertThat(found).contains("\"found\":true").contains(id.substring(0, 2)).doesNotContain("\"" + id + "\"");
        assertThat(anon.post("/api/auth/find-id", "{\"name\":\"다른이름\",\"email\":\"" + email + "\"}").body()).contains("\"found\":false");

        jdbc.update("UPDATE login_method SET fail_count = 10, status = 'LOGIN_METHOD_STATUS.LOCKED' WHERE member_id = ? AND login_id IS NOT NULL", m.id());
        assertThat(my.requestPasswordReset(id, "other@example.com")).isEmpty();
        var sent = my.requestPasswordReset(id, email).orElseThrow();
        my.resetPassword(sent.verificationId(), email, sent.demoCode(), "resetPass777");
        assertThat(m.b().get("/api/me").statusCode()).isEqualTo(401);   // 모든 기기 로그아웃
        assertThat(anon.post("/api/auth/login", "{\"loginId\":\"" + id + "\",\"password\":\"resetPass777\",\"remember\":false}").statusCode()).isEqualTo(200);
        assertThatThrownBy(() -> my.resetPassword(sent.verificationId(), email, sent.demoCode(), "again12345")).isNotNull();   // 한 번만
    }

    @Test
    void 상품을_이름으로_검색한다() throws Exception {
        String name = jdbc.queryForObject("SELECT p.product_name FROM product p JOIN sku k ON k.product_id = p.product_id WHERE k.sku_code = ?", String.class, sku);
        String word = name.split("\s+")[0];
        TestBrowser anon = new TestBrowser(port);
        String r = anon.get("/api/products?q=" + java.net.URLEncoder.encode(word, "UTF-8")).body();
        assertThat(r).contains(name);
        assertThat(anon.get("/api/products?q=" + java.net.URLEncoder.encode("없는검색어zzz%_", "UTF-8")).body()).contains("\"total\":0");
    }
}
