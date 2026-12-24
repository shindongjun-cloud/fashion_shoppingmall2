package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import com.fashionshop.admin.AdminAccountService;
import com.fashionshop.admin.Totp;
import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.demo.DemoDataRunner;
import com.fashionshop.customer.CustomerAccountService;
import com.fashionshop.customer.CustomerAccountService.LoginType;
import com.fashionshop.customer.CustomerAccountService.SignupForm;

/** 관리자 로그인(OTP) · 첫 설정 · 고객 개인정보 열람과 열람 기록 */
class AdminAuthTest extends IntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String TEMP = "tempPassword1234";
    private static final String NEW_PW = "newAdminPass5678";

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired AdminAccountService admins;
    @Autowired com.fashionshop.admin.AdminStaffService staff;
    @Autowired com.fashionshop.admin.AdminSessionService sessions;
    @Autowired CapturingMailer mail;
    @Autowired org.springframework.transaction.PlatformTransactionManager txManager;
    @Autowired CustomerAccountService customers;
    @Autowired CryptoService crypto;
    @Autowired com.fashionshop.demo.DemoProductSeeder productSeeder;
    @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbcClient;
    @org.springframework.beans.factory.annotation.Value("${shop.demo.admin-password}") String demoPassword;

    /**
     * 사용 중인 최고 관리자 = 데모 관리자2. 없으면 데모 관리자 넣기를 그대로 돌려요
     * (SkeletonTest와 어느 쪽이 먼저 돌아도 같은 결과가 되게)
     */
    private long superAdmin() {
        List<Long> ids = jdbc.queryForList("SELECT admin_id FROM admin WHERE login_email = 'admin2@example.com'", Long.class);
        if (!ids.isEmpty()) return ids.get(0);
        new DemoDataRunner(admins, demoPassword, productSeeder, jdbcClient,
                new org.springframework.core.io.ClassPathResource("demo/없는-파일.json"), null, 0, "", passwordEncoder).run(null);
        return jdbc.queryForObject("SELECT admin_id FROM admin WHERE login_email = 'admin2@example.com'", Long.class);
    }

    /** 새 직원을 만들고 임시 비밀번호 발급 → "등록" 상태 */
    private String newRegistered(String role) {
        long sup = superAdmin();
        String email = "staff" + SEQ.incrementAndGet() + "-" + System.nanoTime() % 100000 + "@example.com";
        long id = admins.createActiveStaff(sup, email, "직원", "CS팀", role, TEMP + "-old");
        admins.reissueTempPassword(sup, id, TEMP, "테스트 임시 비밀번호");
        return email;
    }

    private String otpSecretOf(String email) {
        return crypto.decrypt(jdbc.queryForObject("SELECT otp_secret_encrypted FROM admin WHERE login_email = ?", byte[].class, email));
    }

    private static String login(String email, String pw, String otp) {
        return "{\"email\":\"" + email + "\",\"password\":\"" + pw + "\",\"otp\":" + (otp == null ? "null" : "\"" + otp + "\"") + "}";
    }

    /** 첫 설정까지 마친 관리자로 로그인된 브라우저 */
    private TestBrowser activeAdmin(String role) throws Exception {
        String email = newRegistered(role);
        TestBrowser b = new TestBrowser(port);
        assertThat(b.post("/api/admin/login", login(email, TEMP, null)).body()).contains("SETUP");
        String secret = b.get("/api/admin/setup").body().replaceAll(".*\"otpSecret\":\"([A-Z2-7]+)\".*", "$1");
        var done = b.post("/api/admin/setup", "{\"newPassword\":\"" + NEW_PW + "\",\"otp\":\"" + Totp.codeAt(secret, Instant.now()) + "\",\"agreePledge\":true}");
        assertThat(done.statusCode()).isEqualTo(204);
        return b;
    }

    private long member() {
        String email = "pv" + SEQ.incrementAndGet() + "-" + System.nanoTime() % 100000 + "@example.com";
        var code = customers.requestSignupCode(email);
        return customers.completeSignup(code.verificationId(), code.code(), new SignupForm(email, "박열람", LocalDate.of(1990, 3, 15),
                "010-0444-5555", LoginType.OWN, "pv" + System.nanoTime() % 1000000, "pvPass1234", null, false, null)).memberId();
    }

    @Test
    void 최고_관리자가_잠금을_풀거나_비밀번호_OTP를_초기화한다() throws Exception {
        activeAdmin("CS");
        String email = jdbc.queryForObject("""
                SELECT a.login_email FROM admin_session s JOIN admin a USING (admin_id) ORDER BY s.admin_session_id DESC LIMIT 1""", String.class);
        long id = jdbc.queryForObject("SELECT admin_id FROM admin WHERE login_email = ?", Long.class, email);
        TestBrowser x = new TestBrowser(port);
        for (int i = 1; i <= 5; i++) x.post("/api/admin/login", login(email, NEW_PW, "000000"));
        assertThat(jdbc.queryForObject("SELECT status FROM admin WHERE admin_id = ?", String.class, id)).isEqualTo("ADMIN_STATUS.LOCKED");

        long superId = superAdmin();
        var sup = new com.fashionshop.admin.AdminSessionService.ActiveAdmin(superId, 0, "SUPER", true, false, true, true);
        var cs = new com.fashionshop.admin.AdminSessionService.ActiveAdmin(id, 0, "CS", false, false, true, true);
        assertThatThrownBy(() -> staff.list(cs)).hasMessageContaining("AD-14");
        assertThatThrownBy(() -> staff.unlock(sup, superId, "본인", null)).hasMessageContaining("AD-18");
        assertThatThrownBy(() -> staff.unlock(sup, id, " ", null)).hasMessageContaining("사유");
        assertThat(staff.list(sup)).anySatisfy(r -> assertThat(r.adminId() == id && r.status().equals("LOCKED")).isTrue());
        // 10분 안 OTP가 없으면 다시 물어봐요
        var stale = new com.fashionshop.admin.AdminSessionService.ActiveAdmin(superId, 0, "SUPER", true, false, true, false);
        assertThatThrownBy(() -> staff.unlock(stale, id, "전화 확인", null)).hasMessageContaining("OTP_REQUIRED");

        // 잠금 풀기 → 사용, 실패 0 → 원래 비밀번호 + (다음 칸) OTP로 들어와요
        staff.unlock(sup, id, "전화로 본인 확인", null);
        assertThat(jdbc.queryForMap("SELECT status, fail_count FROM admin WHERE admin_id = ?", id))
                .containsEntry("status", "ADMIN_STATUS.ACTIVE").containsEntry("fail_count", 0);
        assertThat(x.post("/api/admin/login", login(email, NEW_PW, Totp.codeAt(otpSecretOf(email), Instant.now().plusSeconds(30)))).body()).contains("DONE");

        // 초기화 → 임시 비밀번호 한 번, 그걸로 들어오면 첫 설정 화면
        var r = staff.reissue(sup, id, "OTP 휴대폰 분실", null);
        assertThat(r.tempPassword()).hasSize(14).matches(".*[A-Za-z].*").matches(".*[0-9].*");
        assertThat(jdbc.queryForObject("SELECT status FROM admin WHERE admin_id = ?", String.class, id)).isEqualTo("ADMIN_STATUS.REGISTERED");
        assertThat(new TestBrowser(port).post("/api/admin/login", login(email, r.tempPassword(), null)).body()).contains("SETUP");
    }

    @Test
    void 믿는_프록시가_보낸_고객_IP를_써요() throws Exception {
        // 테스트 클라이언트(127.0.0.1)는 믿는 프록시라 X-Forwarded-For의 IP가 접속 IP가 돼요 → 허용 IP가 아니라고 표시
        String email = newRegistered("CS");
        var r = new TestBrowser(port).post("/api/admin/login", login(email, TEMP, null), "X-Forwarded-For", "203.0.113.9");
        assertThat(r.body()).contains("SETUP");
        assertThat(jdbc.queryForMap("""
                SELECT s.ip_masked, s.is_allowed_ip FROM admin_session s JOIN admin a USING (admin_id) WHERE a.login_email = ? ORDER BY s.admin_session_id DESC LIMIT 1""", email))
                .containsEntry("is_allowed_ip", false).extractingByKey("ip_masked").isEqualTo("203.0.*.*");
    }

    @Test
    void OTP는_같은_코드를_두_번_못_쓴다() {
        long id = jdbc.queryForObject("SELECT admin_id FROM admin WHERE login_email = ?", Long.class, newRegistered("CS"));
        String secret = Totp.newSecret();
        Instant now = Instant.now();
        String code = Totp.codeAt(secret, now);
        assertThat((Totp.verifyOnce(jdbcClient, id, secret, code, now))).isTrue();
        assertThat((Totp.verifyOnce(jdbcClient, id, secret, code, now))).isFalse();                       // 같은 코드
        assertThat((Totp.verifyOnce(jdbcClient, id, secret, Totp.codeAt(secret, now.minusSeconds(30)), now))).isFalse();   // 이전 코드
        assertThat((Totp.verifyOnce(jdbcClient, id, secret, Totp.codeAt(secret, now.plusSeconds(30)), now))).isTrue();     // 다음 코드
    }

    @Test
    void OTP_계산은_표준_예시와_같다() {
        // RFC 6238 부록 B: 비밀값 "12345678901234567890", 59초 → 94287082 (끝 6자리 287082)
        String secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
        assertThat(Totp.codeAt(secret, Instant.ofEpochSecond(59))).isEqualTo("287082");
        assertThat(Totp.verify(secret, "287082", Instant.ofEpochSecond(59 + 30))).isTrue();    // 30초 늦어도 통과
        assertThat(Totp.verify(secret, "287082", Instant.ofEpochSecond(59 + 90))).isFalse();   // 1분 넘게 지나면 거부
    }

    @Test
    void 임시_비밀번호로_들어오면_설정을_마치기_전에는_다른_화면을_못_쓴다() throws Exception {
        String email = newRegistered("CS");
        TestBrowser b = new TestBrowser(port);
        assertThat(b.get("/api/admin/customers").statusCode()).isEqualTo(401);   // 로그인 전
        var r = b.post("/api/admin/login", login(email, TEMP, null));
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.body()).contains("SETUP");
        assertThat(r.headers().allValues("Set-Cookie").stream().filter(c -> c.startsWith("shop_admin_session=")).findFirst().orElseThrow())
                .contains("HttpOnly").contains("SameSite=Strict");
        assertThat(b.get("/api/admin/customers").statusCode()).isEqualTo(403);   // AD-73: 설정 전에는 막혀요

        String setup = b.get("/api/admin/setup").body();
        assertThat(setup).contains("otpauth://totp/").contains("보안 서약");
        String secret = otpSecretOf(email);
        assertThat(setup).contains(secret);
        assertThat(b.get("/api/admin/setup").body()).contains(secret);   // 다시 열어도 같은 비밀값 (앱에 등록한 것이 바뀌지 않게)

        String ok = Totp.codeAt(secret, Instant.now());
        // 임시 비밀번호를 그대로 쓰면 거부(AD-23), OTP가 틀리면 거부, 서약 안 하면 거부
        assertThat(b.post("/api/admin/setup", "{\"newPassword\":\"" + TEMP + "\",\"otp\":\"" + ok + "\",\"agreePledge\":true}").body()).contains("AD-23");
        assertThat(b.post("/api/admin/setup", "{\"newPassword\":\"" + NEW_PW + "\",\"otp\":\"000000\",\"agreePledge\":true}").body()).contains("OTP");
        assertThat(b.post("/api/admin/setup", "{\"newPassword\":\"" + NEW_PW + "\",\"otp\":\"" + ok + "\",\"agreePledge\":false}").body()).contains("서약");
        assertThat(b.post("/api/admin/setup", "{\"newPassword\":\"" + NEW_PW + "\",\"otp\":\"" + ok + "\",\"agreePledge\":true}").statusCode()).isEqualTo(204);

        assertThat(jdbc.queryForObject("SELECT status FROM admin WHERE login_email = ?", String.class, email)).isEqualTo("ADMIN_STATUS.ACTIVE");
        assertThat(b.get("/api/admin/customers").statusCode()).isEqualTo(200);
        assertThat(b.get("/api/admin/setup").statusCode()).isEqualTo(403);   // 다 끝난 설정 화면은 닫혀요

        // 이제는 새 비밀번호 + OTP가 있어야 들어와요
        TestBrowser again = new TestBrowser(port);
        assertThat(again.post("/api/admin/login", login(email, NEW_PW, null)).statusCode()).isEqualTo(400);
        // OTP 재사용 방지(V32): 설정 때 쓴 코드는 다시 못 써요(실패로 셈) → 다음 30초 칸 코드로 들어와요
        assertThat(again.post("/api/admin/login", login(email, NEW_PW, ok)).statusCode()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT fail_count FROM admin WHERE login_email = ?", Integer.class, email)).isEqualTo(2);
        var in = again.post("/api/admin/login", login(email, NEW_PW, Totp.codeAt(secret, Instant.now().plusSeconds(30))));
        assertThat(in.statusCode()).isEqualTo(200);
        assertThat(in.body()).contains("DONE");
        assertThat(again.post("/api/admin/logout", "{}").statusCode()).isEqualTo(204);
        assertThat(again.get("/api/admin/me").statusCode()).isEqualTo(401);
    }

    @Test
    void 비밀번호나_OTP를_5번_틀리면_잠기고_잠긴_동안은_맞는_OTP도_안_된다() throws Exception {
        TestBrowser b = activeAdmin("CS");
        String email = jdbc.queryForObject("""
                SELECT a.login_email FROM admin_session s JOIN admin a USING (admin_id) ORDER BY s.admin_session_id DESC LIMIT 1""", String.class);
        TestBrowser x = new TestBrowser(port);
        // 횟수·잠김을 따로 알려 주지 않고 언제나 같은 말이에요 (보안 점검 V3: 있는 이메일을 골라낼 수 없게)
        String nobody = x.post("/api/admin/login", login("nobody-" + System.nanoTime() + "@example.com", NEW_PW, "000000")).body();
        for (int i = 1; i <= 5; i++) {
            String body = x.post("/api/admin/login", login(email, NEW_PW, "000000")).body();
            assertThat(body).contains("틀렸어요").doesNotContain("/5)").isEqualTo(nobody);
        }
        assertThat(jdbc.queryForObject("SELECT status FROM admin WHERE login_email = ?", String.class, email)).isEqualTo("ADMIN_STATUS.LOCKED");
        // 맞는 OTP도 이제 안 되고, 맞았다는 것도 알려 주지 않아요 (잠근 뒤에 계속 맞혀 볼 수 없게)
        var locked = x.post("/api/admin/login", login(email, NEW_PW, Totp.codeAt(otpSecretOf(email), Instant.now())));
        assertThat(locked.statusCode()).isEqualTo(400);
        assertThat(locked.body()).isEqualTo(nobody);
        long id = jdbc.queryForObject("SELECT admin_id FROM admin WHERE login_email = ?", Long.class, email);
        assertThatThrownBy(() -> admins.reissueTempPassword(id, id, TEMP, "본인")).hasMessageContaining("AD-18");
        admins.reissueTempPassword(superAdmin(), id, TEMP, "잠금 해제 + OTP 재등록");
        assertThat(b.get("/api/admin/me").statusCode()).isEqualTo(401);   // 초기화하면 기존 세션은 강제 종료
        assertThat(x.post("/api/admin/login", login(email, TEMP, null)).body()).contains("SETUP");
    }

    @Test
    void 개인정보는_사유와_10분_안_OTP가_있어야_보이고_열람마다_기록이_남는다() throws Exception {
        long memberId = member();
        TestBrowser b = activeAdmin("CS");
        String email = jdbc.queryForObject("""
                SELECT a.login_email FROM admin_session s JOIN admin a USING (admin_id) ORDER BY s.admin_session_id DESC LIMIT 1""", String.class);

        // 목록은 가린 값만 (이메일 전체로 찾기)
        var list = b.get("/api/admin/customers?q=" + jdbc.queryForObject(
                "SELECT login_id FROM login_method WHERE member_id = ?", String.class, memberId).replace("pv", "nothing"));
        assertThat(list.statusCode()).isEqualTo(400);   // 아이디 일부 같은 글자로는 못 찾아요
        String found = b.get("/api/admin/customers?q=%23" + memberId).body();
        assertThat(found).contains("박*람").contains("010-****-5555").doesNotContain("박열람").doesNotContain("0444");

        String path = "/api/admin/customers/" + memberId + "/privacy";
        long before = jdbc.queryForObject("SELECT COUNT(*) FROM privacy_access_log WHERE target_customer_id = ?", Long.class, memberId);
        assertThat(b.post(path, "{\"reasonType\":\"\"}").body()).contains("사유");
        assertThat(b.post(path, "{\"reasonType\":\"ETC\"}").body()).contains("AD-47");
        var view = b.post(path, "{\"reasonType\":\"INQUIRY\"}");   // 방금 설정하며 OTP를 넣어서 10분 안
        assertThat(view.statusCode()).isEqualTo(200);
        assertThat(view.body()).contains("박열람").contains("010-0444-5555").contains("1990-03-15");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM privacy_access_log WHERE target_customer_id = ?", Long.class, memberId))
                .isEqualTo(before + 1);
        assertThat(jdbc.queryForObject("""
                SELECT CONCAT(target_type, '|', access_reason_type, '|', accessed_fields_text) FROM privacy_access_log
                 WHERE target_customer_id = ? ORDER BY privacy_access_id DESC LIMIT 1""", String.class, memberId))
                .isEqualTo("PRIVACY_TARGET_TYPE.CUSTOMER_PRIVACY|ACCESS_REASON_TYPE.INQUIRY|이름, 생년월일, 휴대폰 번호, 이메일");

        // 11분 전에 OTP를 넣었다면 다시 물어봐요
        jdbc.update("""
                UPDATE admin_session SET mfa_verified_at = NOW(3) - INTERVAL 11 MINUTE
                 WHERE admin_id = (SELECT admin_id FROM admin WHERE login_email = ?) AND status = 'ADMIN_SESSION_STATUS.ACTIVE'""", email);
        assertThat(b.post(path, "{\"reasonType\":\"REFUND\"}").body()).contains("OTP_REQUIRED");
        assertThat(b.post(path, "{\"reasonType\":\"REFUND\",\"otp\":\"" + Totp.codeAt(otpSecretOf(email), Instant.now().plusSeconds(30)) + "\"}").statusCode())
                .isEqualTo(200);

        // 허용 IP가 아닌 세션은 막혀요 (AD-48)
        jdbc.update("""
                UPDATE admin_session SET is_allowed_ip = 0
                 WHERE admin_id = (SELECT admin_id FROM admin WHERE login_email = ?) AND status = 'ADMIN_SESSION_STATUS.ACTIVE'""", email);
        assertThat(b.post(path, "{\"reasonType\":\"INQUIRY\"}").body()).contains("AD-48");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM privacy_access_log WHERE target_customer_id = ?", Long.class, memberId))
                .isEqualTo(before + 2);

        // 열람 기록은 최고 관리자만
        assertThat(b.get("/api/admin/privacy-logs").body()).contains("최고 관리자만");
    }

    @Test
    void 고객_화면은_최고_관리자와_고객센터만_쓴다() throws Exception {
        TestBrowser warehouse = activeAdmin("WAREHOUSE");
        var r = warehouse.get("/api/admin/customers");
        assertThat(r.statusCode()).isEqualTo(400);
        assertThat(r.body()).contains("고객센터");
        TestBrowser sup = activeAdmin("CS");
        assertThat(sup.get("/api/admin/customers").statusCode()).isEqualTo(200);
        // 회원 로그인 쿠키로는 관리자 화면을 못 써요
        TestBrowser customer = new TestBrowser(port);
        assertThat(customer.get("/api/admin/customers").statusCode()).isEqualTo(401);
    }

    @Test
    void 잠긴_관리자는_30분_뒤_저절로_풀리고_하루_3번째_잠금부터는_최고_관리자만_푼다() throws Exception {
        activeAdmin("CS");
        String email = jdbc.queryForObject("""
                SELECT a.login_email FROM admin_session s JOIN admin a USING (admin_id) ORDER BY s.admin_session_id DESC LIMIT 1""", String.class);
        long id = jdbc.queryForObject("SELECT admin_id FROM admin WHERE login_email = ?", Long.class, email);
        long sup = superAdmin();
        String supEmail = jdbc.queryForObject("SELECT login_email FROM admin WHERE admin_id = ?", String.class, sup);
        var superActive = new com.fashionshop.admin.AdminSessionService.ActiveAdmin(sup, 0, "SUPER", true, false, true, true);
        TestBrowser x = new TestBrowser(port);
        String wrong = login(email, "wrongPassword000", "000000");
        java.util.function.Supplier<String> status = () -> jdbc.queryForObject("SELECT status FROM admin WHERE admin_id = ?", String.class, id);
        java.util.function.Supplier<com.fashionshop.admin.AdminStaffService.StaffRow> row = () ->
                staff.list(superActive).stream().filter(r -> r.adminId() == id).findFirst().orElseThrow();

        // 1번째 잠금: 본인 + 최고 관리자에게 메일, 30분 전에는 맞는 OTP도 안 돼요
        for (int i = 0; i < 5; i++) x.post("/api/admin/login", wrong);
        assertThat(status.get()).isEqualTo("ADMIN_STATUS.LOCKED");
        assertThat(mail.lastNotice(email)).contains("관리자 계정 잠김").contains("1번째 잠금").contains("30분 뒤 자동으로 풀려요");
        assertThat(mail.lastNotice(supEmail)).contains("1번째 잠금");
        assertThat(x.post("/api/admin/login", login(email, NEW_PW, Totp.codeAt(otpSecretOf(email), Instant.now()))).statusCode()).isEqualTo(400);
        assertThat(sessions.autoUnlock(id)).isZero();   // 아직 30분 안 지남
        assertThat(row.get().autoUnlockAt()).isNotNull();

        Object target = org.springframework.test.util.AopTestUtils.getTargetObject(sessions);
        org.springframework.test.util.ReflectionTestUtils.setField(target, "lockMinutes", 0);   // 30분이 지났다고 쳐요
        try {
            // 1분 정기 작업이 풀어요 (감사 로그: 시스템 계정 + 사유)
            assertThat(sessions.autoUnlock(null)).isPositive();
            assertThat(status.get()).isEqualTo("ADMIN_STATUS.ACTIVE");
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM audit_log WHERE target_key_text = ? AND change_reason LIKE '자동 잠금 해제%'""", Long.class, "admin_id=" + id))
                    .isEqualTo(1);

            // 2번째 잠금: 로그인을 시도하는 순간에도 바로 풀리고 다시 0부터 세요
            for (int i = 0; i < 5; i++) x.post("/api/admin/login", wrong);
            assertThat(status.get()).isEqualTo("ADMIN_STATUS.LOCKED");
            x.post("/api/admin/login", wrong);
            assertThat(status.get()).isEqualTo("ADMIN_STATUS.ACTIVE");
            assertThat(jdbc.queryForObject("SELECT fail_count FROM admin WHERE admin_id = ?", Integer.class, id)).isEqualTo(1);

            // 3번째 잠금(24시간 안): 자동으로 안 풀리고 최고 관리자만
            for (int i = 0; i < 4; i++) x.post("/api/admin/login", wrong);
            assertThat(status.get()).isEqualTo("ADMIN_STATUS.LOCKED");
            assertThat(mail.lastNotice(email)).contains("3번째 잠금").contains("자동으로 풀리지 않아요");
            assertThat(sessions.autoUnlock(id)).isZero();
            x.post("/api/admin/login", wrong);
            assertThat(status.get()).isEqualTo("ADMIN_STATUS.LOCKED");
            assertThat(row.get().autoUnlockAt()).isNull();
            staff.unlock(superActive, id, "본인 확인 뒤 해제", null);
            assertThat(status.get()).isEqualTo("ADMIN_STATUS.ACTIVE");
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(target, "lockMinutes", com.fashionshop.admin.AdminSessionService.LOCK_MINUTES);
        }
    }

    @Test
    void 정지된_관리자는_틀려도_잠금이_되지_않는다_자동_해제로_다시_사용이_되지_않게() throws Exception {
        activeAdmin("CS");
        String email = jdbc.queryForObject("""
                SELECT a.login_email FROM admin_session s JOIN admin a USING (admin_id) ORDER BY s.admin_session_id DESC LIMIT 1""", String.class);
        long sup = superAdmin();
        new org.springframework.transaction.support.TransactionTemplate(txManager).executeWithoutResult(s -> {
            jdbcClient.sql("SET @admin_id = " + sup).update();   // 감사 로그(T25)가 처리한 관리자를 요구해요
            jdbcClient.sql("UPDATE admin SET status = 'ADMIN_STATUS.SUSPENDED', suspend_reason = '테스트' WHERE login_email = ?").param(email).update();
        });
        TestBrowser x = new TestBrowser(port);
        for (int i = 0; i < 6; i++) x.post("/api/admin/login", login(email, "wrongPassword000", "000000"));
        assertThat(jdbc.queryForObject("SELECT status FROM admin WHERE login_email = ?", String.class, email)).isEqualTo("ADMIN_STATUS.SUSPENDED");
    }
}
