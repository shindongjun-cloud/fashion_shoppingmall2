package com.fashionshop.order;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 영업일 달력 (설계 03 표 10, O-123·O-124·O-126).
 * - 다음 해 달력은 12월 1일까지 있어야 해요(O-126). 11월 1일부터 매일 확인해서 없으면 "예정"으로 만들어요
 *   (주말 + 날짜가 고정된 양력 공휴일). 음력 공휴일(설·추석·부처님오신날)과 대체·임시공휴일은 정부 발표를 보고 관리자가 넣어요.
 * - 법정 영업일 순번 = 앞날 순번 + (법정 영업일이면 1). 휴일은 앞 영업일과 같은 순번이에요(V19와 같은 계산).
 *   휴일을 바꾸면 그날부터 끝까지 순번을 다시 매겨요. 주문에 이미 저장된 기한(출고 기한 등)은 바꾸지 않아요(설계: 변경 사유를 남김)
 * - 달력을 바꾸면 감사 로그가 남아요(T25). 그래서 처리 관리자ID가 필요해요(자동 작업은 시스템 계정)
 */
@Service
public class BusinessCalendarService {

    /** 날짜가 매년 같은 양력 법정 공휴일 (관공서의 공휴일에 관한 규정, 검증 필요) */
    static final Map<String, String> FIXED = Map.of(
            "01-01", "신정", "03-01", "삼일절", "05-05", "어린이날", "06-06", "현충일",
            "08-15", "광복절", "10-03", "개천절", "10-09", "한글날", "12-25", "성탄절");

    static final Set<String> NOT_LEGAL = Set.of("HOLIDAY_TYPE.WEEKEND", "HOLIDAY_TYPE.PUBLIC", "HOLIDAY_TYPE.SUBSTITUTE", "HOLIDAY_TYPE.TEMPORARY");

    private final JdbcClient jdbc;
    private final DbSession dbSession;

    public BusinessCalendarService(JdbcClient jdbc, DbSession dbSession) {
        this.jdbc = jdbc;
        this.dbSession = dbSession;
    }

    /** 감사 로그(T25)가 읽는 처리 관리자·사유 */
    private void audit(long adminId, String reason) {
        dbSession.set(DbSession.ADMIN_ID, adminId);
        dbSession.set(DbSession.AUDIT_REASON, reason);
    }

    public record Day(LocalDate date, boolean legalBusinessDay, int seq, boolean shippingDay, boolean courierPickupDay,
                      String holidayType, String holidayName, String changeReason, String status) {
    }

    /** 그 해 달력이 365(366)일 모두 있는지 */
    public boolean hasYear(int year) {
        LocalDate from = LocalDate.of(year, 1, 1);
        long n = jdbc.sql("SELECT COUNT(*) FROM business_calendar WHERE calendar_date BETWEEN ? AND ?")
                .params(from, from.plusYears(1).minusDays(1)).query(Long.class).single();
        return n == from.lengthOfYear();
    }

    /** O-126: 오늘이 11월 1일 이후이고 다음 해 달력이 없으면 만들어요. 돌려준 값 = 만든 날 수 */
    @Transactional
    public int prepareNextYearIfDue(LocalDate today, long adminId, String by) {
        if (today.getMonthValue() < 11) return 0;
        return prepareYear(today.getYear() + 1, adminId, by);
    }

