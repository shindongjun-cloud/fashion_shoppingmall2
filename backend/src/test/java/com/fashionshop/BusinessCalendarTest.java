package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.order.BusinessCalendarService;

/** 영업일 달력: 다음 해 자동 준비(O-126), 휴일 지정 뒤 순번 다시 매김 */
class BusinessCalendarTest extends IntegrationTest {

    @Autowired BusinessCalendarService calendar;
    @Autowired JdbcTemplate jdbc;
    @Autowired com.fashionshop.admin.AdminAccountService admins;
    @Autowired com.fashionshop.common.db.DbSession dbSession;
    @Autowired org.springframework.transaction.support.TransactionTemplate tx;

    long sys;

    @org.junit.jupiter.api.BeforeEach
    void 시스템_계정() {
        sys = admins.systemAdminId();
    }

    @AfterEach
    void 지운다() {
        tx.executeWithoutResult(s -> {
            dbSession.set(com.fashionshop.common.db.DbSession.ADMIN_ID, sys);
            dbSession.set(com.fashionshop.common.db.DbSession.AUDIT_REASON, "테스트 정리");
            jdbc.update("DELETE FROM business_calendar WHERE calendar_date >= '2028-01-01'");
        });
    }

    private int seq(String d) {
        return jdbc.queryForObject("SELECT legal_business_day_seq FROM business_calendar WHERE calendar_date = ?", Integer.class, d);
    }

    @Test
    void 십일월_전에는_만들지_않고_십일월부터_다음_해를_예정으로_만든다() {
        assertThat(calendar.prepareNextYearIfDue(LocalDate.of(2027, 10, 31), sys, "test")).isZero();
        assertThat(calendar.hasYear(2028)).isFalse();

        assertThat(calendar.prepareNextYearIfDue(LocalDate.of(2027, 11, 1), sys, "test")).isEqualTo(366);   // 2028년은 윤년
        assertThat(calendar.hasYear(2028)).isTrue();
        assertThat(calendar.prepareNextYearIfDue(LocalDate.of(2027, 11, 2), sys, "test")).isZero();       // 두 번째는 그대로

        // 2027-12-31(금, 영업일) 다음 첫 영업일은 2028-01-03(월). 1/1 신정(토)·1/2(일)은 앞 순번과 같아요
        int last = seq("2027-12-31");
        assertThat(seq("2028-01-01")).isEqualTo(last);
        assertThat(seq("2028-01-02")).isEqualTo(last);
        assertThat(seq("2028-01-03")).isEqualTo(last + 1);
        assertThat(jdbc.queryForObject("SELECT holiday_type FROM business_calendar WHERE calendar_date = '2028-03-01'", String.class))
                .isEqualTo("HOLIDAY_TYPE.PUBLIC");   // 삼일절(수)
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_calendar WHERE calendar_date >= '2028-01-01' AND status <> 'CALENDAR_STATUS.PLANNED'", Long.class)).isZero();
        // 순번 = 그날까지 영업일 수 누적 (전체 검산)
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM (SELECT calendar_date, legal_business_day_seq s,
                       SUM(is_legal_business_day) OVER (ORDER BY calendar_date) c FROM business_calendar) x WHERE s <> c""", Long.class)).isZero();
    }

    @Test
    void 음력_공휴일을_넣으면_그날부터_순번을_다시_매기고_회사_휴무는_법정_영업일로_남는다() {
        calendar.prepareYear(2028, sys, "test");
        int before = seq("2028-01-27");   // 목
        calendar.setDay(LocalDate.of(2028, 1, 26), "PUBLIC", "설날 연휴", "정부 발표 반영", true, sys, "test");   // 수
        assertThat(seq("2028-01-26")).isEqualTo(seq("2028-01-25"));
        assertThat(seq("2028-01-27")).isEqualTo(before - 1);
        assertThat(seq("2028-12-29")).isEqualTo(seq("2028-12-28") + 1);

        calendar.setDay(LocalDate.of(2028, 2, 2), "COMPANY", "창립기념일", "회사 휴무", false, sys, "test");
        var r = jdbc.queryForMap("SELECT is_legal_business_day l, is_shipping_day s, is_courier_pickup_day c FROM business_calendar WHERE calendar_date = '2028-02-02'");
        assertThat(r.get("l")).isEqualTo(true);    // 회사 휴무도 법정 영업일(O-123)
        assertThat(r.get("s")).isEqualTo(false);   // 출고는 안 해요
        assertThat(r.get("c")).isEqualTo(true);

        calendar.setDay(LocalDate.of(2028, 1, 26), "NONE", null, "잘못 넣음", false, sys, "test");   // 되돌리면 순번도 되돌아가요
        assertThat(seq("2028-01-27")).isEqualTo(before);

        assertThatThrownBy(() -> calendar.setDay(LocalDate.of(2028, 1, 29), "PUBLIC", "x", "사유", false, sys, "test"))
                .isInstanceOf(BusinessRuleException.class);   // 토요일
        assertThatThrownBy(() -> calendar.setDay(LocalDate.of(2028, 1, 31), "PUBLIC", "x", " ", false, sys, "test"))
                .isInstanceOf(BusinessRuleException.class);   // 사유 없음
        assertThat(calendar.confirmYear(2028, sys, "test")).isGreaterThan(300);
    }
}
