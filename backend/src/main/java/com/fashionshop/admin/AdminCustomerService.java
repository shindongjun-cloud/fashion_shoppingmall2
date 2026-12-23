package com.fashionshop.admin;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.customer.CustomerAccountService;

/**
 * 관리자 고객 화면.
 * - 목록·상세는 가린 값만 (AD-75: 개인정보가 든 목록 내보내기 없음)
 * - 전체 값은 "열람"으로만: 허용 IP 세션 + 10분 안에 OTP 재인증 + 사유 → 개인정보 열람 기록 1행 (AD-46~51)
 * - 권한: 최고 관리자, 고객센터만 (권한 기준 데이터를 넣기 전까지 역할로 판단)
 */
@Service
public class AdminCustomerService {

    public static final String CUSTOMER_ROLES = com.fashionshop.admin.AdminPermissions.CUSTOMER_VIEW;
    public static final int PAGE_SIZE = 20;

    private final JdbcClient jdbc;
    private final CryptoService crypto;
    private final CustomerAccountService accounts;
    private final AdminSessionService sessions;

    public AdminCustomerService(JdbcClient jdbc, CryptoService crypto, CustomerAccountService accounts, AdminSessionService sessions) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.accounts = accounts;
        this.sessions = sessions;
    }

    public record CustomerRow(long memberId, String nameMasked, String emailMasked, String phoneMasked, String status,
                              String statusName, LocalDateTime joinedAt, String loginTypes, String privacyStatus,
                              long orders, long paidTotal, long point) {
    }

    /** 회원 정보 조회 검색 조건 (카페24 "회원 정보 조회" 참고. 설계에 있는 칸만: 상태·로그인 수단·가입일) */
    public record CustomerFilter(String q, String status, String loginType, java.time.LocalDate joinedFrom, java.time.LocalDate joinedTo, String sort) {
    }

    @Transactional(readOnly = true)
    public Page<CustomerRow> search(ActiveAdmin admin, String q, int page) {
        return search(admin, new CustomerFilter(q, null, null, null, null, null), page);
    }

    public record Page<T>(List<T> items, int page, int pageSize, long total, int totalPages) {
    }

    /**
     * 고객 찾기: 이메일(정확히) · 휴대폰 번호(정확히) · 회원번호, 비우면 최근 가입 순.
     * 개인정보는 암호문이라 "홍" 같은 부분 검색은 못 해요(검색값은 전체가 같을 때만 맞아요).
     */
    @Transactional(readOnly = true)
    public Page<CustomerRow> search(ActiveAdmin admin, CustomerFilter f, int page) {
        requireRole(admin);
        String where = "1 = 1";
        List<Object> params = new ArrayList<>();
        String t = f.q() == null ? "" : f.q().trim();
        if (!t.isEmpty()) {
            if (t.contains("@")) {
                where = "p.email_hash = ?";
                params.add(accounts.emailHash(t));
            } else if (t.replaceAll("[\\s-]", "").matches("01\\d{8,9}")) {
                where = "p.phone_hash = ?";
                params.add(accounts.phoneHash(t));
            } else if (t.matches("#?\\d{1,10}")) {
                where = "m.member_id = ?";
                params.add(Long.parseLong(t.replace("#", "")));
            } else {
                throw new BusinessRuleException("이메일 전체, 휴대폰 번호 전체 또는 회원번호로 찾아 주세요 (개인정보는 일부 글자로 찾을 수 없어요)");
            }
        }
        if (f.status() != null && !f.status().isBlank()) {
            if (!f.status().matches("[A-Z_]{1,40}")) throw new BusinessRuleException("회원 상태 값이 이상해요");
            where += " AND m.status = ?";
            params.add("MEMBER_STATUS." + f.status());
        }
        if (f.loginType() != null && !f.loginType().isBlank()) {
            if (!f.loginType().matches("[A-Z_]{1,40}")) throw new BusinessRuleException("로그인 수단 값이 이상해요");
            where += " AND EXISTS (SELECT 1 FROM login_method l WHERE l.member_id = m.member_id AND l.login_method_type = ?)";
            params.add("LOGIN_METHOD_TYPE." + f.loginType());
        }
        if (f.joinedFrom() != null) {
            where += " AND m.created_at >= ?";
            params.add(f.joinedFrom());
        }
        if (f.joinedTo() != null) {
            where += " AND m.created_at < ? + INTERVAL 1 DAY";
            params.add(f.joinedTo());
        }
        String order = switch (f.sort() == null ? "" : f.sort()) {
            case "JOINED_ASC" -> "m.created_at, m.member_id";
            case "PAID_DESC" -> "paid_total DESC, m.member_id DESC";
            case "ORDERS_DESC" -> "orders DESC, m.member_id DESC";
            default -> "m.created_at DESC, m.member_id DESC";
        };
        long total = jdbc.sql("SELECT COUNT(*) FROM member m JOIN customer_privacy p ON p.customer_id = m.member_id WHERE " + where)
                .params(params).query(Long.class).single();
        int p = Math.max(1, page);
        List<Object> listParams = new ArrayList<>(params);
        listParams.add(PAGE_SIZE);
        listParams.add((p - 1) * PAGE_SIZE);
        List<CustomerRow> items = jdbc.sql("""
                SELECT m.member_id, p.name_masked, p.email_masked, p.phone_masked, m.status,
                       (SELECT admin_code_name FROM common_code WHERE code_id = m.status) AS status_name, m.created_at,
                       (SELECT GROUP_CONCAT(REPLACE(l.login_method_type, 'LOGIN_METHOD_TYPE.', '') ORDER BY l.login_method_id SEPARATOR ', ')
                          FROM login_method l WHERE l.member_id = m.member_id) AS login_types, p.status AS privacy_status,
                       (SELECT COUNT(*) FROM orders o WHERE o.customer_id = m.member_id AND o.paid_at IS NOT NULL) AS orders,
                       (SELECT IFNULL(SUM(o.final_payment_amount), 0) FROM orders o WHERE o.customer_id = m.member_id AND o.paid_at IS NOT NULL) AS paid_total,
                       IFNULL((SELECT b.balance_point FROM member_point_balance b WHERE b.member_id = m.member_id), 0) AS point
                  FROM member m JOIN customer_privacy p ON p.customer_id = m.member_id
                 WHERE\s""" + where + " ORDER BY " + order + " LIMIT ? OFFSET ?")
                .params(listParams)
                .query((rs, i) -> new CustomerRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getTimestamp(7).toLocalDateTime(), rs.getString(8), rs.getString(9),
                        rs.getLong(10), rs.getLong(11), rs.getLong(12)))
                .list();
        return new Page<>(items, p, PAGE_SIZE, total, (int) Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE));
    }

    public record PrivacyView(long memberId, String name, String birthDate, String phone, String email, long accessId) {
    }

    /**
     * 개인정보 열람: 암호문을 풀어서 보여 주고 열람 기록을 남겨요 (한 트랜잭션: 기록이 실패하면 보여 주지도 않아요)
     * @param otp 10분 안에 OTP를 넣지 않았으면 필요해요
     */
    @Transactional(noRollbackFor = BusinessRuleException.class)
    public PrivacyView viewPrivacy(ActiveAdmin admin, long memberId, String reasonType, String reasonDetail, String otp, String ip) {
        requireRole(admin);
        if (!admin.allowedIp()) {
            throw new BusinessRuleException("[AD-48] 허용된 IP(회사 네트워크)에서 접속한 세션에서만 개인정보를 볼 수 있어요");
        }
        if (!Set.of("INQUIRY", "DELIVERY_ISSUE", "REFUND", "ETC").contains(reasonType)) {
            throw new BusinessRuleException("열람 사유를 골라 주세요");
        }
        String detail = reasonDetail == null || reasonDetail.isBlank() ? null : reasonDetail.trim();
        if ("ETC".equals(reasonType) && detail == null) throw new BusinessRuleException("[AD-47] 사유가 '기타'면 상세 사유를 적어 주세요");
        if (detail != null && detail.length() > 500) throw new BusinessRuleException("상세 사유는 500자까지예요");
        if (!admin.mfaRecent()) {
            if (otp == null || otp.isBlank()) throw new BusinessRuleException("OTP_REQUIRED: 개인정보를 보려면 OTP를 다시 입력해 주세요 (10분 동안 유지)");
            sessions.reverify(admin, otp);
        }
        var row = jdbc.sql("""
                SELECT name_encrypted, birth_date_encrypted, phone_encrypted, email_encrypted, status
                  FROM customer_privacy WHERE customer_id = ? AND customer_type = 'CUSTOMER_TYPE.MEMBER'""")
                .param(memberId).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("없는 회원이에요"));
        if (!"PRIVACY_STATUS.KEPT".equals(row.get("status"))) {
            throw new BusinessRuleException("탈퇴 등으로 이미 파기된 개인정보예요");
        }
        String by = "ADMIN:" + admin.adminId();
        jdbc.sql("""
                INSERT INTO privacy_access_log (admin_id, admin_session_id, target_customer_id, target_type, target_ref_text,
                       accessed_fields_text, access_reason_type, access_reason_detail, ip_hash, ip_masked, created_by, updated_by)
                VALUES (?, ?, ?, 'PRIVACY_TARGET_TYPE.CUSTOMER_PRIVACY', ?, '이름, 생년월일, 휴대폰 번호, 이메일',
                        ?, ?, ?, ?, ?, ?)""")
                .params(admin.adminId(), admin.sessionId(), memberId, "회원 " + memberId + " 개인정보",
                        "ACCESS_REASON_TYPE." + reasonType, detail, crypto.hash("ip:" + ip), AdminSessionService.maskIp(ip), by, by)
                .update();
        long accessId = jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
        return new PrivacyView(memberId, dec(row.get("name_encrypted")), dec(row.get("birth_date_encrypted")),
                dec(row.get("phone_encrypted")), dec(row.get("email_encrypted")), accessId);
    }

    public record AccessLogRow(long accessId, LocalDateTime accessedAt, String adminName, String adminEmail, Long targetCustomerId,
                               String targetRef, String fields, String reason, String reasonDetail, String ipMasked) {
    }

    /** 열람 기록 (최고 관리자만, 월 점검용 AD-77). 기록은 고치거나 지울 수 없어요 */
    @Transactional(readOnly = true)
    public Page<AccessLogRow> accessLogs(ActiveAdmin admin, int page) {
        if (!admin.superAdmin()) throw new BusinessRuleException("열람 기록은 최고 관리자만 볼 수 있어요");
        long total = jdbc.sql("SELECT COUNT(*) FROM privacy_access_log").query(Long.class).single();
        int p = Math.max(1, page);
        List<AccessLogRow> items = jdbc.sql("""
                SELECT l.privacy_access_id, l.created_at, a.admin_name, a.login_email, l.target_customer_id, l.target_ref_text,
                       l.accessed_fields_text, (SELECT admin_code_name FROM common_code WHERE code_id = l.access_reason_type),
                       l.access_reason_detail, l.ip_masked
                  FROM privacy_access_log l JOIN admin a ON a.admin_id = l.admin_id
                 ORDER BY l.privacy_access_id DESC LIMIT ? OFFSET ?""")
                .params(PAGE_SIZE, (p - 1) * PAGE_SIZE)
                .query((rs, i) -> new AccessLogRow(rs.getLong(1), rs.getTimestamp(2).toLocalDateTime(), rs.getString(3), rs.getString(4),
                        rs.getObject(5) == null ? null : rs.getLong(5), rs.getString(6), rs.getString(7), rs.getString(8),
                        rs.getString(9), rs.getString(10)))
                .list();
        return new Page<>(items, p, PAGE_SIZE, total, (int) Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE));
    }

    private void requireRole(ActiveAdmin admin) {
        if (!admin.can(CUSTOMER_ROLES)) throw new BusinessRuleException("고객 정보는 최고 관리자·고객센터 역할만 볼 수 있어요");
    }

    private String dec(Object v) {
        return v == null ? null : crypto.decrypt((byte[]) v);
    }
}
