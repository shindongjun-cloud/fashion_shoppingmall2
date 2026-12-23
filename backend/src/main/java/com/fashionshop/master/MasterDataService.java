package com.fashionshop.master;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminAllowedIps;
import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.order.BusinessCalendarService;

/**
 * 기준 정보 관리 (최고 관리자만, 관리자 계정 화면의 "기준 정보" 탭). 2026-12-23
 * - 영업일 달력: 휴일 지정·해제, 해 확정, 다음 해 만들기 (O-123~126)
 * - 공통 코드: 운영 코드 그룹만 추가·수정·중지. 시스템 코드(트리거가 읽는 그룹)는 보기만 (X-13, X-40)
 * - 약관: 새 버전 작성 → 확정. 확정 뒤에는 못 고쳐요(C-60 트리거)
 * - 사업자 정보·배송비 정책(+배송 구역): 새 버전 작성 → 사용. 사용 뒤에는 못 고쳐요(O-121, T12)
 * 바꿀 때마다 사유를 받아 감사 로그(T25)에 남겨요
 */
@Service
public class MasterDataService {

    private final JdbcClient jdbc;
    private final DbSession dbSession;
    private final BusinessCalendarService calendar;

    public MasterDataService(JdbcClient jdbc, DbSession dbSession, BusinessCalendarService calendar) {
        this.jdbc = jdbc;
        this.dbSession = dbSession;
        this.calendar = calendar;
    }

