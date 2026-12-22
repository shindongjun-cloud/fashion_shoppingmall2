package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

import com.fashionshop.admin.AdminAccountService;
import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.demo.DemoDataRunner;

/** 뼈대 확인: DB 만들기 → API → 세션 변수 → 트리거 → 데모 관리자 */
class SkeletonTest extends IntegrationTest {

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired com.fashionshop.demo.DemoProductSeeder productSeeder;
    @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbcClient;
    @Autowired TransactionTemplate tx;
    @Autowired DbSession dbSession;
    @Autowired CryptoService crypto;
    @Autowired AdminAccountService admins;
    @Value("${shop.demo.admin-password}") String demoPassword;

    @Test
    void flyway가_테이블_96개와_트리거_147개를_만든다() throws Exception {
        assertThat(count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='shop' AND table_name <> 'flyway_schema_history'")).isEqualTo(96);   // 축소 설계 94 + 휴대폰 인증(V35) + 에이전트 요청 기록(V39)
        // 트리거는 앱 계정(shop_app)에게 안 보여요(권한 분리). 그래서 만든 계정(shop_owner)으로 세어요
        try (var c = java.sql.DriverManager.getConnection(MYSQL.getJdbcUrl(), "shop_owner", "owner-test-pw");
             var rs = c.createStatement().executeQuery("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema='shop'")) {
            rs.next();
            assertThat(rs.getLong(1)).isEqualTo(147);   // V14 143개 + V37 할인 행사 T20 4개
        }
        assertThat(count("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema='shop'")).isZero();
        assertThat(count("SELECT COUNT(*) FROM information_schema.referential_constraints WHERE constraint_schema='shop'")).isEqualTo(405);   // + V39 요청 기록 → 에이전트 1개
        assertThat(count("SELECT COUNT(*) FROM admin_role WHERE is_system_role = 1")).isEqualTo(6);
    }

    @Test
    void 공통_코드_API가_DB_값을_돌려준다() {
        RestClient api = RestClient.create("http://localhost:" + port);
        List<Map<String, Object>> codes = api.get().uri("/api/common-codes?group=ORDER_STATUS").retrieve()
                .body(new ParameterizedTypeReference<>() {});
        assertThat(codes).extracting(c -> c.get("codeId"))
                .containsExactly("ORDER_STATUS.PENDING", "ORDER_STATUS.PAID", "ORDER_STATUS.CANCELED", "ORDER_STATUS.EXPIRED");

        HttpStatusCode missing = api.get().uri("/api/common-codes?group=NOPE").exchange((req, res) -> res.getStatusCode());
        assertThat(missing.value()).isEqualTo(404);
        HttpStatusCode closed = api.get().uri("/api/anything").exchange((req, res) -> res.getStatusCode());
        assertThat(closed.value()).isEqualTo(403);   // 아직 열지 않은 주소는 막혀 있어요
    }

    @Test
    void 세션_변수는_트랜잭션이_끝나면_비워진다() {
        Long inside = tx.execute(s -> {
            dbSession.set(DbSession.ADMIN_ID, 1L);
            return jdbc.queryForObject("SELECT @admin_id", Long.class);
        });
        assertThat(inside).isEqualTo(1L);
        // 연결이 1개라서 같은 연결에서 다시 읽어요
        assertThat(jdbc.queryForObject("SELECT @admin_id", Long.class)).isNull();

        // 롤백돼도 비워져요
        tx.execute(s -> {
            dbSession.set(DbSession.ADMIN_ID, 1L);
            s.setRollbackOnly();
            return null;
        });
        assertThat(jdbc.queryForObject("SELECT @admin_id", Long.class)).isNull();
    }

    @Test
    void 세션_변수는_트랜잭션_밖이나_모르는_이름이면_거부된다() {
        assertThatThrownBy(() -> dbSession.set(DbSession.ADMIN_ID, 1L)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> tx.execute(s -> { dbSession.set("trg_t16_allow", 1); return null; }))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 처리_관리자_없이_감사_대상을_고치면_트리거가_막는다() {
        assertThatThrownBy(() -> tx.execute(s -> jdbc.update("UPDATE admin_role SET role_name = '변경' WHERE role_code = 'CS'")))
                .hasMessageContaining("T25");
    }

    @Test
    void 앱_계정은_테이블을_지우거나_만들_수_없다() {
        assertThatThrownBy(() -> jdbc.execute("DROP TABLE review")).rootCause().hasMessageContaining("denied");
        assertThatThrownBy(() -> jdbc.execute("CREATE TABLE x (id INT)")).rootCause().hasMessageContaining("denied");
    }

    @Test
    void 암호화는_되돌릴_수_있고_검색값은_항상_같다() {
        byte[] a = crypto.encrypt("010-1234-5678");
        byte[] b = crypto.encrypt("010-1234-5678");
        assertThat(a).isNotEqualTo(b);   // 같은 값도 암호문은 매번 달라요
        assertThat(crypto.decrypt(a)).isEqualTo("010-1234-5678");
        assertThat(crypto.hash("010-1234-5678")).hasSize(64).isEqualTo(crypto.hash("010-1234-5678"));
    }

    @Test
    void 데모_관리자는_2명만_생기고_역할은_다른_최고_관리자만_줄_수_있다() {
        DemoDataRunner runner = new DemoDataRunner(admins, demoPassword, productSeeder, jdbcClient,
                new org.springframework.core.io.ClassPathResource("demo/없는-파일.json"),   // 상품 넣기는 DemoProductTest에서 따로 시험
                null, 0, "", passwordEncoder);   // 고객 넣기는 DemoCustomerTest에서 따로 시험
        runner.run(null);
        runner.run(null);   // 두 번 켜도 늘지 않아요
        // 다른 테스트(AdminAuthTest)가 만든 직원도 같은 DB에 있어서, 데모 두 계정만 셉니다
        assertThat(count("SELECT COUNT(*) FROM admin WHERE login_email IN ('admin1@example.com', 'admin2@example.com')")).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM admin a JOIN admin_role r ON r.role_id = a.role_id "
                + "WHERE r.role_code = 'SUPER' AND a.login_email IN ('admin1@example.com', 'admin2@example.com')")).isEqualTo(2);
        // 관리자1은 "첫 로그인 대기": 관리자2가 임시 비밀번호를 발급, OTP는 비어 있고 24시간 안에 만료 (AD-14, AD-73)
        assertThat(count("SELECT COUNT(*) FROM admin WHERE login_email = 'admin1@example.com' AND status = 'ADMIN_STATUS.REGISTERED' "
                + "AND otp_secret_encrypted IS NULL AND is_password_reset_required = 1 "
                + "AND temp_password_expires_at BETWEEN NOW(3) + INTERVAL 23 HOUR AND NOW(3) + INTERVAL 24 HOUR")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM admin WHERE login_email = 'admin2@example.com' AND status = 'ADMIN_STATUS.ACTIVE'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE target_table = 'AUDIT_TARGET_TABLE.ADMIN' "
                + "AND after_value_json->>'$.password_hash' = '***' AND target_key_text IN (SELECT CONCAT('admin_id=', admin_id) FROM admin WHERE login_email IN ('admin1@example.com', 'admin2@example.com'))")).isEqualTo(3);   // 만들기 2번 + 임시 비밀번호 1번 (비밀번호는 감사 로그에 가려져요)

        // 시스템 계정은 최고 관리자가 아니라서 역할을 줄 수 없어요 (T26)
        long system = admins.systemAdminId();
        assertThatThrownBy(() -> admins.createActiveStaff(system, "x@example.com", "x", null, "CS", demoPassword))
                .hasMessageContaining("T26");
        assertThatThrownBy(() -> admins.createActiveStaff(system, "y@example.com", "y", null, "CS", "short"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private long count(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }
}
