package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.common.db.DbClock;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.customer.CustomerAccountService;
import com.fashionshop.customer.CustomerAccountService.AddressForm;
import com.fashionshop.customer.CustomerAccountService.LoginType;
import com.fashionshop.customer.CustomerAccountService.SignupForm;

/** 고객 쓰기 함수: 가입 규칙, 인증 코드, 배송지, 정지·탈퇴 흐름, 재가입 확인 */
class CustomerTest extends IntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String PW = "testPass1234";

    @Autowired CustomerAccountService customers;
    @Autowired CryptoService crypto;
    @Autowired DbClock clock;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;

    private SignupForm own(String email, String loginId) {
        return new SignupForm(email, "홍길동", LocalDate.of(1995, 3, 15), "010-0123-4567", LoginType.OWN, loginId, PW, null, false, "1.2.*.*");
    }

    private long signup(SignupForm f) {
        var code = customers.requestSignupCode(f.email());
        return customers.completeSignup(code.verificationId(), code.code(), f).memberId();
    }

    private String uniq() {
        return "ct" + SEQ.incrementAndGet() + System.nanoTime() % 100000;
    }

    @Test
    void 가입하면_회원_개인정보_로그인수단_동의_상태이력이_한번에_생긴다() {
        String u = uniq();
        String email = u.toUpperCase() + "@Example.com";   // 대소문자는 무시해요
        long id = signup(new SignupForm(email, "남궁민수", LocalDate.of(1990, 2, 28), "01001234567", LoginType.OWN, u, PW, null, true, "1.2.*.*"));

        assertThat(jdbc.queryForObject("SELECT status FROM member WHERE member_id = ?", String.class, id)).isEqualTo("MEMBER_STATUS.ACTIVE");
        var p = jdbc.queryForMap("SELECT * FROM customer_privacy WHERE customer_id = ?", id);
        assertThat(crypto.decrypt((byte[]) p.get("name_encrypted"))).isEqualTo("남궁민수");
        assertThat(p.get("name_masked")).isEqualTo("남**수");
        assertThat(p.get("phone_masked")).isEqualTo("010-****-4567");
        assertThat(crypto.decrypt((byte[]) p.get("email_encrypted"))).isEqualTo(u.toLowerCase() + "@example.com");
        assertThat((String) p.get("email_masked")).endsWith("***@example.com");
        assertThat(p.get("birth_month_day")).isEqualTo("0228");
        // 비밀번호는 bcrypt 해시로만
        assertThat(jdbc.queryForObject("SELECT password_hash FROM login_method WHERE member_id = ?", String.class, id)).startsWith("$2");
        // 필수 3개 + 마케팅 동의
        assertThat(count("SELECT COUNT(*) FROM customer_consent WHERE customer_id = " + id)).isEqualTo(4);
        assertThat(count("SELECT COUNT(*) FROM member_status_history WHERE member_id = " + id + " AND before_status IS NULL")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM email_verification WHERE member_id = " + id + " AND status = 'EMAIL_VERIFICATION_STATUS.DONE'")).isEqualTo(1);

        // 마케팅: 같은 상태면 아무것도 안 하고, 철회는 한 줄 추가
        assertThat(customers.setMarketingConsent(id, true, null)).isFalse();
        assertThat(customers.setMarketingConsent(id, false, null)).isTrue();
        assertThat(count("SELECT COUNT(*) FROM customer_consent WHERE customer_id = " + id)).isEqualTo(5);
    }

    @Test
    void 인증_코드는_틀리면_횟수가_쌓이고_5번이면_무효_한번_쓴_인증은_다시_못_쓴다() {
        String u = uniq();
        String email = u + "@example.com";
        var code = customers.requestSignupCode(email);
        for (int i = 1; i <= 4; i++) {
            assertThatThrownBy(() -> customers.completeSignup(code.verificationId(), "999999x", own(email, u)))
                    .isInstanceOf(BusinessRuleException.class).hasMessageContaining("틀렸어요");
        }
        assertThatThrownBy(() -> customers.completeSignup(code.verificationId(), "999999x", own(email, u))).hasMessageContaining("무효");
        // 맞는 코드를 넣어도 이미 무효
        assertThatThrownBy(() -> customers.completeSignup(code.verificationId(), code.code(), own(email, u))).hasMessageContaining("C-93");

        // 새 코드로 가입 → 같은 인증으로 다시 가입은 안 돼요
        var again = customers.requestSignupCode(email);
        customers.completeSignup(again.verificationId(), again.code(), own(email, u));
        String u2 = uniq();
        assertThatThrownBy(() -> customers.completeSignup(again.verificationId(), again.code(), own(email, u2))).hasMessageContaining("C-93");
        // 같은 이메일로 또 가입은 안 돼요
        assertThatThrownBy(() -> signup(own(email, u2))).hasMessageContaining("C-96");
    }

    @Test
    void 만19세_미만_잘못된_아이디_약한_비밀번호는_가입할_수_없다() {
        String u = uniq();
        LocalDate eighteen = LocalDate.now().minusYears(19).plusDays(1);   // 내일이 19번째 생일
        var young = new SignupForm(u + "@example.com", "김청소", eighteen, "010-0111-2222", LoginType.OWN, u, PW, null, false, null);
        assertThatThrownBy(() -> signup(young)).hasMessageContaining("C-17");
        var badId = own(uniq() + "@example.com", "1abc");
        assertThatThrownBy(() -> signup(badId)).hasMessageContaining("C-25");
        String u3 = uniq();
        var weak = new SignupForm(u3 + "@example.com", "김약함", LocalDate.of(1990, 1, 1), "010-0111-2222", LoginType.OWN, u3, "password", null, false, null);
        assertThatThrownBy(() -> signup(weak)).hasMessageContaining("비밀번호");
        // 이미 쓰는 아이디
        String u4 = uniq();
        signup(own(u4 + "@example.com", u4));
        assertThatThrownBy(() -> signup(own(uniq() + "@example.com", u4))).hasMessageContaining("C-23");
    }

    @Test
    void 배송지는_첫_번째가_기본이고_기본은_하나_20개까지() {
        String u = uniq();
        long id = signup(own(u + "@example.com", u));
        var a = new AddressForm("집", "홍길동", "010-0123-4567", "06000", "서울특별시 강남구 테헤란로 1", "101동 101호", null, false);
        assertThat(customers.addAddress(id, a)).isEqualTo(1);
        assertThat(customers.addAddress(id, new AddressForm("회사", "홍길동", "010-0123-4567", "13494", "경기도 성남시 분당구 판교역로 1", "3층", "문 앞", true))).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT address_seq FROM member_address WHERE member_id = ? AND is_default = 1", Integer.class, id)).isEqualTo(2);
        for (int i = 3; i <= 20; i++) customers.addAddress(id, a);
        assertThatThrownBy(() -> customers.addAddress(id, a)).hasMessageContaining("C-38");
        assertThatThrownBy(() -> customers.addAddress(id, new AddressForm(null, "홍", "010-0123-4567", "123", "길", "1", null, false)))
                .hasMessageContaining("C-40");
    }

    @Test
    void 정지_중에는_탈퇴_신청_불가_해제하면_가능_유예가_끝나야_완료() {
        String u = uniq();
        String email = u + "@example.com";
        long id = signup(own(email, u));
        customers.addAddress(id, new AddressForm("집", "홍길동", "010-0123-4567", "06000", "서울 테헤란로 1", "1층", null, true));
        customers.linkSocialLogin(id, LoginType.KAKAO, "k" + u);

        assertThatThrownBy(() -> customers.suspend(1, id, " ")).hasMessageContaining("C-45");
        customers.suspend(1, id, "테스트 정지");
        assertThatThrownBy(() -> customers.requestWithdrawal(id, "LOW_USE", null)).hasMessageContaining("C-88");
        customers.releaseSuspension(1, id, null);

        long w = customers.requestWithdrawal(id, "LOW_USE", null);
        assertThat(jdbc.queryForObject("SELECT status FROM member WHERE member_id = ?", String.class, id)).isEqualTo("MEMBER_STATUS.WITHDRAW_REQUESTED");
        assertThatThrownBy(() -> customers.completeWithdrawal(w)).hasMessageContaining("C-48");   // 아직 유예 중

        // 8일 뒤 (DB 시계 돌리기)
        tx.executeWithoutResult(s -> {
            clock.travelTo(LocalDateTime.now().plusDays(8));
            customers.completeWithdrawal(w);
        });
        assertThat(jdbc.queryForObject("SELECT status FROM member WHERE member_id = ?", String.class, id)).isEqualTo("MEMBER_STATUS.WITHDRAWN");
        // 탈퇴 완료 알림은 개인정보를 지우기 전에 바로 보냈어요 (받은 곳 표시값이 남고 "발송 완료")
        assertThat(jdbc.queryForObject("""
                SELECT CONCAT(status, '|', recipient_masked <> '(이메일 없음)') FROM member_notification
                 WHERE customer_id = ? AND notification_type = 'NOTIFICATION_TYPE.WITHDRAW_DONE'""", String.class, id)).isEqualTo("NOTIFICATION_STATUS.SENT|1");
        assertThat(count("SELECT COUNT(*) FROM login_method WHERE member_id = " + id)).isZero();
        assertThat(count("SELECT COUNT(*) FROM member_address WHERE member_id = " + id)).isZero();
        assertThat(count("SELECT COUNT(*) FROM email_verification WHERE member_id = " + id)).isZero();
        assertThat(count("SELECT COUNT(*) FROM customer_privacy WHERE customer_id = " + id
                + " AND status = 'PRIVACY_STATUS.DESTROYED' AND name_encrypted IS NULL AND email_hash IS NULL")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM member_withdrawal WHERE withdrawal_id = " + w
                + " AND status = 'WITHDRAWAL_STATUS.DONE' AND rejoin_email_hash IS NOT NULL AND rejoin_login_key_hash IS NOT NULL")).isEqualTo(1);
        // 상태 이력: 가입 → 정지 → 해제 → 탈퇴 요청 → 탈퇴
        assertThat(count("SELECT COUNT(*) FROM member_status_history WHERE member_id = " + id)).isEqualTo(5);

        // 재가입 확인 (C-37): 같은 아이디 + 다른 이메일은 거부, 같은 이메일 + 새 아이디는 가입되지만 "재가입" 표시
        assertThatThrownBy(() -> signup(own(uniq() + "@example.com", u))).hasMessageContaining("C-37");
        String u2 = uniq();
        var code = customers.requestSignupCode(email);
        assertThat(customers.completeSignup(code.verificationId(), code.code(), own(email, u2)).rejoined()).isTrue();
    }

    @Test
    void 탈퇴는_유예_중에_철회할_수_있다() {
        String u = uniq();
        long id = signup(own(u + "@example.com", u));
        customers.requestWithdrawal(id, "ETC", "그냥요");
        assertThatThrownBy(() -> customers.requestWithdrawal(id, "LOW_USE", null)).isInstanceOf(BusinessRuleException.class);
        customers.cancelWithdrawal(id);
        assertThat(jdbc.queryForObject("SELECT status FROM member WHERE member_id = ?", String.class, id)).isEqualTo("MEMBER_STATUS.ACTIVE");
        assertThat(count("SELECT COUNT(*) FROM member_withdrawal WHERE member_id = " + id + " AND status = 'WITHDRAWAL_STATUS.CANCELED'")).isEqualTo(1);
    }

    @Autowired com.fashionshop.customer.VerificationCleanup cleanup;

    @Test
    void 이메일_휴대폰_인증_기록은_30일_지나면_지워지고_최근_기록은_남는다() {
        String tag = Long.toHexString(System.nanoTime());
        String oldE = (tag + "e1").repeat(8).substring(0, 64), newE = (tag + "e2").repeat(8).substring(0, 64);
        String oldP = (tag + "p1").repeat(8).substring(0, 64), newP = (tag + "p2").repeat(8).substring(0, 64);
        String email = "INSERT INTO email_verification (email_hash, verification_purpose_type, code_hash, expires_at, status, created_at, created_by, updated_by)"
                + " VALUES (?, 'VERIFICATION_PURPOSE_TYPE.SIGNUP', ?, NOW(3) - INTERVAL ? DAY + INTERVAL 5 MINUTE, 'EMAIL_VERIFICATION_STATUS.INVALID', NOW(3) - INTERVAL ? DAY, 'test', 'test')";
        jdbc.update(email, oldE, oldE, 31, 31);
        jdbc.update(email, newE, newE, 29, 29);
        String phone = "INSERT INTO phone_verification (phone_hash, purpose_type, code_hash, expires_at, status, created_at, created_by, updated_by)"
                + " VALUES (?, 'SIGNUP', ?, NOW(3) - INTERVAL ? DAY + INTERVAL 2 MINUTE, 'INVALID', NOW(3) - INTERVAL ? DAY, 'test', 'test')";
        jdbc.update(phone, oldP, oldP, 31, 31);
        jdbc.update(phone, newP, newP, 29, 29);

        var r = cleanup.purge(com.fashionshop.customer.VerificationCleanup.KEEP_DAYS);
        assertThat(r.emails()).isGreaterThanOrEqualTo(1);
        assertThat(r.phones()).isGreaterThanOrEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM email_verification WHERE email_hash = '" + oldE + "'")).isZero();
        assertThat(count("SELECT COUNT(*) FROM email_verification WHERE email_hash = '" + newE + "'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM phone_verification WHERE phone_hash = '" + oldP + "'")).isZero();
        assertThat(count("SELECT COUNT(*) FROM phone_verification WHERE phone_hash = '" + newP + "'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM email_verification WHERE created_at < NOW(3) - INTERVAL 30 DAY")).isZero();
        assertThat(count("SELECT COUNT(*) FROM phone_verification WHERE created_at < NOW(3) - INTERVAL 30 DAY")).isZero();
    }

    @Autowired com.fashionshop.customer.SessionCleanup sessionCleanup;

    @Test
    void 끝난_세션은_3개월_지나면_지워지고_최근_세션과_사용_중_세션은_남는다() {
        String u = uniq();
        long member = signup(own(u + "@example.com", u));   // 회원ID = 고객ID
        String tag = Long.toHexString(System.nanoTime());
        String sql = "INSERT INTO session (customer_id, customer_type, session_type, session_token_hash, is_remember_login, login_method_type, expires_at, status,"
                + " created_at, created_by, updated_at, updated_by) VALUES (?, 'CUSTOMER_TYPE.MEMBER', 'SESSION_TYPE.LOGIN', ?, 0, 'LOGIN_METHOD_TYPE.OWN',"
                + " NOW(3) - INTERVAL ? DAY + INTERVAL 12 HOUR, ?, NOW(3) - INTERVAL ? DAY, 'test', NOW(3) - INTERVAL ? DAY, 'test')";
        String[] h = new String[5];
        for (int i = 0; i < 5; i++) h[i] = (tag + "s" + i).repeat(10).substring(0, 64);
        jdbc.update(sql, member, h[0], 100, "SESSION_STATUS.ENDED", 100, 100);    // 100일 전에 로그아웃 → 지움
        jdbc.update(sql, member, h[1], 80, "SESSION_STATUS.REVOKED", 80, 80);     // 80일 전 강제 종료 → 남김
        jdbc.update(sql, member, h[2], 100, "SESSION_STATUS.ACTIVE", 100, 100);   // 100일 전에 만료(사용 상태 그대로) → 지움
        jdbc.update(sql, member, h[3], 80, "SESSION_STATUS.ACTIVE", 80, 80);      // 80일 전 만료 → 남김
        jdbc.update(sql, member, h[4], 120, "SESSION_STATUS.ENDED", 120, 10);     // 120일 전 생성, 10일 전 종료 → 남김(끝난 때 기준)

        assertThat(sessionCleanup.purge(com.fashionshop.customer.SessionCleanup.KEEP_MONTHS)).isGreaterThanOrEqualTo(2);
        int[] expect = {0, 1, 0, 1, 1};
        for (int i = 0; i < 5; i++)
            assertThat(count("SELECT COUNT(*) FROM session WHERE session_token_hash = '" + h[i] + "'")).as("세션 " + i).isEqualTo(expect[i]);
        jdbc.update("DELETE FROM session WHERE session_token_hash IN (?, ?, ?)", h[1], h[3], h[4]);
    }

    private long count(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }
}
