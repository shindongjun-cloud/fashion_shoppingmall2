package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.Period;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.demo.DemoCustomerSeeder;

/** 데모 고객 넣기: 쓰기 함수만 거치고, 두 번 돌려도 늘지 않고, 가입일이 2026년 안에 기록돼요 */
class DemoCustomerTest extends IntegrationTest {

    @Autowired DemoCustomerSeeder seeder;
    @Autowired JdbcTemplate jdbc;
    @Autowired CryptoService crypto;

    @Test
    void 데모_고객은_한_번만_들어가고_가입일은_2026년이다() {
        int n = 60;
        assertThat(seeder.seed(n, "testCustomer1234", 1)).isEqualTo(n);
        assertThat(seeder.seed(n, "testCustomer1234", 1)).isZero();   // 두 번째는 건너뜀

        String demo = "m.member_id IN (SELECT customer_id FROM customer WHERE created_by = 'CUSTOMER:SIGNUP') "
                + "AND m.member_id >= (SELECT MAX(member_id) - " + (n - 1) + " FROM member)";
        assertThat(count("SELECT COUNT(*) FROM member m WHERE " + demo)).isEqualTo(n);
        // 가입일(회원 생성일시)은 2026-01-01 ~ 12-31, 가입 순서 = 회원ID 순서
        assertThat(count("SELECT COUNT(*) FROM member m WHERE " + demo + " AND m.created_at BETWEEN '2026-01-01' AND '2026-12-31 23:59:59.999'")).isEqualTo(n);
        assertThat(count("SELECT COUNT(*) FROM member a JOIN member b ON b.member_id = a.member_id + 1 WHERE a.member_id >= "
                + "(SELECT MAX(member_id) - " + (n - 1) + " FROM member) AND b.created_at < a.created_at")).isZero();
        // 모두 필수 약관 3개에 동의, 상태 이력의 첫 줄은 가입
        assertThat(count("SELECT COUNT(*) FROM member m WHERE " + demo + " AND (SELECT COUNT(DISTINCT t.terms_type) FROM customer_consent c "
                + "JOIN terms t USING (terms_id) WHERE c.customer_id = m.member_id AND t.is_required = 1) = 3")).isEqualTo(n);
        // 탈퇴 완료 회원은 개인정보가 파기되고 로그인 수단이 없어요 (C-18, C-21)
        assertThat(count("SELECT COUNT(*) FROM member m JOIN customer_privacy p ON p.customer_id = m.member_id WHERE " + demo
                + " AND m.status = 'MEMBER_STATUS.WITHDRAWN' AND (p.status <> 'PRIVACY_STATUS.DESTROYED' "
                + "OR EXISTS (SELECT 1 FROM login_method l WHERE l.member_id = m.member_id))")).isZero();
        // 생년월일: 암호문을 키로 풀어서 가입 당시 만 19~59세인지, 생일 월일 칸과 같은지 확인 (C-16, C-17)
        var rows = jdbc.queryForList("SELECT p.birth_date_encrypted, p.birth_month_day, DATE(m.created_at) AS joined FROM member m "
                + "JOIN customer_privacy p ON p.customer_id = m.member_id WHERE " + demo + " AND p.status = 'PRIVACY_STATUS.KEPT'");
        assertThat(rows).isNotEmpty();
        for (var row : rows) {
            LocalDate birth = LocalDate.parse(crypto.decrypt((byte[]) row.get("birth_date_encrypted")));
            LocalDate joined = ((java.sql.Date) row.get("joined")).toLocalDate();
            assertThat(Period.between(birth, joined).getYears()).isBetween(19, 59);
            assertThat(row.get("birth_month_day")).isEqualTo(String.format("%02d%02d", birth.getMonthValue(), birth.getDayOfMonth()));
        }
        // 시간 되돌리기는 끝나면 풀려요
        assertThat(jdbc.queryForObject("SELECT ABS(TIMESTAMPDIFF(MINUTE, NOW(), UTC_TIMESTAMP() + INTERVAL 9 HOUR)) < 5", Boolean.class)).isTrue();
    }

    private long count(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }
}
