package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import com.fashionshop.admin.AdminAccountService;
import com.fashionshop.admin.AdminSessionService;
import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.demo.DemoDataRunner;

/**
 * 데모 관리자 로그인 (인증번호 방식, shop.admin.login-mode=CODE, 2026-12-17):
 * 아이디 + 비밀번호 → 인증번호 → 로그인. 틀리면 실패 횟수, 한 번 쓴 번호는 끝, 첫 설정은 OTP 없이, 재인증도 인증번호.
 */
@TestPropertySource(properties = "shop.admin.login-mode=CODE")
class AdminCodeLoginTest extends IntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String PW = "codeLoginPass1234";

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired AdminAccountService admins;
    @Autowired AdminSessionService sessions;
    @Autowired com.fashionshop.demo.DemoProductSeeder productSeeder;
    @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbcClient;
    @Autowired CapturingMailer mail;
    @org.springframework.beans.factory.annotation.Value("${shop.demo.admin-password}") String demoPassword;

    private long superAdmin() {
        List<Long> ids = jdbc.queryForList("SELECT admin_id FROM admin WHERE login_email = 'admin2@example.com'", Long.class);
        if (!ids.isEmpty()) return ids.get(0);
        new DemoDataRunner(admins, demoPassword, productSeeder, jdbcClient,
                new org.springframework.core.io.ClassPathResource("demo/없는-파일.json"), null, 0, "", passwordEncoder).run(null);
        return jdbc.queryForObject("SELECT admin_id FROM admin WHERE login_email = 'admin2@example.com'", Long.class);
    }

    private String newStaff() {
        String email = "code" + SEQ.incrementAndGet() + "-" + System.nanoTime() % 100000 + "@example.com";
        admins.createActiveStaff(superAdmin(), email, "직원", "CS팀", "CS", PW);
        return email;
    }

    private static String json(String email, String pw, String otp) {
        return "{\"email\":\"" + email + "\",\"password\":\"" + pw + "\"" + (otp == null ? "" : ",\"otp\":\"" + otp + "\"") + "}";
    }

    private static int fails(JdbcTemplate jdbc, String email) {
        return jdbc.queryForObject("SELECT fail_count FROM admin WHERE login_email = ?", Integer.class, email);
    }

    @Test
    void 아이디_비밀번호_인증번호로_로그인하고_번호는_한번만_쓴다() throws Exception {
        TestBrowser b = new TestBrowser(port);
        // 로그인 방식만 알려 주고 관리자 이메일은 알려 주지 않아요 (보안 점검 V2)
        assertThat(b.get("/api/admin/login-options").body()).contains("\"mode\":\"CODE\"").doesNotContain("@");
        String email = newStaff();

        // 비밀번호가 틀리면 번호를 주지 않고 실패 1번 (횟수는 화면에 보여 주지 않아요, 보안 점검 V3)
        var bad = b.post("/api/admin/login/code", json(email, "wrong-password-1", null));
        assertThat(bad.body()).contains("인증번호가 틀렸어요").doesNotContain("(1/5)");
        assertThat(fails(jdbc, email)).isEqualTo(1);
        assertThat(mail.last(email)).isNull();

        // 맞으면 6자리가 관리자 이메일로만 가요 (응답에는 없어요, 보안 점검 V1). 틀린 번호는 실패 2번
        var issued = b.post("/api/admin/login/code", json(email, PW, null));
        assertThat(issued.body()).contains("\"needed\":true").doesNotContain("demoCode").doesNotContainPattern("\\d{6}");
        String c1 = mail.last(email);
        assertThat(c1).matches("\\d{6}");
        String wrong = c1.equals("000000") ? "111111" : "000000";
        assertThat(b.post("/api/admin/login", json(email, PW, wrong)).body()).contains("인증번호가 틀렸어요").doesNotContain("(2/5)");
        assertThat(fails(jdbc, email)).isEqualTo(2);
        // 맞는 번호 → 로그인, 실패 횟수 0
        var ok = b.post("/api/admin/login", json(email, PW, c1));
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(ok.body()).contains("DONE");
        assertThat(b.get("/api/admin/me").statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT fail_count FROM admin WHERE login_email = ?", Integer.class, email)).isZero();

        // 같은 번호를 다시 쓰면 안 돼요
        TestBrowser other = new TestBrowser(port);
        assertThat(other.post("/api/admin/login", json(email, PW, c1)).statusCode()).isNotEqualTo(200);

        // 재인증: 인증번호 받기 → 맞으면 통과, 한 번 쓴 번호·틀린 번호는 거절
        long id = jdbc.queryForObject("SELECT admin_id FROM admin WHERE login_email = ?", Long.class, email);
        long sessionId = jdbc.queryForObject("SELECT MAX(admin_session_id) FROM admin_session WHERE admin_id = ?", Long.class, id);
        ActiveAdmin me = new ActiveAdmin(id, sessionId, "CS", false, false, true, false);
        sessions.requestReverifyCode(me);
        String r1 = mail.last(email);
        sessions.reverify(me, r1);
        assertThatThrownBy(() -> sessions.reverify(me, r1)).hasMessageContaining("인증번호가 맞지 않아요");
    }

    @Test
    void 임시_비밀번호_직원은_번호_없이_들어와_OTP_등록_없이_설정을_마친다() throws Exception {
        long sup = superAdmin();
        String email = newStaff();
        long id = jdbc.queryForObject("SELECT admin_id FROM admin WHERE login_email = ?", Long.class, email);
        admins.reissueTempPassword(sup, id, "tempPassword1234", "테스트");

        TestBrowser b = new TestBrowser(port);
        assertThat(b.post("/api/admin/login/code", json(email, "tempPassword1234", null)).body()).contains("\"needed\":false");
        assertThat(b.post("/api/admin/login", json(email, "tempPassword1234", null)).body()).contains("SETUP");
        var done = b.post("/api/admin/setup", "{\"newPassword\":\"newAdminPass5678\",\"otp\":\"\",\"agreePledge\":true}");
        assertThat(done.statusCode()).as(done.body()).isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT status FROM admin WHERE admin_id = ?", String.class, id)).isEqualTo("ADMIN_STATUS.ACTIVE");
    }
}
