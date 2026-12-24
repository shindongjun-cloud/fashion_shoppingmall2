package com.fashionshop.customer;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 회원 로그인 세션 (세션 테이블, docs/design/reduced/01-customer.md 6번).
 * - 쿠키에는 무작위 토큰 원문, DB에는 그 검색값(HMAC)만 저장해요. DB가 새어도 남의 로그인을 가로챌 수 없어요.
 * - 로그인 상태 유지: 30일(쓸 때마다 하루 한 번 연장), 아니면 12시간 고정 (C-30)
 * - 자체 로그인 10번 실패 → 잠금 (C-27)
 */
@Service
public class CustomerSessionService {

    public static final int REMEMBER_DAYS = 30;
    public static final int SESSION_HOURS = 12;
    public static final int LOGIN_FAIL_LIMIT = 10;
    /**
     * 실패하면 언제나 이 한 가지 말이에요: 아이디 없음·비밀번호 틀림·잠김을 구별하지 않아요.
     * 2026-12-24 보안 점검 V3: 횟수(1/10)나 "잠겼어요"를 따로 보여 주면 있는 아이디를 골라낼 수 있고,
     * 잠긴 뒤에도 비밀번호가 맞는지 알려 주면 잠금이 소용없어요. 잠금은 비밀번호 재설정으로 풀려요
     */
    static final String WRONG = "아이디 또는 비밀번호가 틀렸어요. " + LOGIN_FAIL_LIMIT + "번 틀리면 잠기고, 잠기면 비밀번호 재설정으로 풀 수 있어요";

    /** 로그인 결과: 쿠키에 넣을 토큰 원문과 쿠키 유지 시간(초, 상태 유지가 아니면 null = 브라우저를 닫으면 사라짐) */
    public record LoginResult(long memberId, String token, Long cookieMaxAgeSeconds) {
    }

    /** 요청마다 확인한 로그인 정보. extendedMaxAgeSeconds가 있으면 쿠키도 다시 내려 연장해요 */
    public record ActiveSession(long memberId, long sessionId, Long extendedMaxAgeSeconds) {
    }

    private final JdbcClient jdbc;
    private final CryptoService crypto;
    private final PasswordEncoder passwordEncoder;
    private final SecureRandom random = new SecureRandom();
    /** 없는 아이디도 비밀번호 확인과 비슷한 시간이 걸리게 하려고 쓰는 가짜 해시 (응답 시간으로 아이디가 있는지 알아내지 못하게) */
    private final String dummyHash;

    private final MemberNotifier notifier;

    public CustomerSessionService(JdbcClient jdbc, CryptoService crypto, PasswordEncoder passwordEncoder, MemberNotifier notifier) {
        this.notifier = notifier;
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.passwordEncoder = passwordEncoder;
        this.dummyHash = passwordEncoder.encode("dummy-password-for-timing");
    }

