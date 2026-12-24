package com.fashionshop.admin;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 관리자 로그인 세션 (관리자 세션 테이블, docs/design/reduced/10-admin.md)
 * - 로그인 = 이메일 + 비밀번호 + OTP 6자리 (데모 프로필은 OTP 대신 화면에 보이는 인증번호, {@link AdminLoginCodes}). 5번 틀리면 잠금(AD-09) → 최고 관리자가 풀어 줘요
 * - 임시 비밀번호(등록 상태)로 들어오면 "첫 설정" 세션: 비밀번호 변경·OTP 등록·서약 전에는 다른 화면 불가(AD-73)
 * - 세션: 최대 8시간(AD-25), 30분 동안 아무것도 안 하면 만료
 * - 쿠키에는 토큰 원문, DB에는 검색값(HMAC)만
 * - 허용 IP(공통 코드 "관리자 허용 IP"의 CIDR 대역, AdminAllowedIps)에서 접속했는지 세션에 기록 → 아니면 개인정보 열람을 막아요
 */
@Service
public class AdminSessionService {

    public static final int FAIL_LIMIT = 5;
    /** 잠금 자동 해제 (2026-12-24 AD-09 개정): 잠긴 지 30분이 지나면 풀려요. 24시간 안에 3번째 잠금부터는 최고 관리자만 풀어요 */
    public static final int LOCK_MINUTES = 30;
    public static final int MANUAL_UNLOCK_FROM = 3;
    /**
     * 이 잠금(a.locked_at)이 24시간 안 몇 번째 잠금인지. 감사 로그(T25)의 "상태 → 잠금" 기록을 세요(새 칸 없이).
     * 잠긴 시각 기준이라 시간이 지나도 값이 바뀌지 않아요(하루 지나면 저절로 풀리는 일 없음). 별칭 a = admin
     */
    static final String LOCKS_IN_DAY = """
            (SELECT COUNT(*) FROM audit_log l
              WHERE l.target_table = 'AUDIT_TARGET_TABLE.ADMIN' AND l.target_key_text = CONCAT('admin_id=', a.admin_id)
                AND l.action_type = 'AUDIT_ACTION_TYPE.STATUS_CHANGE'
                AND JSON_UNQUOTE(JSON_EXTRACT(l.after_value_json, '$.status')) = 'ADMIN_STATUS.LOCKED'
                AND l.created_at > a.locked_at - INTERVAL 1 DAY AND l.created_at <= a.locked_at + INTERVAL 1 SECOND)""";
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AdminSessionService.class);
    /** 테스트에서만 바꿔요(30분을 기다릴 수 없어서) */
    int lockMinutes = LOCK_MINUTES;
    public static final int SESSION_HOURS = 8;
    public static final int IDLE_MINUTES = 30;
    // 실패하면 언제나 같은 말: 없는 이메일·틀림·잠김을 구별하지 않아요 (2026-12-24 보안 점검 V3, 횟수도 보여 주지 않아요)
    static final String WRONG = "이메일, 비밀번호 또는 OTP가 틀렸어요. " + FAIL_LIMIT + "번 틀리면 " + LOCK_MINUTES + "분 동안 잠겨요(하루 "
            + MANUAL_UNLOCK_FROM + "번 잠기면 최고 관리자가 풀어 줘요)";
    static final String WRONG_CODE = "아이디, 비밀번호 또는 인증번호가 틀렸어요. " + FAIL_LIMIT + "번 틀리면 " + LOCK_MINUTES + "분 동안 잠겨요(하루 "
            + MANUAL_UNLOCK_FROM + "번 잠기면 최고 관리자가 풀어 줘요)";

    public enum Stage { DONE, SETUP }

    public record LoginResult(long adminId, String token, Stage stage) {
    }

    /** 요청마다 확인한 관리자. setup = 첫 설정 전(다른 화면 불가), mfaRecent = 10분 안에 OTP를 넣었음 (DB 시계로 계산) */
    public record ActiveAdmin(long adminId, long sessionId, String roleCode, boolean superAdmin, boolean setup,
                              boolean allowedIp, boolean mfaRecent, java.util.Map<String, java.math.BigDecimal> permissions) {

        /** DB를 거치지 않고 만들 때(테스트·데모 기록 만들기): 처음 권한표(V40)와 같은 권한 */
        public ActiveAdmin(long adminId, long sessionId, String roleCode, boolean superAdmin, boolean setup, boolean allowedIp, boolean mfaRecent) {
            this(adminId, sessionId, roleCode, superAdmin, setup, allowedIp, mfaRecent, AdminPermissions.defaults(roleCode));
        }

        /** 이 권한이 지금 있나 (AD-39: 관리자 사용 + 역할 사용 + 그 시각 역할 권한 최신 행이 부여) */
        public boolean can(String permissionCode) {
            return permissions != null && permissions.containsKey(permissionCode);
        }

        /** 승인 권한의 한도 (없으면 0) */
        public java.math.BigDecimal limit(String permissionCode) {
            return permissions == null ? java.math.BigDecimal.ZERO : permissions.getOrDefault(permissionCode, java.math.BigDecimal.ZERO);
        }
    }

    private final JdbcClient jdbc;
    private final CryptoService crypto;
    private final PasswordEncoder passwordEncoder;
    private final DbSession dbSession;
    private final AdminAllowedIps allowedIps;
    private final SecureRandom random = new SecureRandom();
    private final String dummyHash;
    private final AdminLoginCodes codes;
    private final com.fashionshop.customer.ShopMailer mailer;

    public AdminSessionService(JdbcClient jdbc, CryptoService crypto, PasswordEncoder passwordEncoder, DbSession dbSession,
                               AdminAllowedIps allowedIps, AdminLoginCodes codes, com.fashionshop.customer.ShopMailer mailer) {
        this.codes = codes;
        this.mailer = mailer;
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.passwordEncoder = passwordEncoder;
        this.dbSession = dbSession;
        this.allowedIps = allowedIps;
        this.dummyHash = passwordEncoder.encode("dummy-admin-password-for-timing");
    }

    /** 틀리면 실패 횟수를 남겨야 해서 BusinessRuleException에도 롤백하지 않아요 */
    @Transactional(noRollbackFor = BusinessRuleException.class)
    public LoginResult login(String email, String password, String otp, String ip, String device) {
        String e = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        var found = jdbc.sql("""
                SELECT admin_id, password_hash, fail_count, status, otp_secret_encrypted, otp_registered_at,
                       temp_password_expires_at > NOW(3) AS temp_alive, temp_password_expires_at IS NOT NULL AS has_temp
                  FROM admin WHERE login_email = ? AND admin_type = 'ADMIN_TYPE.STAFF' FOR UPDATE""")
                .param(e).query().listOfRows().stream().findFirst();
        if (found.isEmpty()) {
            passwordEncoder.matches(password == null ? "" : password, dummyHash);
            throw new BusinessRuleException(codes.enabled() ? WRONG_CODE : WRONG);
        }
        Map<String, Object> r = found.get();
        long adminId = ((Number) r.get("admin_id")).longValue();
        String status = (String) r.get("status");
        int failCount = ((Number) r.get("fail_count")).intValue();
        if ("ADMIN_STATUS.LOCKED".equals(status) && autoUnlock(adminId) == 1) {   // 30분 지났으면 여기서 바로 풀고 이어서 확인해요
            status = "ADMIN_STATUS.ACTIVE";
            failCount = 0;
        }
        if ("ADMIN_STATUS.LOCKED".equals(status)) {   // [AD-09] 잠김: 비밀번호를 확인하지 않고 같은 말 (맞는지 알려 주면 잠금이 소용없어요)
            passwordEncoder.matches(password == null ? "" : password, dummyHash);
            throw new BusinessRuleException(codes.enabled() ? WRONG_CODE : WRONG);
        }
        boolean pwOk = password != null && r.get("password_hash") != null && passwordEncoder.matches(password, (String) r.get("password_hash"));
        boolean registered = "ADMIN_STATUS.REGISTERED".equals(status);
        // 등록 상태(임시 비밀번호)는 아직 OTP가 없어서 비밀번호만 봐요
        dbSession.set(DbSession.ADMIN_ID, adminId);
        // 비밀번호가 맞을 때만 OTP 칸을 남겨요(재사용 방지, V32). 이미 쓴 코드는 틀린 것으로 봐요
        boolean otpOk = registered || (codes.enabled()
                ? pwOk && codes.verify(adminId, AdminLoginCodes.Purpose.LOGIN, otp)
                : r.get("otp_secret_encrypted") != null && (pwOk
                ? Totp.verifyOnce(jdbc, adminId, crypto.decrypt((byte[]) r.get("otp_secret_encrypted")), otp, Instant.now())
                : Totp.verify(crypto.decrypt((byte[]) r.get("otp_secret_encrypted")), otp, Instant.now())));
        if (!pwOk || !otpOk) fail(adminId, failCount, status);
        if (registered && !truthy(r.get("temp_alive"))) {
            throw new BusinessRuleException("[AD-15] 임시 비밀번호가 만료됐어요(발급 후 24시간). 최고 관리자에게 다시 발급받아 주세요");
        }
        if (!registered && !"ADMIN_STATUS.ACTIVE".equals(status)) {
            throw new BusinessRuleException("사용할 수 없는 계정이에요 (정지 또는 퇴사)");
        }

        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String by = "ADMIN:" + adminId;
        jdbc.sql("""
                INSERT INTO admin_session (admin_id, session_token_hash, device_name, ip_hash, ip_masked, is_allowed_ip,
                                           mfa_verified_at, last_activity_at, expires_at, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, IF(?, NULL, NOW(3)), NOW(3), NOW(3) + INTERVAL ? HOUR, ?, ?)""")
                .params(adminId, tokenHash(token), device, crypto.hash("ip:" + ip), maskIp(ip), allowedIps.allows(ip) ? 1 : 0,
                        registered, SESSION_HOURS, by, by)
                .update();
        long sessionId = jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
        dbSession.set(DbSession.ADMIN_SESSION_ID, sessionId);
        dbSession.set(DbSession.ADMIN_IP_MASKED, maskIp(ip));
        jdbc.sql("UPDATE admin SET fail_count = 0, last_login_at = IF(?, last_login_at, NOW(3)), updated_by = ? WHERE admin_id = ?")
                .params(registered, by, adminId).update();
        return new LoginResult(adminId, token, registered ? Stage.SETUP : Stage.DONE);
    }

    /**
     * 틀림 1번 기록 → 5번이면 잠금(AD-09). 항상 예외로 끝나요.
     * 잠그는 것은 "사용" 계정만이에요(정지·퇴사 계정이 잠금이 됐다가 자동 해제로 "사용"이 되면 안 돼서)
     */
    private void fail(long adminId, int failCount, String status) {
        int fails = failCount + 1;
        boolean lock = fails >= FAIL_LIMIT && "ADMIN_STATUS.ACTIVE".equals(status);
        jdbc.sql("""
                UPDATE admin SET fail_count = ?, status = IF(?, 'ADMIN_STATUS.LOCKED', status), locked_at = IF(?, NOW(3), locked_at),
                       updated_by = 'SYSTEM' WHERE admin_id = ?""")
                .params(Math.min(fails, FAIL_LIMIT), lock, lock, adminId).update();
        if (lock) notifyLocked(adminId);
        throw new BusinessRuleException(codes.enabled() ? WRONG_CODE : WRONG);
    }

    /**
     * 잠긴 지 30분 지난 계정을 풀어요(24시간 안 3번째 잠금부터는 제외 = 최고 관리자만). targetId가 null이면 전부(1분 정기 작업).
     * 감사 로그에는 시스템 계정 + 사유 "자동 잠금 해제"로 남아요. 푼 계정 수를 돌려줘요
     */
    @Transactional
    public int autoUnlock(Long targetId) {
        List<Long> ids = jdbc.sql("SELECT a.admin_id FROM admin a WHERE a.admin_type = 'ADMIN_TYPE.STAFF' AND a.status = 'ADMIN_STATUS.LOCKED'"
                        + " AND a.locked_at <= NOW(3) - INTERVAL :m MINUTE AND " + LOCKS_IN_DAY + " < :n"
                        + (targetId == null ? "" : " AND a.admin_id = :id") + " FOR UPDATE")
                .param("m", lockMinutes).param("n", MANUAL_UNLOCK_FROM).param("id", targetId == null ? 0L : targetId)
                .query(Long.class).list();
        if (ids.isEmpty()) return 0;
        long system = jdbc.sql("SELECT admin_id FROM admin WHERE system_job_code = 'SYSTEM'").query(Long.class).single();
        dbSession.set(DbSession.ADMIN_ID, system);
        dbSession.set(DbSession.AUDIT_REASON, "자동 잠금 해제: 잠긴 지 " + LOCK_MINUTES + "분 지남 (AD-09)");
        int n = jdbc.sql("""
                UPDATE admin SET status = 'ADMIN_STATUS.ACTIVE', fail_count = 0, locked_at = NULL, updated_by = 'SYSTEM:JOB'
                 WHERE admin_id IN (:ids) AND status = 'ADMIN_STATUS.LOCKED'""").param("ids", ids).update();
        dbSession.set(DbSession.AUDIT_REASON, null);
        return n;
    }

    /** 관리자 계정 화면: 자동으로 풀리는 시각 (최고 관리자만 풀 수 있으면 NULL). 별칭 a = admin */
    public String autoUnlockAtSql() {
        return "IF(a.status = 'ADMIN_STATUS.LOCKED' AND " + LOCKS_IN_DAY + " < " + MANUAL_UNLOCK_FROM
                + ", a.locked_at + INTERVAL " + lockMinutes + " MINUTE, NULL)";
    }

    /**
     * 잠기면 그 계정과 사용 중인 최고 관리자에게 메일로 알려요(누가 시도하는지 바로 알게). 메일이 실패해도 잠금은 그대로 남겨요
     */
    private void notifyLocked(long adminId) {
        try {
            var row = jdbc.sql("SELECT a.login_email, a.admin_name, DATE_FORMAT(a.locked_at, '%Y-%m-%d %H:%i') AS at, " + LOCKS_IN_DAY
                    + " AS locks FROM admin a WHERE a.admin_id = ?").param(adminId).query().singleRow();
            int locks = ((Number) row.get("locks")).intValue();
            boolean manual = locks >= MANUAL_UNLOCK_FROM;
            String email = (String) row.get("login_email");
            var to = new java.util.LinkedHashSet<String>();
            to.add(email);
            to.addAll(jdbc.sql("""
                    SELECT a.login_email FROM admin a JOIN admin_role r ON r.role_id = a.role_id
                     WHERE a.admin_type = 'ADMIN_TYPE.STAFF' AND a.status = 'ADMIN_STATUS.ACTIVE' AND r.is_super_admin = 1
                       AND r.status = 'USE_STATUS.ACTIVE' AND a.login_email IS NOT NULL""").query(String.class).list());
            String subject = "관리자 계정 잠김: " + row.get("admin_name");
            String body = row.get("admin_name") + "(" + com.fashionshop.customer.CustomerAccountService.maskEmail(email) + ") 계정이 비밀번호·인증번호를 "
                    + FAIL_LIMIT + "번 틀려서 " + row.get("at") + "에 잠겼어요. (24시간 안 " + locks + "번째 잠금)\n"
                    + (manual ? "자동으로 풀리지 않아요. 최고 관리자가 \"관리자 계정\" 화면에서 풀어 줘야 해요.\n"
                              : LOCK_MINUTES + "분 뒤 자동으로 풀려요. 24시간 안에 " + MANUAL_UNLOCK_FROM + "번째로 잠기면 최고 관리자만 풀 수 있어요.\n")
                    + "직접 틀린 게 아니라면 누군가 이 계정으로 로그인을 시도하고 있어요. 비밀번호를 바꾸고 접속 기록을 확인해 주세요.";
            for (String t : to) mailer.sendAdminNotice(t, subject, body);
        } catch (RuntimeException e) {
            log.warn("관리자 잠금 알림 메일 실패 (admin {}): {}", adminId, e.getMessage());
        }
    }

    /**
     * 인증번호 받기 결과. needed = false면 임시 비밀번호(첫 설정) 로그인이라 번호 없이 들어가요.
     * 번호는 응답에 담지 않고 관리자 이메일(데모: Mailpit 메일함)로만 보내요 (2026-12-24 보안 점검: 화면에 보이면 2단계 확인이 아니에요)
     */
    public record CodeIssued(boolean needed, int expiresInSeconds) {
    }

    /** 데모 로그인 1단계: 이메일·비밀번호가 맞으면 인증번호 발급 (비밀번호가 틀리면 로그인 실패와 똑같이 세요) */
    @Transactional(noRollbackFor = BusinessRuleException.class)
    public CodeIssued requestLoginCode(String email, String password) {
        if (!codes.enabled()) throw new BusinessRuleException("OTP 앱으로 로그인하는 서버예요");
        String e = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        var found = jdbc.sql("""
                SELECT admin_id, password_hash, fail_count, status FROM admin
                 WHERE login_email = ? AND admin_type = 'ADMIN_TYPE.STAFF' FOR UPDATE""").param(e).query().listOfRows().stream().findFirst();
        if (found.isEmpty()) {
            passwordEncoder.matches(password == null ? "" : password, dummyHash);
            throw new BusinessRuleException(WRONG_CODE);
        }
        Map<String, Object> r = found.get();
        long adminId = ((Number) r.get("admin_id")).longValue();
        String status = (String) r.get("status");
        int failCount = ((Number) r.get("fail_count")).intValue();
        if ("ADMIN_STATUS.LOCKED".equals(status) && autoUnlock(adminId) == 1) {
            status = "ADMIN_STATUS.ACTIVE";
            failCount = 0;
        }
        if ("ADMIN_STATUS.LOCKED".equals(status)) {   // [AD-09] 잠김: 로그인과 같은 말
            passwordEncoder.matches(password == null ? "" : password, dummyHash);
            throw new BusinessRuleException(WRONG_CODE);
        }
        boolean registered = "ADMIN_STATUS.REGISTERED".equals(status);
        boolean pwOk = password != null && r.get("password_hash") != null && passwordEncoder.matches(password, (String) r.get("password_hash"));
        dbSession.set(DbSession.ADMIN_ID, adminId);
        if (!pwOk) fail(adminId, failCount, status);
        if (registered) return new CodeIssued(false, 0);
        if (!"ADMIN_STATUS.ACTIVE".equals(status)) throw new BusinessRuleException("사용할 수 없는 계정이에요 (정지 또는 퇴사)");
        mailer.sendAdminCode(e, "로그인", codes.issue(adminId, AdminLoginCodes.Purpose.LOGIN));
        return new CodeIssued(true, AdminLoginCodes.VALID_SECONDS);
    }

    /** 데모: 개인정보 보기 전 재인증용 인증번호 */
    public CodeIssued requestReverifyCode(ActiveAdmin admin) {
        if (!codes.enabled()) throw new BusinessRuleException("OTP 앱으로 확인하는 서버예요");
        String email = jdbc.sql("SELECT login_email FROM admin WHERE admin_id = ?").param(admin.adminId()).query(String.class).single();
        mailer.sendAdminCode(email, "재인증", codes.issue(admin.adminId(), AdminLoginCodes.Purpose.REVERIFY));
        return new CodeIssued(true, AdminLoginCodes.VALID_SECONDS);
    }

    /** OTP 또는 CODE (화면이 입력 칸 이름을 고르려고) */
    public String loginMode() {
        return codes.enabled() ? "CODE" : "OTP";
    }

    /** 쿠키 토큰 → 살아 있는 관리자 세션. 30분 쉬었거나 8시간이 지났으면 만료로 바꾸고 비어 있어요 */
    @Transactional
    public Optional<ActiveAdmin> check(String token) {
        if (token == null || token.isBlank() || token.length() > 100) return Optional.empty();
        var found = jdbc.sql("""
                SELECT s.admin_session_id, s.admin_id, s.is_allowed_ip,
                       s.mfa_verified_at > NOW(3) - INTERVAL 10 MINUTE AS mfa_recent,
                       s.expires_at > NOW(3) AND s.last_activity_at > NOW(3) - INTERVAL ? MINUTE AS alive,
                       s.last_activity_at < NOW(3) - INTERVAL 1 MINUTE AS touch,
                       a.status, r.role_code, r.is_super_admin, r.role_id
                  FROM admin_session s JOIN admin a ON a.admin_id = s.admin_id
                  LEFT JOIN admin_role r ON r.role_id = a.role_id AND r.status = 'USE_STATUS.ACTIVE'
                 WHERE s.session_token_hash = ? AND s.status = 'ADMIN_SESSION_STATUS.ACTIVE'""")
                .params(IDLE_MINUTES, tokenHash(token)).query().listOfRows().stream().findFirst();
        if (found.isEmpty()) return Optional.empty();
        var r = found.get();
        long sessionId = ((Number) r.get("admin_session_id")).longValue();
        long adminId = ((Number) r.get("admin_id")).longValue();
        String status = (String) r.get("status");
        boolean setup = "ADMIN_STATUS.REGISTERED".equals(status);
        if (!truthy(r.get("alive")) || !(setup || "ADMIN_STATUS.ACTIVE".equals(status)) || r.get("role_code") == null) {
            jdbc.sql("""
                    UPDATE admin_session SET status = 'ADMIN_SESSION_STATUS.EXPIRED', ended_at = NOW(3), updated_by = 'SYSTEM'
                     WHERE admin_session_id = ?""").param(sessionId).update();
            return Optional.empty();
        }
        if (truthy(r.get("touch"))) {   // 활동 기록은 1분에 한 번만 (요청마다 쓰지 않게)
            jdbc.sql("UPDATE admin_session SET last_activity_at = NOW(3), updated_by = ? WHERE admin_session_id = ?")
                    .params("ADMIN:" + adminId, sessionId).update();
        }
        return Optional.of(new ActiveAdmin(adminId, sessionId, (String) r.get("role_code"), truthy(r.get("is_super_admin")),
                setup, truthy(r.get("is_allowed_ip")), truthy(r.get("mfa_recent")), permissionsOf(((Number) r.get("role_id")).longValue())));
    }

    /**
     * 역할이 지금 가진 권한 → 한도 (AD-39). (역할, 권한)마다 시작이 지난 최신 행이 "부여"이고 권한 기준이 사용 중인 것만.
     * 역할 사용 여부는 위 조회(r.status)가 이미 걸러요
     */
    public java.util.Map<String, java.math.BigDecimal> permissionsOf(long roleId) {
        java.util.Map<String, java.math.BigDecimal> m = new java.util.LinkedHashMap<>();
        jdbc.sql("""
                SELECT p.permission_code, rp.limit_value
                  FROM admin_role_permission rp JOIN admin_permission p ON p.permission_id = rp.permission_id
                 WHERE rp.role_id = ? AND p.status = 'USE_STATUS.ACTIVE' AND rp.status = 'ROLE_PERMISSION_STATUS.GRANTED'
                   AND rp.start_at = (SELECT MAX(x.start_at) FROM admin_role_permission x
                                       WHERE x.role_id = rp.role_id AND x.permission_id = rp.permission_id AND x.start_at <= NOW(3))""")
                .param(roleId).query().listOfRows()
                .forEach(x -> m.put((String) x.get("permission_code"),
                        x.get("limit_value") == null ? java.math.BigDecimal.ZERO : new java.math.BigDecimal(x.get("limit_value").toString())));
        return java.util.Collections.unmodifiableMap(m);
    }

    /** 개인정보 보기 전 재인증 (최근 10분 안에 OTP를 넣었어야 해요). 맞으면 세션의 마지막 2단계 인증 일시를 지금으로 */
    @Transactional
    public void reverify(ActiveAdmin admin, String otp) {
        if (codes.enabled()) {
            if (!codes.verify(admin.adminId(), AdminLoginCodes.Purpose.REVERIFY, otp)) {
                throw new BusinessRuleException("인증번호가 맞지 않아요. [인증번호 받기]로 새 번호를 받아 주세요");
            }
            jdbc.sql("UPDATE admin_session SET mfa_verified_at = NOW(3), updated_by = ? WHERE admin_session_id = ?")
                    .params("ADMIN:" + admin.adminId(), admin.sessionId()).update();
            return;
        }
        byte[] enc = jdbc.sql("SELECT otp_secret_encrypted FROM admin WHERE admin_id = ?").param(admin.adminId())
                .query(byte[].class).single();
        if (enc == null || !Totp.verifyOnce(jdbc, admin.adminId(), crypto.decrypt(enc), otp, Instant.now())) {
            throw new BusinessRuleException("OTP 코드가 맞지 않아요(이미 쓴 코드는 다시 쓸 수 없어요. 다음 코드를 기다려 주세요)");
        }
        jdbc.sql("UPDATE admin_session SET mfa_verified_at = NOW(3), updated_by = ? WHERE admin_session_id = ?")
                .params("ADMIN:" + admin.adminId(), admin.sessionId()).update();
    }

    @Transactional
    public void logout(String token) {
        if (token == null || token.isBlank()) return;
        jdbc.sql("""
                UPDATE admin_session SET status = 'ADMIN_SESSION_STATUS.LOGGED_OUT', ended_at = NOW(3), updated_by = CONCAT('ADMIN:', admin_id)
                 WHERE session_token_hash = ? AND status = 'ADMIN_SESSION_STATUS.ACTIVE'""").param(tokenHash(token)).update();
    }

    /** 내 정보 (화면 머리글용) */
    public record Me(long adminId, String email, String name, String roleCode, String roleName, boolean superAdmin,
                     boolean setup, boolean allowedIp, java.util.List<String> permissions) {
    }

    @Transactional(readOnly = true)
    public Me me(ActiveAdmin a) {
        return jdbc.sql("""
                SELECT a.admin_id, a.login_email, a.admin_name, r.role_code, r.role_name
                  FROM admin a JOIN admin_role r ON r.role_id = a.role_id WHERE a.admin_id = ?""")
                .param(a.adminId())
                .query((rs, i) -> new Me(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        a.superAdmin(), a.setup(), a.allowedIp(),
                        a.permissions() == null ? java.util.List.of() : java.util.List.copyOf(a.permissions().keySet())))
                .single();
    }

    private String tokenHash(String token) {
        return crypto.hash("admin-session:" + token);
    }

    static boolean truthy(Object v) {
        return v != null && (v instanceof Boolean b ? b : ((Number) v).intValue() != 0);
    }

    /** IPv4 앞 2자리만, IPv6 앞 2묶음만 */
    public static String maskIp(String ip) {
        if (ip == null || ip.isBlank()) return "*";
        if (ip.contains(".") && !ip.contains(":")) {
            String[] p = ip.split("\\.");
            return p.length == 4 ? p[0] + "." + p[1] + ".*.*" : "*";
        }
        String[] p = ip.split(":");
        return p.length >= 2 ? p[0] + ":" + p[1] + ":*" : "*";
    }
}