    /**
     * 그 해 달력의 빠진 날을 "예정"으로 채워요(이미 있는 날은 그대로). 앞 해 마지막 날까지 이어져 있어야 순번이 맞아요.
     * 돌려준 값 = 새로 넣은 날 수
     */
    @Transactional
    public int prepareYear(int year, long adminId, String by) {
        audit(adminId, year + "년 영업일 달력 준비(O-126)");
        LocalDate from = LocalDate.of(year, 1, 1), to = from.plusYears(1).minusDays(1);
        Integer prev = jdbc.sql("SELECT legal_business_day_seq FROM business_calendar WHERE calendar_date = ?")
                .param(from.minusDays(1)).query(Integer.class).optional().orElse(null);
        if (prev == null && jdbc.sql("SELECT COUNT(*) FROM business_calendar").query(Long.class).single() > 0)
            throw new BusinessRuleException(year - 1 + "년 마지막 날 달력이 없어서 " + year + "년 순번을 이어 매길 수 없어요");
        int added = 0;
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            String name = FIXED.get(String.format("%02d-%02d", d.getMonthValue(), d.getDayOfMonth()));
            boolean weekend = d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY;
            String type = name != null ? "HOLIDAY_TYPE.PUBLIC" : weekend ? "HOLIDAY_TYPE.WEEKEND" : "HOLIDAY_TYPE.NONE";
            boolean legal = "HOLIDAY_TYPE.NONE".equals(type);
            added += jdbc.sql("""
                    INSERT IGNORE INTO business_calendar (calendar_date, is_legal_business_day, legal_business_day_seq, is_shipping_day,
                           is_courier_pickup_day, holiday_type, holiday_name, change_reason, status, created_by, updated_by)
                    VALUES (?, ?, 0, ?, ?, ?, ?, '자동 생성(O-126): 음력·대체·임시공휴일은 정부 발표 뒤 관리자가 넣어요', 'CALENDAR_STATUS.PLANNED', ?, ?)""")
                    .params(d, legal, legal, legal, type, name != null ? name : weekend ? "주말" : null, by, by).update();
        }
        renumberFrom(from, by);
        return added;
    }

    /**
     * 휴일 지정·해제 (관리자). type = NONE(평일로 되돌림)·PUBLIC·SUBSTITUTE·TEMPORARY·COMPANY·COURIER. 사유 필수.
     * 회사 휴무면 출고 안 함, 택배 휴무면 집하 안 함. 회사·택배 휴무는 법정 영업일이에요(O-123). 주말은 바꿀 수 없어요(O-124)
     */
    @Transactional
    public void setDay(LocalDate date, String type, String name, String reason, boolean confirmed, long adminId, String by) {
        if (reason == null || reason.isBlank()) throw new BusinessRuleException("달력 변경 사유를 적어 주세요");
        audit(adminId, reason.strip());
        String t = "HOLIDAY_TYPE." + type;
        if (!List.of("NONE", "PUBLIC", "SUBSTITUTE", "TEMPORARY", "COMPANY", "COURIER").contains(type))
            throw new BusinessRuleException("휴일 구분을 골라 주세요");
        if (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY)
            throw new BusinessRuleException("주말은 바꿀 수 없어요");
        if (!"NONE".equals(type) && (name == null || name.isBlank())) throw new BusinessRuleException("휴일 이름을 적어 주세요");
        boolean legal = !NOT_LEGAL.contains(t);
        int n = jdbc.sql("""
                UPDATE business_calendar SET is_legal_business_day = ?, is_shipping_day = ?, is_courier_pickup_day = ?, holiday_type = ?,
                       holiday_name = ?, change_reason = ?, status = ?, updated_by = ?
                 WHERE calendar_date = ?""")
                .params(legal, legal && !"COMPANY".equals(type), legal && !"COURIER".equals(type), t,
                        "NONE".equals(type) ? null : name.strip(), reason.strip(),
                        confirmed ? "CALENDAR_STATUS.CONFIRMED" : "CALENDAR_STATUS.PLANNED", by, date).update();
        if (n == 0) throw new BusinessRuleException("달력에 없는 날짜예요. 먼저 그 해 달력을 만들어 주세요");
        renumberFrom(date, by);
    }

    /** 그 해 전체를 "확정"(정부 발표 반영 끝)으로 */
    @Transactional
    public int confirmYear(int year, long adminId, String by) {
        audit(adminId, year + "년 달력 확정");
        LocalDate from = LocalDate.of(year, 1, 1);
        return jdbc.sql("UPDATE business_calendar SET status = 'CALENDAR_STATUS.CONFIRMED', updated_by = ? WHERE calendar_date BETWEEN ? AND ? AND status <> 'CALENDAR_STATUS.CONFIRMED'")
                .params(by, from, from.plusYears(1).minusDays(1)).update();
    }

    public List<Day> month(int year, int month) {
        LocalDate from = LocalDate.of(year, month, 1);
        return jdbc.sql("""
                SELECT calendar_date, is_legal_business_day, legal_business_day_seq, is_shipping_day, is_courier_pickup_day,
                       holiday_type, holiday_name, change_reason, status
                  FROM business_calendar WHERE calendar_date BETWEEN ? AND ? ORDER BY calendar_date""")
                .params(from, from.plusMonths(1).minusDays(1))
                .query((rs, i) -> new Day(rs.getDate(1).toLocalDate(), rs.getBoolean(2), rs.getInt(3), rs.getBoolean(4), rs.getBoolean(5),
                        rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9))).list();
    }

    /** 그날부터 끝까지 순번을 다시 매겨요. 순번이 그대로인 날은 고치지 않아요 */
    private void renumberFrom(LocalDate from, String by) {
        int seq = jdbc.sql("SELECT legal_business_day_seq FROM business_calendar WHERE calendar_date < ? ORDER BY calendar_date DESC LIMIT 1")
                .param(from).query(Integer.class).optional().orElse(0);
        var rows = jdbc.sql("SELECT calendar_date, is_legal_business_day, legal_business_day_seq FROM business_calendar WHERE calendar_date >= ? ORDER BY calendar_date")
                .param(from).query((rs, i) -> new Object[] { rs.getDate(1).toLocalDate(), rs.getBoolean(2), rs.getInt(3) }).list();
        for (Object[] r : rows) {
            if ((Boolean) r[1]) seq++;
            if ((Integer) r[2] != seq)
                jdbc.sql("UPDATE business_calendar SET legal_business_day_seq = ?, updated_by = ? WHERE calendar_date = ?").params(seq, by, r[0]).update();
        }
    }
}
