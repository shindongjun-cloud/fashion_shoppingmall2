package com.fashionshop.admin;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 관리자 계정 화면 (최고 관리자만): 직원 목록, 잠금 풀기(AD-07 잠금 → 사용), 비밀번호·OTP 초기화(AD-14·18·74).
 * 둘 다 본인 계정은 안 되고(다른 최고 관리자가 해 줘요), 10분 안에 OTP를 넣었어야 해요(아니면 OTP 다시 입력).
 * 초기화의 임시 비밀번호는 서버가 만들어 이 응답에서 한 번만 보여 줘요(저장은 해시만). 직원에게 직접 전달해요
 */
@Service
public class AdminStaffService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz";
    private static final String DIGITS = "23456789";

    private final JdbcClient jdbc;
    private final DbSession dbSession;
    private final AdminAccountService accounts;
    private final AdminSessionService sessions;

    public AdminStaffService(JdbcClient jdbc, DbSession dbSession, AdminAccountService accounts, AdminSessionService sessions) {
        this.jdbc = jdbc;
        this.dbSession = dbSession;
        this.accounts = accounts;
        this.sessions = sessions;
    }

    public record StaffRow(long adminId, String email, String name, String department, String roleName, boolean superAdmin, String status,
                           int failCount, LocalDateTime lockedAt, LocalDateTime lastLoginAt, LocalDateTime tempExpiresAt, boolean me,
                           LocalDateTime autoUnlockAt) {
    }

    @Transactional(readOnly = true)
    public List<StaffRow> list(ActiveAdmin admin) {
        requireSuper(admin);
        return jdbc.sql("""
                SELECT a.admin_id, a.login_email, a.admin_name, a.department_name, r.role_name, IFNULL(r.is_super_admin, 0), a.status,
                       a.fail_count, a.locked_at, a.last_login_at, a.temp_password_expires_at, """ + sessions.autoUnlockAtSql() + """

                  FROM admin a LEFT JOIN admin_role r ON r.role_id = a.role_id
                 WHERE a.admin_type = 'ADMIN_TYPE.STAFF' ORDER BY a.status = 'ADMIN_STATUS.LOCKED' DESC, a.admin_id""")
                .query((rs, i) -> new StaffRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getBoolean(6),
                        rs.getString(7).substring("ADMIN_STATUS.".length()), rs.getInt(8), rs.getObject(9, LocalDateTime.class),
                        rs.getObject(10, LocalDateTime.class), rs.getObject(11, LocalDateTime.class), rs.getLong(1) == admin.adminId(),
                        rs.getObject(12, LocalDateTime.class)))
                .list();
    }

    /** 잠금 풀기: 잠금 → 사용, 실패 횟수 0. OTP·비밀번호는 그대로 (비밀번호를 잊었으면 초기화) */
    @Transactional
    public void unlock(ActiveAdmin admin, long targetId, String reason, String otp) {
        String why = check(admin, targetId, reason, otp);
        dbSession.set(DbSession.ADMIN_ID, admin.adminId());
        dbSession.set(DbSession.AUDIT_REASON, "잠금 해제: " + why);
        int n = jdbc.sql("""
                UPDATE admin SET status = 'ADMIN_STATUS.ACTIVE', fail_count = 0, locked_at = NULL, updated_by = ?
                 WHERE admin_id = ? AND admin_type = 'ADMIN_TYPE.STAFF' AND status = 'ADMIN_STATUS.LOCKED'""")
                .params("ADMIN:" + admin.adminId(), targetId).update();
        if (n == 0) throw new BusinessRuleException("잠긴 계정이 아니에요");
    }

    public record Reissued(String tempPassword, LocalDateTime expiresAt) {
    }

    /** 비밀번호·OTP 초기화: 임시 비밀번호(24시간) 발급, OTP 비움, 세션 강제 종료 → 다음 로그인 때 새 비밀번호·OTP 등록·서약 */
    @Transactional
    public Reissued reissue(ActiveAdmin admin, long targetId, String reason, String otp) {
        String why = check(admin, targetId, reason, otp);
        String temp = tempPassword();
        accounts.reissueTempPassword(admin.adminId(), targetId, temp, "비밀번호·OTP 초기화: " + why);
        LocalDateTime exp = jdbc.sql("SELECT temp_password_expires_at FROM admin WHERE admin_id = ?").param(targetId).query(LocalDateTime.class).single();
        return new Reissued(temp, exp);
    }

    private String check(ActiveAdmin admin, long targetId, String reason, String otp) {
        requireSuper(admin);
        if (admin.adminId() == targetId) throw new BusinessRuleException("[AD-18] 본인 계정은 다른 최고 관리자가 처리해 줘요");
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) throw new BusinessRuleException("사유를 적어 주세요");
        if (why.length() > 200) throw new BusinessRuleException("사유는 200자까지예요");
        if (!admin.mfaRecent()) {
            if (otp == null || otp.isBlank()) throw new BusinessRuleException("OTP_REQUIRED: 계정을 바꾸려면 OTP를 다시 입력해 주세요 (10분 동안 유지)");
            sessions.reverify(admin, otp);
        }
        return why;
    }

    private static void requireSuper(ActiveAdmin admin) {
        if (!admin.superAdmin()) throw new BusinessRuleException("[AD-14] 관리자 계정 관리는 최고 관리자만 할 수 있어요");
    }

    /** 임시 비밀번호 14자: 헷갈리는 글자(0·O·1·l·I) 빼고 영문 + 숫자 */
    static String tempPassword() {
        String all = LETTERS + DIGITS;
        StringBuilder b = new StringBuilder();
        b.append(LETTERS.charAt(RANDOM.nextInt(LETTERS.length()))).append(DIGITS.charAt(RANDOM.nextInt(DIGITS.length())));
        while (b.length() < 14) b.append(all.charAt(RANDOM.nextInt(all.length())));
        // 앞 두 글자 자리를 섞어요
        char[] c = b.toString().toCharArray();
        for (int i = c.length - 1; i > 0; i--) {
            int j = RANDOM.nextInt(i + 1);
            char t = c[i]; c[i] = c[j]; c[j] = t;
        }
        return new String(c);
    }
}
