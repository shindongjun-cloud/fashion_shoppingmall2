package com.fashionshop.admin;

import java.time.LocalDateTime;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 관리자 계정 쓰기 함수. 관리자 테이블은 이 클래스를 거쳐서만 바꿔요 (데모 데이터도 마찬가지).
 * DB가 지키는 것: 직원이 "사용"이면 비밀번호·OTP·서약·역할 필수(CHECK AD-03),
 *               역할은 다른 최고 관리자만 줄 수 있음(T26), 모든 변경은 감사 로그(T25).
 */
@Service
public class AdminAccountService {

    public static final int MIN_PASSWORD_LENGTH = 12;

    private final JdbcClient jdbc;
    private final DbSession dbSession;
    private final PasswordEncoder passwordEncoder;
    private final CryptoService crypto;

    private final AdminLoginCodes codes;

    public AdminAccountService(JdbcClient jdbc, DbSession dbSession, PasswordEncoder passwordEncoder, CryptoService crypto, AdminLoginCodes codes) {
        this.codes = codes;
        this.jdbc = jdbc;
        this.dbSession = dbSession;
        this.passwordEncoder = passwordEncoder;
        this.crypto = crypto;
    }

    /** true = 데모 인증번호 로그인 (OTP 앱 없음) */
    public boolean codeLogin() {
        return codes.enabled();
    }

    /** 시스템 계정ID (자동 작업이 @admin_id로 써요) */
    @Transactional(readOnly = true)
    public long systemAdminId() {
        return jdbc.sql("SELECT admin_id FROM admin WHERE system_job_code = 'SYSTEM'").query(Long.class).single();
    }

    @Transactional(readOnly = true)
    public long countStaff() {
        return jdbc.sql("SELECT COUNT(*) FROM admin WHERE admin_type = 'ADMIN_TYPE.STAFF'").query(Long.class).single();
    }

    /**
     * 바로 쓸 수 있는(사용 상태) 직원 관리자를 만들어요. 데모·첫 설치용.
     * (실제 운영의 일반 등록은 "등록 → 첫 로그인 때 비밀번호 변경·OTP 등록·서약"으로 관리자 기능 단계에서 만들어요.)
     *
     * @param actorAdminId 이 작업을 하는 관리자 (감사 로그에 남고, 역할을 주려면 최고 관리자여야 해요)
     * @return 새 관리자ID
     */
    @Transactional
    public long createActiveStaff(long actorAdminId, String loginEmail, String name, String departmentName,
                                  String roleCode, String rawPassword) {
        if (rawPassword == null || rawPassword.length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("관리자 비밀번호는 " + MIN_PASSWORD_LENGTH + "자 이상이어야 해요");
        }
        long roleId = jdbc.sql("SELECT role_id FROM admin_role WHERE role_code = ? AND status = 'USE_STATUS.ACTIVE'")
                .param(roleCode).query(Long.class).single();
        long pledgeTermsId = jdbc.sql("""
                SELECT terms_id FROM terms
                 WHERE terms_type = 'TERMS_TYPE.ADMIN_PLEDGE' AND status = 'TERMS_STATUS.FINAL' AND start_at <= NOW(3)
                 ORDER BY start_at DESC LIMIT 1""").query(Long.class).single();

        dbSession.set(DbSession.ADMIN_ID, actorAdminId);
        dbSession.set(DbSession.AUDIT_REASON, "관리자 계정 등록");

        LocalDateTime now = LocalDateTime.now();
        String by = "ADMIN:" + actorAdminId;
        jdbc.sql("""
                INSERT INTO admin (admin_type, login_email, admin_name, department_name, role_id,
                                   password_hash, password_changed_at, otp_secret_encrypted, otp_registered_at,
                                   security_pledge_terms_id, security_pledge_agreed_at, status, created_by, updated_by)
                VALUES ('ADMIN_TYPE.STAFF', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ADMIN_STATUS.ACTIVE', ?, ?)""")
                .params(loginEmail, name, departmentName, roleId,
                        passwordEncoder.encode(rawPassword), now, crypto.encrypt(newOtpSecret()), now,
                        pledgeTermsId, now, by, by)
                .update();
        return jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
    }

