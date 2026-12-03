package com.fashionshop.admin;

import java.security.SecureRandom;
import java.time.LocalDateTime;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.common.db.DbSession;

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
    private final SecureRandom random = new SecureRandom();

    public AdminAccountService(JdbcClient jdbc, DbSession dbSession, PasswordEncoder passwordEncoder, CryptoService crypto) {
        this.jdbc = jdbc;
        this.dbSession = dbSession;
        this.passwordEncoder = passwordEncoder;
        this.crypto = crypto;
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

    /** OTP 비밀값: 20바이트 난수 → Base32 (OTP 앱이 읽는 형식) */
    private String newOtpSecret() {
        byte[] bytes = new byte[20];
        random.nextBytes(bytes);
        return Base32.encode(bytes);
    }

    static final class Base32 {
        private static final char[] ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".toCharArray();

        static String encode(byte[] data) {
            StringBuilder sb = new StringBuilder();
            int buffer = 0, bits = 0;
            for (byte b : data) {
                buffer = (buffer << 8) | (b & 0xff);
                bits += 8;
                while (bits >= 5) {
                    sb.append(ALPHABET[(buffer >> (bits - 5)) & 31]);
                    bits -= 5;
                }
            }
            if (bits > 0) sb.append(ALPHABET[(buffer << (5 - bits)) & 31]);
            return sb.toString();
        }
    }
}