    private String begin(ActiveAdmin admin, String reason) {
        if (admin == null || !admin.superAdmin()) throw new BusinessRuleException("기준 정보는 최고 관리자만 바꿀 수 있어요");
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) throw new BusinessRuleException("바꾸는 사유를 적어 주세요 (감사 로그에 남아요)");
        if (why.length() > 300) throw new BusinessRuleException("사유는 300자까지예요");
        dbSession.set(DbSession.ADMIN_ID, admin.adminId());
        dbSession.set(DbSession.AUDIT_REASON, why);
        return "ADMIN:" + admin.adminId();
    }

    private static void viewer(ActiveAdmin admin) {
        if (admin == null || !admin.superAdmin()) throw new BusinessRuleException("기준 정보는 최고 관리자만 볼 수 있어요");
    }

    private static String req(String v, String label, int max) {
        String s = v == null ? "" : v.strip();
        if (s.isEmpty()) throw new BusinessRuleException(label + "을(를) 적어 주세요");
        if (s.length() > max) throw new BusinessRuleException(label + "은(는) " + max + "자까지예요");
        return s;
    }

    private static String opt(String v, int max, String label) {
        String s = v == null ? "" : v.strip();
        if (s.length() > max) throw new BusinessRuleException(label + "은(는) " + max + "자까지예요");
        return s.isEmpty() ? null : s;
    }

    private static void future(LocalDateTime at, String what) {
        if (at == null) throw new BusinessRuleException(what + " 시작 일시를 골라 주세요");
        if (at.isBefore(LocalDateTime.now().minusMinutes(1))) throw new BusinessRuleException(what + " 시작은 지금 이후여야 해요 (지난 날로 소급하지 않아요)");
    }

    // ================================================================ 1. 영업일 달력

    public record CalendarMonth(int year, int month, boolean yearReady, long plannedInYear, List<BusinessCalendarService.Day> days) {
    }

    @Transactional(readOnly = true)
    public CalendarMonth calendarMonth(ActiveAdmin admin, int year, int month) {
        viewer(admin);
        if (month < 1 || month > 12 || year < 2026 || year > 2100) throw new BusinessRuleException("연·월을 확인해 주세요");
        LocalDate from = LocalDate.of(year, 1, 1);
        long planned = jdbc.sql("SELECT COUNT(*) FROM business_calendar WHERE calendar_date BETWEEN ? AND ? AND status = 'CALENDAR_STATUS.PLANNED'")
                .params(from, from.plusYears(1).minusDays(1)).query(Long.class).single();
        return new CalendarMonth(year, month, calendar.hasYear(year), planned, calendar.month(year, month));
    }

    @Transactional
    public void setDay(ActiveAdmin admin, LocalDate date, String type, String name, String reason, boolean confirmed) {
        String by = begin(admin, reason);
        calendar.setDay(date, type, name, reason, confirmed, admin.adminId(), by);
    }

    @Transactional
    public int confirmYear(ActiveAdmin admin, int year, String reason) {
        String by = begin(admin, reason);
        if (!calendar.hasYear(year)) throw new BusinessRuleException(year + "년 달력이 다 있지 않아요. 먼저 만들어 주세요");
        return calendar.confirmYear(year, admin.adminId(), by);
    }

    @Transactional
    public int prepareYear(ActiveAdmin admin, int year) {
        String by = begin(admin, year + "년 달력 만들기");
        return calendar.prepareYear(year, admin.adminId(), by);
    }

    // ================================================================ 2. 공통 코드

    public record CodeGroup(String id, String name, String domain, String manage, String settingType, String description, long codes) {
    }

    public record Code(String codeId, String value, String adminName, String customerName, String description, int order, String settingValue,
                       String status) {
    }

    @Transactional(readOnly = true)
    public List<CodeGroup> codeGroups(ActiveAdmin admin) {
        viewer(admin);
        return jdbc.sql("""
                SELECT g.code_group_id, g.code_group_name, g.domain_type, g.manage_type, g.setting_value_type, g.code_group_description,
                       (SELECT COUNT(*) FROM common_code c WHERE c.code_group_id = g.code_group_id)
                  FROM common_code_group g WHERE g.code_location_type = 'COMMON_CODE'
                 ORDER BY g.manage_type = 'SYSTEM', g.domain_type, g.display_order, g.code_group_id""")
                .query((rs, i) -> new CodeGroup(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getLong(7)))
                .list();
    }

    @Transactional(readOnly = true)
    public List<Code> codes(ActiveAdmin admin, String group) {
        viewer(admin);
        return jdbc.sql("""
                SELECT code_id, code_value, admin_code_name, customer_code_name, code_description, display_order, setting_value, status
                  FROM common_code WHERE code_group_id = ? ORDER BY display_order, code_value""")
                .param(group).query((rs, i) -> new Code(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getInt(6), rs.getString(7), rs.getString(8))).list();
    }

    private Map<String, Object> operationGroup(String group) {
        Map<String, Object> g = jdbc.sql("SELECT manage_type, setting_value_type FROM common_code_group WHERE code_group_id = ? AND code_location_type = 'COMMON_CODE'")
                .param(group).query().listOfRows().stream().findFirst().orElseThrow(() -> new BusinessRuleException("코드 그룹을 찾을 수 없어요"));
        if (!"OPERATION".equals(g.get("manage_type"))) throw new BusinessRuleException("시스템 코드는 화면에서 바꾸지 않아요(트리거·프로그램이 읽어요, X-13)");
        return g;
    }

    /** X-39 설정 값 형식, X-43 허용 IP = CIDR */
    private static String settingValue(String group, String type, String value) {
        String v = value == null ? "" : value.strip();
        switch (type) {
            case "NONE" -> {
                if (!v.isEmpty()) throw new BusinessRuleException("이 그룹은 설정 값을 쓰지 않아요");
                return null;
            }
            case "INTEGER" -> {
                if (!v.matches("-?[0-9]{1,9}")) throw new BusinessRuleException("설정 값은 정수예요");
                return v;
            }
            case "DECIMAL" -> {
                if (!v.matches("-?[0-9]{1,9}(\\.[0-9]{1,6})?")) throw new BusinessRuleException("설정 값은 숫자예요");
                return v;
            }
            default -> {
                if (v.isEmpty() || v.length() > 200) throw new BusinessRuleException("설정 값을 적어 주세요 (200자까지)");
                if ("ADMIN_ALLOWED_IP".equals(group) && !validCidr(v)) throw new BusinessRuleException("허용 IP는 CIDR 형식이에요 (예: 203.0.113.0/24, X-43)");
                return v;
            }
        }
    }

    static boolean validCidr(String cidr) {
        if (!cidr.matches("[0-9a-fA-F:.]+/[0-9]{1,3}")) return false;
        // 주소를 못 읽거나 비트 수가 넘치면 contains가 false예요 (자기 자신은 항상 들어가요)
        return AdminAllowedIps.contains(cidr, cidr.substring(0, cidr.indexOf('/')));
    }

    public record CodeForm(String value, String adminName, String customerName, String description, Integer order, String settingValue, String reason) {
    }

    /** 운영 코드 추가(value가 새 값) 또는 수정. 코드값(=ID)은 데이터가 가리키므로 바꾸지 않아요 */
    @Transactional
    public void saveCode(ActiveAdmin admin, String group, CodeForm f) {
        String by = begin(admin, f.reason());
        Map<String, Object> g = operationGroup(group);
        String value = req(f.value(), "코드값", 30).toUpperCase();
        if (!value.matches("[A-Z][A-Z0-9_]{0,29}")) throw new BusinessRuleException("코드값은 영어 대문자·숫자·밑줄이에요 (예: TOSS_BANK)");
        String name = req(f.adminName(), "관리자용 이름", 50);
        String customer = opt(f.customerName(), 50, "고객 표시 이름");
        String desc = opt(f.description(), 1000, "설명");
        int order = f.order() == null ? 0 : f.order();
        String setting = settingValue(group, (String) g.get("setting_value_type"), f.settingValue());
        // 적립금 사용 비율 상한(%): 1~100만 (100 = 비율 제한 없음, BN-101)
        if ("POINT_SETTING".equals(group) && "USE_MAX_RATE".equals(value) && (setting == null || Integer.parseInt(setting) < 1 || Integer.parseInt(setting) > 100))
            throw new BusinessRuleException("적립금 사용 비율은 1~100(%)이에요");
        boolean exists = jdbc.sql("SELECT COUNT(*) FROM common_code WHERE code_group_id = ? AND code_value = ?").params(group, value).query(Long.class).single() > 0;
        if (exists) {
            jdbc.sql("""
                    UPDATE common_code SET admin_code_name = ?, customer_code_name = ?, code_description = ?, display_order = ?, setting_value = ?, updated_by = ?
                     WHERE code_group_id = ? AND code_value = ?""")
                    .params(name, customer, desc, order, setting, by, group, value).update();
        } else {
            jdbc.sql("""
                    INSERT INTO common_code (code_id, code_group_id, code_value, admin_code_name, customer_code_name, code_description, display_order,
                                             setting_value, status, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?, ?)""")
                    .params(group + "." + value, group, value, name, customer, desc, order, setting, by, by).update();
        }
    }

    /** 사용 중지·다시 사용 (X-23: 중지된 코드는 새 데이터에 못 써요. 지난 데이터는 그대로) */
    @Transactional
    public void setCodeStatus(ActiveAdmin admin, String group, String value, boolean active, String reason) {
        String by = begin(admin, reason);
        operationGroup(group);
        if (!active) {
            long left = jdbc.sql("SELECT COUNT(*) FROM common_code WHERE code_group_id = ? AND status = 'ACTIVE' AND code_value <> ?").params(group, value).query(Long.class).single();
            if (left == 0 && !"ADMIN_ALLOWED_IP".equals(group)) throw new BusinessRuleException("그룹에 사용 중인 코드가 하나는 있어야 해요");
        }
        int n = jdbc.sql("UPDATE common_code SET status = ?, updated_by = ? WHERE code_group_id = ? AND code_value = ?")
                .params(active ? "ACTIVE" : "DISABLED", by, group, value).update();
        if (n == 0) throw new BusinessRuleException("코드를 찾을 수 없어요");
    }

    // ================================================================ 3. 약관

    public record TermsRow(long id, String type, String typeName, String version, String title, boolean required, LocalDateTime startAt, String status,
                           boolean current, int length) {
    }

    @Transactional(readOnly = true)
    public List<TermsRow> terms(ActiveAdmin admin) {
        viewer(admin);
        return jdbc.sql("""
                SELECT t.terms_id, SUBSTRING_INDEX(t.terms_type, '.', -1), cc.admin_code_name, t.terms_version, t.terms_title, t.is_required, t.start_at,
                       SUBSTRING_INDEX(t.status, '.', -1),
                       t.status = 'TERMS_STATUS.FINAL' AND t.start_at = (SELECT MAX(x.start_at) FROM terms x WHERE x.terms_type = t.terms_type
                                                                         AND x.status = 'TERMS_STATUS.FINAL' AND x.start_at <= NOW(3)),
                       CHAR_LENGTH(t.terms_content)
                  FROM terms t JOIN common_code cc ON cc.code_id = t.terms_type
                 ORDER BY cc.display_order, t.start_at DESC""")
                .query((rs, i) -> new TermsRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getBoolean(6),
                        rs.getTimestamp(7).toLocalDateTime(), rs.getString(8), rs.getBoolean(9), rs.getInt(10))).list();
    }

    public record TermsDoc(long id, String type, String version, String title, String content, boolean required, LocalDateTime startAt, String status) {
    }

    @Transactional(readOnly = true)
    public TermsDoc termsDoc(ActiveAdmin admin, long id) {
        viewer(admin);
        return jdbc.sql("""
                SELECT terms_id, SUBSTRING_INDEX(terms_type, '.', -1), terms_version, terms_title, terms_content, is_required, start_at,
                       SUBSTRING_INDEX(status, '.', -1) FROM terms WHERE terms_id = ?""")
                .param(id).query((rs, i) -> new TermsDoc(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getBoolean(6),
                        rs.getTimestamp(7).toLocalDateTime(), rs.getString(8))).optional()
                .orElseThrow(() -> new BusinessRuleException("약관을 찾을 수 없어요"));
    }

    public record TermsForm(String type, String version, String title, String content, Boolean required, LocalDateTime startAt, String reason) {
    }

    /** 새 버전 작성(id 없음) 또는 작성 중 버전 고치기. 돌려준 값 = 약관ID */
    @Transactional
    public long saveTerms(ActiveAdmin admin, Long id, TermsForm f) {
        String by = begin(admin, f.reason());
        String version = req(f.version(), "버전", 10);
        if (!version.matches("[0-9]{1,3}\\.[0-9]{1,3}")) throw new BusinessRuleException("버전은 1.3처럼 적어요");
        String title = req(f.title(), "제목", 200);
        String content = req(f.content(), "본문", 200_000);
        future(f.startAt(), "약관");
        boolean required = Boolean.TRUE.equals(f.required());
        if (id == null) {
            String type = req(f.type(), "약관 구분", 30);
            long ok = jdbc.sql("SELECT COUNT(*) FROM common_code WHERE code_id = ? AND status = 'ACTIVE'").param("TERMS_TYPE." + type).query(Long.class).single();
            if (ok == 0) throw new BusinessRuleException("약관 구분을 골라 주세요");
            String last = jdbc.sql("SELECT terms_version FROM terms WHERE terms_type = ? ORDER BY start_at DESC LIMIT 1").param("TERMS_TYPE." + type)
                    .query(String.class).optional().orElse(null);
            if (last != null && compareVersion(version, last) <= 0) throw new BusinessRuleException("버전은 마지막 버전(" + last + ")보다 커야 해요");
            jdbc.sql("""
                    INSERT INTO terms (terms_type, terms_version, terms_title, terms_content, is_required, start_at, status, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, 'TERMS_STATUS.DRAFT', ?, ?)""")
                    .params("TERMS_TYPE." + type, version, title, content, required, f.startAt(), by, by).update();
            return jdbc.sql("SELECT terms_id FROM terms WHERE terms_type = ? AND terms_version = ?").params("TERMS_TYPE." + type, version).query(Long.class).single();
        }
        draftTerms(id);
        jdbc.sql("UPDATE terms SET terms_version = ?, terms_title = ?, terms_content = ?, is_required = ?, start_at = ?, updated_by = ? WHERE terms_id = ?")
                .params(version, title, content, required, f.startAt(), by, id).update();
        return id;
    }

    static int compareVersion(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        int c = Integer.compare(Integer.parseInt(x[0]), Integer.parseInt(y[0]));
        return c != 0 ? c : Integer.compare(Integer.parseInt(x[1]), Integer.parseInt(y[1]));
    }

    private Map<String, Object> draftTerms(long id) {
        Map<String, Object> t = jdbc.sql("SELECT status, start_at FROM terms WHERE terms_id = ? FOR UPDATE").param(id).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("약관을 찾을 수 없어요"));
        if (!"TERMS_STATUS.DRAFT".equals(t.get("status"))) throw new BusinessRuleException("확정된 약관은 고칠 수 없어요. 새 버전을 만들어요 (C-60)");
        return t;
    }

    /** 확정: 시행 시작이 지나면 고객 화면·동의에 이 버전이 쓰여요 */
    @Transactional
    public void finalizeTerms(ActiveAdmin admin, long id, String reason) {
        String by = begin(admin, reason);
        Map<String, Object> t = draftTerms(id);
        future((LocalDateTime) t.get("start_at"), "약관");
        jdbc.sql("UPDATE terms SET status = 'TERMS_STATUS.FINAL', updated_by = ? WHERE terms_id = ?").params(by, id).update();
    }

    @Transactional
    public void deleteTermsDraft(ActiveAdmin admin, long id, String reason) {
        begin(admin, reason);
        draftTerms(id);
        jdbc.sql("DELETE FROM terms WHERE terms_id = ?").param(id).update();
    }

    // ================================================================ 4. 사업자 정보

    public record BusinessInfo(Long id, String companyName, String representativeName, String businessAddress, String complaintAddress, String mainPhone,
                               String mainEmail, String businessNo, String mailOrderReportNo, String reportAgencyName, String hostingProviderName,
                               String privacyOfficerName, String privacyOfficerContact, String escrowProviderName, String escrowConfirmNo,
                               LocalDateTime startAt, String status, boolean current, String reason) {
    }

    private static final String BIZ_COLS = """
            shop_business_info_id, company_name, representative_name, business_address, complaint_address, main_phone, main_email, business_no,
            mail_order_report_no, report_agency_name, hosting_provider_name, privacy_officer_name, privacy_officer_contact, escrow_provider_name,
            escrow_confirm_no, start_at, SUBSTRING_INDEX(status, '.', -1),
            status = 'VERSION_STATUS.ACTIVE' AND start_at = (SELECT MAX(x.start_at) FROM shop_business_info x WHERE x.status = 'VERSION_STATUS.ACTIVE' AND x.start_at <= NOW(3))""";

    @Transactional(readOnly = true)
    public List<BusinessInfo> businessInfos(ActiveAdmin admin) {
        viewer(admin);
        return jdbc.sql("SELECT " + BIZ_COLS + " FROM shop_business_info ORDER BY start_at DESC")
                .query((rs, i) -> new BusinessInfo(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
                        rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10), rs.getString(11), rs.getString(12), rs.getString(13),
                        rs.getString(14), rs.getString(15), rs.getTimestamp(16).toLocalDateTime(), rs.getString(17), rs.getBoolean(18), null)).list();
    }

    /** 새 버전(id 없음) 또는 작성 중 버전 고치기 */
    @Transactional
    public long saveBusinessInfo(ActiveAdmin admin, Long id, BusinessInfo f) {
        String by = begin(admin, f.reason());
        String bizNo = req(f.businessNo(), "사업자등록번호", 12);
        if (!bizNo.matches("[0-9]{3}-[0-9]{2}-[0-9]{5}")) throw new BusinessRuleException("사업자등록번호는 000-00-00000 모양이에요 (O-120)");
        String email = req(f.mainEmail(), "대표 이메일", 200);
        if (!email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) throw new BusinessRuleException("대표 이메일을 확인해 주세요");
        future(f.startAt(), "사업자 정보");
        Object[] vals = {req(f.companyName(), "상호", 100), req(f.representativeName(), "대표자 이름", 100), req(f.businessAddress(), "사업장 주소", 300),
                opt(f.complaintAddress(), 300, "불만 처리 주소"), req(f.mainPhone(), "대표 전화번호", 20), email, bizNo,
                req(f.mailOrderReportNo(), "통신판매업 신고번호", 50), opt(f.reportAgencyName(), 100, "신고 기관"), opt(f.hostingProviderName(), 100, "호스팅 제공자"),
                opt(f.privacyOfficerName(), 100, "개인정보 보호책임자"), opt(f.privacyOfficerContact(), 200, "보호책임자 연락처"),
                opt(f.escrowProviderName(), 100, "구매안전서비스 제공자"), opt(f.escrowConfirmNo(), 50, "구매안전서비스 확인 번호"), f.startAt()};
        if (id == null) {
            jdbc.sql("""
                    INSERT INTO shop_business_info (company_name, representative_name, business_address, complaint_address, main_phone, main_email, business_no,
                           mail_order_report_no, report_agency_name, hosting_provider_name, privacy_officer_name, privacy_officer_contact, escrow_provider_name,
                           escrow_confirm_no, start_at, status, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'VERSION_STATUS.DRAFT', ?, ?)""")
                    .params(concat(vals, by, by)).update();
            return jdbc.sql("SELECT shop_business_info_id FROM shop_business_info WHERE start_at = ?").param(f.startAt()).query(Long.class).single();
        }
        draftBiz(id);
        jdbc.sql("""
                UPDATE shop_business_info SET company_name = ?, representative_name = ?, business_address = ?, complaint_address = ?, main_phone = ?,
                       main_email = ?, business_no = ?, mail_order_report_no = ?, report_agency_name = ?, hosting_provider_name = ?, privacy_officer_name = ?,
                       privacy_officer_contact = ?, escrow_provider_name = ?, escrow_confirm_no = ?, start_at = ?, updated_by = ?
                 WHERE shop_business_info_id = ?""")
                .params(concat(vals, by, id)).update();
        return id;
    }

    private static Object[] concat(Object[] a, Object... b) {
        Object[] r = java.util.Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    private Map<String, Object> draftBiz(long id) {
        Map<String, Object> b = jdbc.sql("SELECT status, start_at FROM shop_business_info WHERE shop_business_info_id = ? FOR UPDATE").param(id).query().listOfRows()
                .stream().findFirst().orElseThrow(() -> new BusinessRuleException("사업자 정보를 찾을 수 없어요"));
        if (!"VERSION_STATUS.DRAFT".equals(b.get("status"))) throw new BusinessRuleException("사용 중인 버전은 고칠 수 없어요. 새 버전을 만들어요 (주문이 가리켜요)");
        return b;
    }

    @Transactional
    public void activateBusinessInfo(ActiveAdmin admin, long id, String reason) {
        String by = begin(admin, reason);
        future((LocalDateTime) draftBiz(id).get("start_at"), "사업자 정보");
        jdbc.sql("UPDATE shop_business_info SET status = 'VERSION_STATUS.ACTIVE', updated_by = ? WHERE shop_business_info_id = ?").params(by, id).update();
    }

    @Transactional
    public void deleteBusinessDraft(ActiveAdmin admin, long id, String reason) {
        begin(admin, reason);
        draftBiz(id);
        jdbc.sql("DELETE FROM shop_business_info WHERE shop_business_info_id = ?").param(id).update();
    }

    // ================================================================ 5. 배송비 정책 + 배송 구역

    public record Zone(int seq, String type, String typeName, String zipFrom, String zipTo, String name) {
    }

    public record FeePolicy(LocalDateTime startAt, long baseFee, long freeThreshold, long jejuFee, long remoteFee, long returnOneWayFee,
                            long exchangeRoundTripFee, long bounceBackFee, int sizeExchangeFreeCount, String changeReason, String status, boolean current,
                            List<Zone> zones) {
    }

    @Transactional(readOnly = true)
    public List<FeePolicy> feePolicies(ActiveAdmin admin) {
        viewer(admin);
        return jdbc.sql("""
                SELECT start_at, base_shipping_fee, free_shipping_threshold_amount, jeju_surcharge_fee, remote_surcharge_fee, return_one_way_fee,
                       exchange_round_trip_fee, bounce_back_fee, size_exchange_free_count, change_reason, SUBSTRING_INDEX(status, '.', -1),
                       status = 'VERSION_STATUS.ACTIVE' AND start_at = (SELECT MAX(x.start_at) FROM shipping_fee_policy x WHERE x.status = 'VERSION_STATUS.ACTIVE' AND x.start_at <= NOW(3))
                  FROM shipping_fee_policy ORDER BY start_at DESC""")
                .query((rs, i) -> {
                    LocalDateTime at = rs.getTimestamp(1).toLocalDateTime();
                    return new FeePolicy(at, rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getLong(6), rs.getLong(7), rs.getLong(8),
                            rs.getInt(9), rs.getString(10), rs.getString(11), rs.getBoolean(12), zones(at));
                }).list();
    }

    private List<Zone> zones(LocalDateTime at) {
        return jdbc.sql("""
                SELECT z.zone_seq, SUBSTRING_INDEX(z.zone_type, '.', -1), cc.admin_code_name, z.zip_code_from, z.zip_code_to, z.zone_name
                  FROM delivery_zone z JOIN common_code cc ON cc.code_id = z.zone_type WHERE z.policy_start_at = ? ORDER BY z.zip_code_from""")
                .param(at).query((rs, i) -> new Zone(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6))).list();
    }

    public record FeeForm(LocalDateTime startAt, Long baseFee, Long freeThreshold, Long jejuFee, Long remoteFee, Long returnOneWayFee,
                          Long exchangeRoundTripFee, Long bounceBackFee, Integer sizeExchangeFreeCount, String reason) {
    }

    private static long money(Long v, String label) {
        if (v == null || v < 0 || v > 10_000_000) throw new BusinessRuleException(label + "을(를) 0원 이상으로 적어 주세요");
        return v;
    }

    /** 새 버전(시작 일시가 새 값): 지금 정책의 배송 구역을 복사해 둬요. 작성 중 버전이면 금액을 고쳐요 */
    @Transactional
    public void saveFeePolicy(ActiveAdmin admin, LocalDateTime original, FeeForm f) {
        String by = begin(admin, f.reason());
        int free = f.sizeExchangeFreeCount() == null ? 1 : f.sizeExchangeFreeCount();
        if (free < 0 || free > 3) throw new BusinessRuleException("사이즈 교환 무료 횟수는 0~3번이에요 (DL-14)");
        Object[] amounts = {money(f.baseFee(), "기본 배송비"), money(f.freeThreshold(), "무료배송 기준 금액"), money(f.jejuFee(), "제주 추가 배송비"),
                money(f.remoteFee(), "도서산간 추가 배송비"), money(f.returnOneWayFee(), "반품 편도 배송비"), money(f.exchangeRoundTripFee(), "교환 왕복 배송비"),
                money(f.bounceBackFee(), "반송 배송비"), free, opt(f.reason(), 300, "사유")};
        if (original != null) {
            draftPolicy(original);
            jdbc.sql("""
                    UPDATE shipping_fee_policy SET base_shipping_fee = ?, free_shipping_threshold_amount = ?, jeju_surcharge_fee = ?, remote_surcharge_fee = ?,
                           return_one_way_fee = ?, exchange_round_trip_fee = ?, bounce_back_fee = ?, size_exchange_free_count = ?, change_reason = ?, updated_by = ?
                     WHERE start_at = ?""")
                    .params(concat(amounts, by, original)).update();
            return;
        }
        future(f.startAt(), "배송비 정책");
        LocalDateTime at = f.startAt().withNano(0);
        if (jdbc.sql("SELECT COUNT(*) FROM shipping_fee_policy WHERE start_at = ?").param(at).query(Long.class).single() > 0)
            throw new BusinessRuleException("같은 시작 일시의 정책이 이미 있어요");
        jdbc.sql("""
                INSERT INTO shipping_fee_policy (start_at, base_shipping_fee, free_shipping_threshold_amount, jeju_surcharge_fee, remote_surcharge_fee,
                       return_one_way_fee, exchange_round_trip_fee, bounce_back_fee, size_exchange_free_count, change_reason, status, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'VERSION_STATUS.DRAFT', ?, ?)""")
                .params(concat(new Object[] {at}, concat(amounts, by, by))).update();
        LocalDateTime current = jdbc.sql("""
                SELECT MAX(start_at) FROM shipping_fee_policy WHERE status = 'VERSION_STATUS.ACTIVE' AND start_at <= NOW(3)""")
                .query(LocalDateTime.class).optional().orElse(null);
        if (current != null) {
            for (Zone z : zones(current)) {
                jdbc.sql("""
                        INSERT INTO delivery_zone (policy_start_at, zone_seq, zone_type, zip_code_from, zip_code_to, zone_name, created_by, updated_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")
                        .params(at, z.seq(), "DELIVERY_ZONE_TYPE." + z.type(), z.zipFrom(), z.zipTo(), z.name(), by, by).update();
            }
        }
    }

    private Map<String, Object> draftPolicy(LocalDateTime at) {
        Map<String, Object> p = jdbc.sql("SELECT status, start_at FROM shipping_fee_policy WHERE start_at = ? FOR UPDATE").param(at).query().listOfRows().stream()
                .findFirst().orElseThrow(() -> new BusinessRuleException("배송비 정책을 찾을 수 없어요"));
        if (!"VERSION_STATUS.DRAFT".equals(p.get("status"))) throw new BusinessRuleException("사용 중인 정책은 고칠 수 없어요. 새 버전을 만들어요 (T12)");
        return p;
    }

    public record ZoneForm(String type, String zipFrom, String zipTo, String name, String reason) {
    }

    /** DL-17: 우편번호 5자리, 시작 ≤ 끝, 같은 버전 안에서 겹치지 않게 */
    @Transactional
    public void addZone(ActiveAdmin admin, LocalDateTime at, ZoneForm f) {
        String by = begin(admin, f.reason());
        draftPolicy(at);
        String from = f.zipFrom() == null ? "" : f.zipFrom().strip(), to = f.zipTo() == null || f.zipTo().isBlank() ? from : f.zipTo().strip();
        if (!from.matches("[0-9]{5}") || !to.matches("[0-9]{5}") || from.compareTo(to) > 0) throw new BusinessRuleException("우편번호는 5자리이고 시작 ≤ 끝이에요 (DL-17)");
        String type = req(f.type(), "구역 구분", 20);
        if (jdbc.sql("SELECT COUNT(*) FROM common_code WHERE code_id = ? AND status = 'ACTIVE'").param("DELIVERY_ZONE_TYPE." + type).query(Long.class).single() == 0)
            throw new BusinessRuleException("구역 구분을 골라 주세요");
        long overlap = jdbc.sql("SELECT COUNT(*) FROM delivery_zone WHERE policy_start_at = ? AND zip_code_from <= ? AND zip_code_to >= ?")
                .params(at, to, from).query(Long.class).single();
        if (overlap > 0) throw new BusinessRuleException("다른 구역과 우편번호가 겹쳐요");
        int seq = jdbc.sql("SELECT COALESCE(MAX(zone_seq), 0) + 1 FROM delivery_zone WHERE policy_start_at = ?").param(at).query(Integer.class).single();
        jdbc.sql("""
                INSERT INTO delivery_zone (policy_start_at, zone_seq, zone_type, zip_code_from, zip_code_to, zone_name, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(at, seq, "DELIVERY_ZONE_TYPE." + type, from, to, req(f.name(), "구역 이름", 100), by, by).update();
    }

    @Transactional
    public void deleteZone(ActiveAdmin admin, LocalDateTime at, int seq, String reason) {
        begin(admin, reason);
        draftPolicy(at);
        jdbc.sql("DELETE FROM delivery_zone WHERE policy_start_at = ? AND zone_seq = ?").params(at, seq).update();
    }

    @Transactional
    public void activateFeePolicy(ActiveAdmin admin, LocalDateTime at, String reason) {
        String by = begin(admin, reason);
        future((LocalDateTime) draftPolicy(at).get("start_at"), "배송비 정책");
        jdbc.sql("UPDATE shipping_fee_policy SET status = 'VERSION_STATUS.ACTIVE', updated_by = ? WHERE start_at = ?").params(by, at).update();
    }

    @Transactional
    public void deleteFeeDraft(ActiveAdmin admin, LocalDateTime at, String reason) {
        begin(admin, reason);
        draftPolicy(at);
        jdbc.sql("DELETE FROM delivery_zone WHERE policy_start_at = ?").param(at).update();
        jdbc.sql("DELETE FROM shipping_fee_policy WHERE start_at = ?").param(at).update();
    }
}