    /**
     * 비밀번호·OTP 초기화 (AD-14, AD-18, AD-74): 최고 관리자가 다른 직원에게 임시 비밀번호를 다시 발급해요.
     * → 상태 "등록", OTP 비움, 임시 비밀번호 24시간, 그 직원의 세션은 모두 강제 종료.
     * 다음 로그인 때 비밀번호 변경 → OTP 등록 → 보안 서약을 해야 다시 "사용"이 돼요 (AD-73).
     */
    @Transactional
    public void reissueTempPassword(long superAdminId, long targetAdminId, String tempPassword, String reason) {
        if (superAdminId == targetAdminId) throw new BusinessRuleException("[AD-18] 본인의 비밀번호·OTP는 다른 최고 관리자가 초기화해 줘요");
        Boolean isSuper = jdbc.sql("""
                SELECT r.is_super_admin = 1 FROM admin a JOIN admin_role r ON r.role_id = a.role_id
                 WHERE a.admin_id = ? AND a.status = 'ADMIN_STATUS.ACTIVE' AND r.status = 'USE_STATUS.ACTIVE'""")
                .param(superAdminId).query(Boolean.class).optional().orElse(false);
        if (!isSuper) throw new BusinessRuleException("[AD-14] 비밀번호 초기화는 최고 관리자만 할 수 있어요");
        if (tempPassword == null || tempPassword.length() < MIN_PASSWORD_LENGTH) {
            throw new BusinessRuleException("임시 비밀번호는 " + MIN_PASSWORD_LENGTH + "자 이상이어야 해요");
        }
        dbSession.set(DbSession.ADMIN_ID, superAdminId);
        dbSession.set(DbSession.AUDIT_REASON, reason);
        String by = "ADMIN:" + superAdminId;
        int n = jdbc.sql("""
                UPDATE admin SET status = 'ADMIN_STATUS.REGISTERED', password_hash = ?, password_changed_at = NOW(3),
                       is_password_reset_required = 1, temp_password_expires_at = NOW(3) + INTERVAL 24 HOUR,
                       otp_secret_encrypted = NULL, otp_registered_at = NULL, fail_count = 0, locked_at = NULL, updated_by = ?
                 WHERE admin_id = ? AND admin_type = 'ADMIN_TYPE.STAFF' AND status IN ('ADMIN_STATUS.ACTIVE', 'ADMIN_STATUS.LOCKED', 'ADMIN_STATUS.REGISTERED')""")
                .params(passwordEncoder.encode(tempPassword), by, targetAdminId).update();
        if (n == 0) throw new BusinessRuleException("초기화할 수 있는 직원 계정이 아니에요 (정지·퇴사 계정은 먼저 상태를 바꿔요)");
        jdbc.sql("""
                UPDATE admin_session SET status = 'ADMIN_SESSION_STATUS.FORCE_ENDED', ended_at = NOW(3), updated_by = ?
                 WHERE admin_id = ? AND status = 'ADMIN_SESSION_STATUS.ACTIVE'""").params(by, targetAdminId).update();
    }

    /** 첫 로그인 설정 화면: 아직 OTP가 없으면 새 비밀값을 만들어 저장하고 돌려줘요 (등록 상태에서만, 확정 전) */
    @Transactional
    public String pendingOtpSecret(long adminId) {
        var row = jdbc.sql("SELECT status, otp_secret_encrypted FROM admin WHERE admin_id = ? FOR UPDATE")
                .param(adminId).query().singleRow();
        if (!"ADMIN_STATUS.REGISTERED".equals(row.get("status"))) throw new BusinessRuleException("이미 설정을 마친 계정이에요");
        if (row.get("otp_secret_encrypted") != null) return crypto.decrypt((byte[]) row.get("otp_secret_encrypted"));
        String secret = newOtpSecret();
        dbSession.set(DbSession.ADMIN_ID, adminId);
        jdbc.sql("UPDATE admin SET otp_secret_encrypted = ?, updated_by = ? WHERE admin_id = ?")
                .params(crypto.encrypt(secret), "ADMIN:" + adminId, adminId).update();
        return secret;
    }