    /**
     * 자체 아이디 로그인. 틀리면 실패 횟수를 남겨야 해서 BusinessRuleException에도 롤백하지 않아요.
     * 안내 문구: 아이디 없음·비밀번호 틀림·잠김은 모두 같은 말(WRONG). 정지는 비밀번호가 맞았을 때만 따로 알려요.
     */
    @Transactional(noRollbackFor = BusinessRuleException.class)
    public LoginResult login(String loginId, String password, boolean remember, String ipMasked) {
        String id = loginId == null ? "" : loginId.trim().toLowerCase(Locale.ROOT);
        var row = jdbc.sql("""
                SELECT l.login_method_id, l.member_id, l.password_hash, l.fail_count, l.status, m.status AS member_status
                  FROM login_method l JOIN member m ON m.member_id = l.member_id
                 WHERE l.login_id = ? AND l.login_method_type = 'LOGIN_METHOD_TYPE.OWN' FOR UPDATE""")
                .param(id).query().listOfRows().stream().findFirst();
        if (row.isEmpty()) {
            passwordEncoder.matches(password == null ? "" : password, dummyHash);
            throw new BusinessRuleException(WRONG);
        }
        var r = row.get();
        long methodId = ((Number) r.get("login_method_id")).longValue();
        long memberId = ((Number) r.get("member_id")).longValue();
        boolean ok = password != null && passwordEncoder.matches(password, (String) r.get("password_hash"));
        if ("LOGIN_METHOD_STATUS.LOCKED".equals(r.get("status"))) {
            throw new BusinessRuleException(WRONG);   // [C-27] 잠김: 비밀번호가 맞아도 같은 말 (맞는지 알려 주면 잠근 뒤에도 계속 맞혀 볼 수 있어요)
        }
        if (!ok) {
            int fails = ((Number) r.get("fail_count")).intValue() + 1;
            boolean lock = fails >= LOGIN_FAIL_LIMIT;
            jdbc.sql("""
                    UPDATE login_method SET fail_count = ?, status = IF(?, 'LOGIN_METHOD_STATUS.LOCKED', status), updated_by = 'SYSTEM'
                     WHERE login_method_id = ?""").params(Math.min(fails, LOGIN_FAIL_LIMIT), lock, methodId).update();
            throw new BusinessRuleException(WRONG);
        }
        String memberStatus = (String) r.get("member_status");
        if ("MEMBER_STATUS.SUSPENDED".equals(memberStatus)) {
            throw new BusinessRuleException("이용이 정지된 계정이에요. 고객센터로 문의해 주세요");
        }
        if (!"MEMBER_STATUS.ACTIVE".equals(memberStatus) && !"MEMBER_STATUS.WITHDRAW_REQUESTED".equals(memberStatus)) {
            throw new BusinessRuleException(WRONG);
        }
        if (((Number) r.get("fail_count")).intValue() > 0) {
            jdbc.sql("UPDATE login_method SET fail_count = 0, updated_by = ? WHERE login_method_id = ?")
                    .params("CUSTOMER:" + memberId, methodId).update();
        }
        noticeNewPlace(memberId, ipMasked);
        return openSession(memberId, "LOGIN_METHOD_TYPE.OWN", remember, ipMasked);
    }

    /**
     * 새 기기 로그인 알림: 전에 로그인한 적이 있는데, 최근 3개월(세션 보관 기간, C-100) 동안 이 접속 IP(가린 값)로 로그인한 적이 없으면 알려요.
     * 기기 정보는 저장하지 않아서 접속 IP 대역으로 판단해요. 가입 직후 첫 로그인은 알리지 않아요
     */
    private void noticeNewPlace(long memberId, String ipMasked) {
        if (ipMasked == null) return;
        var r = jdbc.sql("""
                SELECT COUNT(*) AS total, SUM(ip_masked = ?) AS same FROM session
                 WHERE customer_id = ? AND session_type = 'SESSION_TYPE.LOGIN' AND created_at > NOW(3) - INTERVAL 3 MONTH""")
                .params(ipMasked, memberId).query().singleRow();
        long total = ((Number) r.get("total")).longValue();
        long same = r.get("same") == null ? 0 : ((Number) r.get("same")).longValue();
        if (total > 0 && same == 0) notifier.record(memberId, "NEW_DEVICE_LOGIN", null, null, "접속 IP " + ipMasked, "CUSTOMER:" + memberId);
    }

    /** 가입 직후 바로 로그인 (상태 유지 안 함) */
    @Transactional
    public LoginResult loginAfterSignup(long memberId, String ipMasked) {
        String type = jdbc.sql("SELECT login_method_type FROM login_method WHERE member_id = ? ORDER BY login_method_id LIMIT 1")
                .param(memberId).query(String.class).single();
        return openSession(memberId, type, false, ipMasked);
    }