    /**
     * 첫 로그인 설정 완료 (AD-73): 새 비밀번호(≠ 임시, AD-23) + OTP 코드 확인 + 보안 서약 → "사용"
     */
    @Transactional
    public void completeFirstLogin(long adminId, long adminSessionId, String newPassword, String otpCode, boolean agreePledge) {
        var row = jdbc.sql("SELECT status, password_hash, otp_secret_encrypted, temp_password_expires_at > NOW(3) AS alive FROM admin WHERE admin_id = ? FOR UPDATE")
                .param(adminId).query().singleRow();
        if (!"ADMIN_STATUS.REGISTERED".equals(row.get("status"))) throw new BusinessRuleException("이미 설정을 마친 계정이에요");
        java.util.List<String> problems = new java.util.ArrayList<>();
        if (newPassword == null || newPassword.length() < MIN_PASSWORD_LENGTH) {
            problems.add("새 비밀번호는 " + MIN_PASSWORD_LENGTH + "자 이상이어야 해요");
        } else if (!newPassword.matches(".*[A-Za-z].*") || !newPassword.matches(".*[0-9].*")) {
            problems.add("새 비밀번호에 영문과 숫자를 함께 넣어 주세요");
        } else if (passwordEncoder.matches(newPassword, (String) row.get("password_hash"))) {
            problems.add("[AD-23] 새 비밀번호는 임시 비밀번호와 달라야 해요");
        }
        Object secret = row.get("otp_secret_encrypted");
        if (codes.enabled()) {
            // 데모(인증번호 로그인): OTP 앱 등록 없이 설정을 마쳐요. "사용" 직원은 OTP 비밀값 칸이 필수(AD-03)라 값만 만들어 둬요
            if (secret == null) {
                dbSession.set(DbSession.ADMIN_ID, adminId);
                jdbc.sql("UPDATE admin SET otp_secret_encrypted = ?, updated_by = ? WHERE admin_id = ?")
                        .params(crypto.encrypt(newOtpSecret()), "ADMIN:" + adminId, adminId).update();
            }
        } else if (secret == null || !Totp.verifyOnce(jdbc, adminId, crypto.decrypt((byte[]) secret), otpCode, java.time.Instant.now())) {
            problems.add("OTP 코드가 맞지 않아요. 앱에 보이는 6자리를 다시 입력해 주세요");
        }
        if (!agreePledge) problems.add("보안 서약에 동의해 주세요");
        if (!problems.isEmpty()) throw new BusinessRuleException(problems);

        long pledgeTermsId = jdbc.sql("""
                SELECT terms_id FROM terms
                 WHERE terms_type = 'TERMS_TYPE.ADMIN_PLEDGE' AND status = 'TERMS_STATUS.FINAL' AND start_at <= NOW(3)
                 ORDER BY start_at DESC LIMIT 1""").query(Long.class).single();
        dbSession.set(DbSession.ADMIN_ID, adminId);
        dbSession.set(DbSession.ADMIN_SESSION_ID, adminSessionId);
        String by = "ADMIN:" + adminId;
        jdbc.sql("""
                UPDATE admin SET password_hash = ?, password_changed_at = NOW(3), is_password_reset_required = 0,
                       temp_password_expires_at = NULL, otp_registered_at = NOW(3), security_pledge_terms_id = ?,
                       security_pledge_agreed_at = NOW(3), status = 'ADMIN_STATUS.ACTIVE', last_login_at = NOW(3), updated_by = ?
                 WHERE admin_id = ?""").params(passwordEncoder.encode(newPassword), pledgeTermsId, by, adminId).update();
        jdbc.sql("UPDATE admin_session SET mfa_verified_at = NOW(3), last_activity_at = NOW(3), updated_by = ? WHERE admin_session_id = ?")
                .params(by, adminSessionId).update();
    }

    /**
     * 데모 전용(인증번호 로그인일 때만): 한 번도 로그인하지 않은 데모 관리자를 바로 "사용"으로.
     * 비밀번호 = .env의 DEMO_ADMIN_PASSWORD, 보안 서약은 데모 관리자2가 대신 기록(감사 로그에 남아요). 실제 운영에서는 쓰지 않아요
     */
    @Transactional
    public boolean activateDemoAdmin(long actorAdminId, long targetAdminId, String rawPassword) {
        if (!codes.enabled()) return false;
        long pledgeTermsId = jdbc.sql("""
                SELECT terms_id FROM terms
                 WHERE terms_type = 'TERMS_TYPE.ADMIN_PLEDGE' AND status = 'TERMS_STATUS.FINAL' AND start_at <= NOW(3)
                 ORDER BY start_at DESC LIMIT 1""").query(Long.class).single();
        dbSession.set(DbSession.ADMIN_ID, actorAdminId);
        dbSession.set(DbSession.AUDIT_REASON, "데모: 인증번호 로그인으로 바로 사용");
        String by = "ADMIN:" + actorAdminId;
        return jdbc.sql("""
                UPDATE admin SET password_hash = ?, password_changed_at = NOW(3), is_password_reset_required = 0, temp_password_expires_at = NULL,
                       otp_secret_encrypted = COALESCE(otp_secret_encrypted, ?), otp_registered_at = COALESCE(otp_registered_at, NOW(3)),
                       security_pledge_terms_id = ?, security_pledge_agreed_at = NOW(3), fail_count = 0, locked_at = NULL,
                       status = 'ADMIN_STATUS.ACTIVE', updated_by = ?
                 WHERE admin_id = ? AND admin_type = 'ADMIN_TYPE.STAFF' AND status = 'ADMIN_STATUS.REGISTERED' AND last_login_at IS NULL""")
                .params(passwordEncoder.encode(rawPassword), crypto.encrypt(newOtpSecret()), pledgeTermsId, by, targetAdminId).update() == 1;
    }

    private String newOtpSecret() {
        return Totp.newSecret();
    }
}