    private LoginResult openSession(long memberId, String loginMethodType, boolean remember, String ipMasked) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String by = "CUSTOMER:" + memberId;
        jdbc.sql("""
                INSERT INTO session (customer_id, customer_type, session_type, session_token_hash, is_remember_login,
                                     login_method_type, expires_at, ip_masked, created_by, updated_by)
                VALUES (?, 'CUSTOMER_TYPE.MEMBER', 'SESSION_TYPE.LOGIN', ?, ?, ?,
                        IF(?, NOW(3) + INTERVAL ? DAY, NOW(3) + INTERVAL ? HOUR), ?, ?, ?)""")
                .params(memberId, tokenHash(token), remember ? 1 : 0, loginMethodType,
                        remember, REMEMBER_DAYS, SESSION_HOURS, ipMasked, by, by)
                .update();
        return new LoginResult(memberId, token, remember ? (long) REMEMBER_DAYS * 24 * 3600 : null);
    }

    /**
     * 쿠키 토큰 → 살아 있는 세션. 만료·종료됐거나 회원이 정지·탈퇴면 비어 있어요.
     * 상태 유지 세션은 마지막 연장 뒤 하루가 지났으면 30일을 다시 채워요.
     */
    @Transactional
    public Optional<ActiveSession> check(String token) {
        if (token == null || token.isBlank() || token.length() > 100) return Optional.empty();
        var row = jdbc.sql("""
                SELECT s.session_id, s.customer_id, s.is_remember_login, s.updated_at < NOW(3) - INTERVAL 1 DAY AS stale, m.status
                  FROM session s JOIN member m ON m.member_id = s.customer_id
                 WHERE s.session_token_hash = ? AND s.session_type = 'SESSION_TYPE.LOGIN'
                   AND s.status = 'SESSION_STATUS.ACTIVE' AND s.expires_at > NOW(3)""")
                .param(tokenHash(token)).query().listOfRows().stream().findFirst();
        if (row.isEmpty()) return Optional.empty();
        var r = row.get();
        String status = (String) r.get("status");
        if (!"MEMBER_STATUS.ACTIVE".equals(status) && !"MEMBER_STATUS.WITHDRAW_REQUESTED".equals(status)) return Optional.empty();
        long sessionId = ((Number) r.get("session_id")).longValue();
        long memberId = ((Number) r.get("customer_id")).longValue();
        Long extended = null;
        if (truthy(r.get("is_remember_login")) && truthy(r.get("stale"))) {
            jdbc.sql("UPDATE session SET expires_at = NOW(3) + INTERVAL ? DAY, updated_by = ? WHERE session_id = ?")
                    .params(REMEMBER_DAYS, "CUSTOMER:" + memberId, sessionId).update();
            extended = (long) REMEMBER_DAYS * 24 * 3600;
        }
        return Optional.of(new ActiveSession(memberId, sessionId, extended));
    }

    /** 로그아웃: 세션 종료 (끝난 세션도 3개월 보관, C-100) */
    @Transactional
    public void logout(String token) {
        if (token == null || token.isBlank()) return;
        jdbc.sql("""
                UPDATE session SET status = 'SESSION_STATUS.ENDED', updated_by = CONCAT('CUSTOMER:', customer_id)
                 WHERE session_token_hash = ? AND status = 'SESSION_STATUS.ACTIVE'""").param(tokenHash(token)).update();
    }

    /** 내 정보 (가린 값만) */
    public record Me(long memberId, String nameMasked, String emailMasked, String phoneMasked, String loginId,
                     LocalDateTime joinedAt, boolean marketingAgreed, String status) {
    }

    @Transactional(readOnly = true)
    public Me me(long memberId) {
        return jdbc.sql("""
                SELECT m.member_id, p.name_masked, p.email_masked, p.phone_masked,
                       (SELECT login_id FROM login_method WHERE member_id = m.member_id AND login_method_type = 'LOGIN_METHOD_TYPE.OWN') AS login_id,
                       m.created_at,
                       COALESCE((SELECT c.consent_action_type = 'CONSENT_ACTION_TYPE.AGREE' FROM customer_consent c JOIN terms t USING (terms_id)
                                  WHERE c.customer_id = m.member_id AND t.terms_type = 'TERMS_TYPE.MARKETING'
                                  ORDER BY c.consent_id DESC LIMIT 1), 0) AS marketing,
                       m.status
                  FROM member m JOIN customer_privacy p ON p.customer_id = m.member_id
                 WHERE m.member_id = ?""")
                .param(memberId)
                .query((rs, i) -> new Me(rs.getLong("member_id"), rs.getString("name_masked"), rs.getString("email_masked"),
                        rs.getString("phone_masked"), rs.getString("login_id"), rs.getTimestamp("created_at").toLocalDateTime(),
                        rs.getBoolean("marketing"), rs.getString("status").substring("MEMBER_STATUS.".length())))
                .single();
    }

    private String tokenHash(String token) {
        return crypto.hash("session:" + token);
    }

    private static boolean truthy(Object v) {
        return v != null && (v instanceof Boolean b ? b : ((Number) v).intValue() != 0);
    }

    /** 접속 IP 가리기: IPv4 앞 2자리만 (1.2.*.*), IPv6 앞 2묶음만 */
    public static String maskIp(String ip) {
        if (ip == null || ip.isBlank()) return null;
        if (ip.contains(".") && !ip.contains(":")) {
            String[] p = ip.split("\\.");
            return p.length == 4 ? p[0] + "." + p[1] + ".*.*" : "*";
        }
        String[] p = ip.split(":");
        return p.length >= 2 ? p[0] + ":" + p[1] + ":*" : "*";
    }
}
