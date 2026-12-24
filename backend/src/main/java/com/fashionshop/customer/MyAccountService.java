package com.fashionshop.customer;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.customer.CustomerAccountService.AddressForm;

/**
 * 내 계정 관리 (축소 설계 01-customer):
 * - 비밀번호 변경(지금 비밀번호 확인, 같은 비밀번호 금지, 다른 기기 로그인 끊기)
 * - 휴대폰 변경, 이메일 변경(새 이메일로 받은 코드 확인, C-92·C-94·C-96)
 * - 배송지 목록·수정·삭제·기본 지정(C-38·C-39)
 * - 아이디 찾기(이름 + 이메일 → 가린 아이디), 비밀번호 재설정(아이디 + 이메일 → 코드 → 새 비밀번호, 잠금도 풀림)
 */
@Service
public class MyAccountService {

    static final Pattern PASSWORD = Pattern.compile("^(?=.*[A-Za-z])(?=.*[0-9]).{8,20}$");
    static final Pattern PHONE = Pattern.compile("^01[016789][0-9]{7,8}$");
    static final Pattern ZIP = Pattern.compile("^[0-9]{5}$");
    static final int CODE_FAIL_LIMIT = 5;

    private final JdbcClient jdbc;
    private final CryptoService crypto;
    private final PasswordEncoder passwordEncoder;
    private final CustomerAccountService accounts;
    private final MemberNotifier notifier;
    private final SecureRandom random = new SecureRandom();

    public MyAccountService(JdbcClient jdbc, CryptoService crypto, PasswordEncoder passwordEncoder, CustomerAccountService accounts, MemberNotifier notifier) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.passwordEncoder = passwordEncoder;
        this.accounts = accounts;
        this.notifier = notifier;
    }

    // ================================================================ 비밀번호·휴대폰·이메일

    /** 비밀번호 변경. 지금 쓰는 세션만 남기고 다른 기기 로그인은 끊어요 */
    @Transactional
    public void changePassword(long memberId, long currentSessionId, String current, String next) {
        requireActive(memberId);
        var row = jdbc.sql("""
                SELECT login_method_id, password_hash FROM login_method WHERE member_id = ? AND login_method_type = 'LOGIN_METHOD_TYPE.OWN' FOR UPDATE""")
                .param(memberId).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("소셜 로그인 회원은 비밀번호가 없어요"));
        if (current == null || !passwordEncoder.matches(current, (String) row.get("password_hash"))) {
            throw new BusinessRuleException("지금 비밀번호가 맞지 않아요");
        }
        checkNewPassword(next, (String) row.get("password_hash"));
        String by = "CUSTOMER:" + memberId;
        jdbc.sql("UPDATE login_method SET password_hash = ?, password_changed_at = NOW(3), updated_by = ? WHERE login_method_id = ?")
                .params(passwordEncoder.encode(next), by, row.get("login_method_id")).update();
        jdbc.sql("""
                UPDATE session SET status = 'SESSION_STATUS.REVOKED', updated_by = ?
                 WHERE customer_id = ? AND status = 'SESSION_STATUS.ACTIVE' AND session_id <> ?""").params(by, memberId, currentSessionId).update();
        notifier.record(memberId, "PASSWORD_CHANGED", null, null, "비밀번호 변경", by);
    }

    private void checkNewPassword(String next, String oldHash) {
        if (next == null || !PASSWORD.matcher(next).matches()) throw new BusinessRuleException("새 비밀번호는 영문과 숫자를 섞어 8~20자로 적어 주세요");
        if (oldHash != null && passwordEncoder.matches(next, oldHash)) throw new BusinessRuleException("지금 쓰는 비밀번호와 다르게 정해 주세요");
    }

    @Transactional
    public void changePhone(long memberId, String phone) {
        changePhone(memberId, phone, () -> { });
    }

    /** 휴대폰 변경. verified = 휴대폰 인증 사용(같은 거래 안, 실패하면 변경도 취소) */
    @Transactional
    public void changePhone(long memberId, String phone, Runnable verified) {
        requireActive(memberId);
        String digits = phone == null ? "" : phone.replaceAll("[^0-9]", "");
        if (!PHONE.matcher(digits).matches()) throw new BusinessRuleException("휴대폰 번호 형식이 아니에요 (예: 010-1234-5678)");
        verified.run();
        String by = "CUSTOMER:" + memberId;
        jdbc.sql("UPDATE customer_privacy SET phone_encrypted = ?, phone_hash = ?, phone_masked = ?, updated_by = ? WHERE customer_id = ?")
                .params(crypto.encrypt(CustomerAccountService.formatPhone(digits)), crypto.hash(digits), CustomerAccountService.maskPhone(digits), by, memberId)
                .update();
    }

    public record CodeSent(long verificationId, String code) {
    }

    /** 이메일 변경 1단계: 새 이메일로 코드 (같은 이메일을 쓰는 회원이 있으면 막아요, C-96) */
    @Transactional
    public CodeSent requestEmailChange(long memberId, String newEmail) {
        requireActive(memberId);
        String email = CustomerAccountService.normalizeEmail(newEmail);
        String hash = accounts.emailHash(email);
        // 다른 회원이 쓰는 이메일인지는 코드를 확인한 뒤(그 메일 주인일 때)만 알려요. 먼저 알려 주면 남의 이메일이 가입됐는지 알아낼 수 있어요 (2026-12-24 보안 점검)
        recentGuard(hash, "EMAIL_CHANGE");
        String code = newCode(hash, "EMAIL_CHANGE", memberId);
        return new CodeSent(lastId(), code);
    }

    /** 이메일 변경 2단계: 코드 확인 → 개인정보의 이메일 바꾸기 */
    @Transactional(noRollbackFor = BusinessRuleException.class)
    public void confirmEmailChange(long memberId, long verificationId, String newEmail, String code) {
        String email = CustomerAccountService.normalizeEmail(newEmail);
        String hash = accounts.emailHash(email);
        checkCode(verificationId, hash, "EMAIL_CHANGE", memberId, code);
        if (emailTaken(hash, memberId)) throw new BusinessRuleException("이미 다른 회원이 쓰는 이메일이에요");
        String by = "CUSTOMER:" + memberId;
        try {
            jdbc.sql("UPDATE customer_privacy SET email_encrypted = ?, email_hash = ?, email_masked = ?, updated_by = ? WHERE customer_id = ?")
                    .params(crypto.encrypt(email), hash, CustomerAccountService.maskEmail(email), by, memberId).update();
        } catch (DuplicateKeyException e) {
            throw new BusinessRuleException("이미 다른 회원이 쓰는 이메일이에요");
        }
        done(verificationId, by);
    }

    private boolean emailTaken(String hash, long memberId) {
        return jdbc.sql("""
                SELECT COUNT(*) FROM customer_privacy WHERE email_hash = ? AND customer_type = 'CUSTOMER_TYPE.MEMBER'
                   AND status = 'PRIVACY_STATUS.KEPT' AND customer_id <> ?""").params(hash, memberId).query(Long.class).single() > 0;
    }

    // ================================================================ 아이디 찾기·비밀번호 재설정 (로그인 전)

    /** 아이디 찾기: 이름 + 이메일이 맞으면 가린 아이디. 없으면 같은 모양의 안내 (회원인지 알려 주지 않으려고 메일로도 보내요) */
    @Transactional(readOnly = true)
    public Optional<String> findLoginId(String name, String email) {
        String n = name == null ? "" : name.strip();
        String e;
        try {
            e = CustomerAccountService.normalizeEmail(email);
        } catch (BusinessRuleException ex) {
            return Optional.empty();
        }
        return jdbc.sql("""
                SELECT p.name_encrypted, l.login_id FROM customer_privacy p
                  JOIN member m ON m.member_id = p.customer_id
                  JOIN login_method l ON l.member_id = m.member_id AND l.login_method_type = 'LOGIN_METHOD_TYPE.OWN'
                 WHERE p.email_hash = ? AND p.status = 'PRIVACY_STATUS.KEPT' AND m.status IN ('MEMBER_STATUS.ACTIVE', 'MEMBER_STATUS.WITHDRAW_REQUESTED')""")
                .param(accounts.emailHash(e)).query().listOfRows().stream()
                .filter(r -> n.equals(crypto.decrypt((byte[]) r.get("name_encrypted"))))
                .map(r -> maskLoginId((String) r.get("login_id"))).findFirst();
    }

    static String maskLoginId(String id) {
        if (id.length() <= 4) return id.charAt(0) + "*".repeat(id.length() - 1);
        return id.substring(0, 2) + "*".repeat(id.length() - 4) + id.substring(id.length() - 2);
    }

    /** 재설정에서 무엇이 틀렸든 같은 말 (회원인지, 코드를 받았는지 알려 주지 않으려고) */
    static final String RESET_FAIL = "아이디·이메일·확인 코드 중 맞지 않는 것이 있거나 시간이 지났어요. 확인하고 코드를 다시 받아 주세요";

    /**
     * 비밀번호 재설정 1단계: 아이디 + 이메일이 맞으면 코드를 보내요(돌려준 값이 있으면 보내요).
     * 안 맞거나 1분 안에 다시 눌러도 조용히 빈 값 → 화면 응답은 똑같아요 (2026-12-24 보안 점검 V3)
     */
    @Transactional
    public Optional<CodeSent> requestPasswordReset(String loginId, String email) {
        var target = resetTarget(loginId, email);
        if (target.isEmpty()) return Optional.empty();
        String hash = target.get().emailHash();
        if (sentRecently(hash, "PASSWORD_RESET")) return Optional.empty();
        String code = newCode(hash, "PASSWORD_RESET", target.get().memberId());
        return Optional.of(new CodeSent(lastId(), code));
    }

    private record ResetTarget(long memberId, String emailHash) {
    }

    private Optional<ResetTarget> resetTarget(String loginId, String email) {
        String id = loginId == null ? "" : loginId.strip().toLowerCase(java.util.Locale.ROOT);
        String e;
        try {
            e = CustomerAccountService.normalizeEmail(email);
        } catch (BusinessRuleException ex) {
            return Optional.empty();
        }
        String hash = accounts.emailHash(e);
        return jdbc.sql("""
                SELECT m.member_id FROM login_method l JOIN member m ON m.member_id = l.member_id
                  JOIN customer_privacy p ON p.customer_id = m.member_id
                 WHERE l.login_id = ? AND l.login_method_type = 'LOGIN_METHOD_TYPE.OWN' AND p.email_hash = ?
                   AND m.status IN ('MEMBER_STATUS.ACTIVE', 'MEMBER_STATUS.WITHDRAW_REQUESTED')""").params(id, hash).query(Long.class).optional()
                .map(m -> new ResetTarget(m, hash));
    }

    /**
     * 비밀번호 재설정 2단계: 아이디 + 이메일 + 코드 + 새 비밀번호 → 바꾸고, 로그인 잠금 풀고, 모든 세션 끊기.
     * 인증ID는 화면에 주지 않아요: 아이디·이메일로 그 회원의 대기 중 코드를 찾아요. 틀린 곳이 어디든 RESET_FAIL 한 가지 말이에요
     */
    @Transactional(noRollbackFor = BusinessRuleException.class)
    public void resetPassword(String loginId, String email, String code, String next) {
        ResetTarget t = resetTarget(loginId, email).orElseThrow(() -> new BusinessRuleException(RESET_FAIL));
        String hash = t.emailHash();
        long memberId = t.memberId();
        long verificationId = jdbc.sql("""
                SELECT email_verification_id FROM email_verification
                 WHERE email_hash = ? AND member_id = ? AND verification_purpose_type = 'VERIFICATION_PURPOSE_TYPE.PASSWORD_RESET'
                   AND status = 'EMAIL_VERIFICATION_STATUS.PENDING' ORDER BY email_verification_id DESC LIMIT 1""")
                .params(hash, memberId).query(Long.class).optional().orElseThrow(() -> new BusinessRuleException(RESET_FAIL));
        try {
            checkCode(verificationId, hash, "PASSWORD_RESET", memberId, code);
        } catch (BusinessRuleException e) {
            throw new BusinessRuleException(RESET_FAIL);   // 실패 횟수는 checkCode가 이미 남겼어요(5번이면 무효)
        }
        String oldHash = jdbc.sql("SELECT password_hash FROM login_method WHERE member_id = ? AND login_method_type = 'LOGIN_METHOD_TYPE.OWN' FOR UPDATE")
                .param(memberId).query(String.class).single();
        checkNewPassword(next, oldHash);
        String by = "CUSTOMER:" + memberId;
        jdbc.sql("""
                UPDATE login_method SET password_hash = ?, password_changed_at = NOW(3), fail_count = 0, status = 'LOGIN_METHOD_STATUS.ACTIVE', updated_by = ?
                 WHERE member_id = ? AND login_method_type = 'LOGIN_METHOD_TYPE.OWN'""").params(passwordEncoder.encode(next), by, memberId).update();
        jdbc.sql("UPDATE session SET status = 'SESSION_STATUS.REVOKED', updated_by = ? WHERE customer_id = ? AND status = 'SESSION_STATUS.ACTIVE'")
                .params(by, memberId).update();
        done(verificationId, by);
        notifier.record(memberId, "PASSWORD_CHANGED", null, null, "비밀번호 재설정", by);
    }

    // ================================================================ 인증 코드 도우미 (가입 코드와 같은 규칙: 10분, 5번 실패 무효, 대기 1개)

    private void recentGuard(String hash, String purpose) {
        if (sentRecently(hash, purpose)) {
            throw new BusinessRuleException("인증 코드는 1분에 한 번만 받을 수 있어요. 잠시 뒤에 다시 눌러 주세요");
        }
    }

    private boolean sentRecently(String hash, String purpose) {
        return jdbc.sql("""
                SELECT COUNT(*) FROM email_verification WHERE email_hash = ? AND verification_purpose_type = ? AND created_at > NOW(3) - INTERVAL 1 MINUTE""")
                .params(hash, "VERIFICATION_PURPOSE_TYPE." + purpose).query(Long.class).single() > 0;
    }

    private String newCode(String hash, String purpose, long memberId) {
        String type = "VERIFICATION_PURPOSE_TYPE." + purpose;
        jdbc.sql("""
                UPDATE email_verification SET status = 'EMAIL_VERIFICATION_STATUS.INVALID', updated_by = 'SYSTEM'
                 WHERE email_hash = ? AND verification_purpose_type = ? AND status = 'EMAIL_VERIFICATION_STATUS.PENDING'""").params(hash, type).update();
        String code = String.format("%06d", random.nextInt(1_000_000));
        jdbc.sql("""
                INSERT INTO email_verification (member_id, email_hash, verification_purpose_type, code_hash, expires_at, created_by, updated_by)
                VALUES (?, ?, ?, ?, NOW(3) + INTERVAL 10 MINUTE, 'SYSTEM', 'SYSTEM')""")
                .params(memberId, hash, type, crypto.hash("account-code:" + hash + ":" + code)).update();
        return code;
    }

    private void checkCode(long verificationId, String hash, String purpose, long memberId, String code) {
        Map<String, Object> row = jdbc.sql("""
                SELECT email_hash, code_hash, status, fail_count, member_id, expires_at > NOW(3) AS alive FROM email_verification
                 WHERE email_verification_id = ? AND verification_purpose_type = ? FOR UPDATE""")
                .params(verificationId, "VERIFICATION_PURPOSE_TYPE." + purpose).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("인증 정보를 찾을 수 없어요. 코드를 다시 받아 주세요"));
        if (!hash.equals(row.get("email_hash")) || row.get("member_id") == null || ((Number) row.get("member_id")).longValue() != memberId) {
            throw new BusinessRuleException("인증한 이메일이 아니에요. 코드를 다시 받아 주세요");
        }
        if (!"EMAIL_VERIFICATION_STATUS.PENDING".equals(row.get("status"))) throw new BusinessRuleException("이미 쓴 인증이거나 무효가 된 인증이에요. 코드를 다시 받아 주세요");
        if (((Number) row.get("alive")).intValue() == 0) throw new BusinessRuleException("인증 시간(10분)이 지났어요. 코드를 다시 받아 주세요");
        if (!crypto.hash("account-code:" + hash + ":" + (code == null ? "" : code.strip())).equals(row.get("code_hash"))) {
            int fails = ((Number) row.get("fail_count")).intValue() + 1;
            jdbc.sql("""
                    UPDATE email_verification SET fail_count = ?, status = IF(? >= ?, 'EMAIL_VERIFICATION_STATUS.INVALID', status), updated_by = 'SYSTEM'
                     WHERE email_verification_id = ?""").params(fails, fails, CODE_FAIL_LIMIT, verificationId).update();
            throw new BusinessRuleException(fails >= CODE_FAIL_LIMIT ? "코드를 " + CODE_FAIL_LIMIT + "번 틀려서 인증이 무효가 됐어요. 코드를 다시 받아 주세요"
                    : "인증 코드가 틀렸어요 (" + fails + "/" + CODE_FAIL_LIMIT + ")");
        }
    }

    private void done(long verificationId, String by) {
        jdbc.sql("UPDATE email_verification SET status = 'EMAIL_VERIFICATION_STATUS.DONE', updated_by = ? WHERE email_verification_id = ?")
                .params(by, verificationId).update();
    }

    // ================================================================ 배송지

    public record Address(int addressSeq, String alias, String recipientName, String recipientPhone, String zipCode, String roadAddress,
                          String detailAddress, String deliveryRequest, boolean isDefault) {
    }

    @Transactional(readOnly = true)
    public List<Address> addresses(long memberId) {
        return jdbc.sql("""
                SELECT address_seq, address_alias, recipient_name_encrypted, recipient_phone_encrypted, zip_code, road_address,
                       detail_address_encrypted, delivery_request_encrypted, is_default
                  FROM member_address WHERE member_id = ? ORDER BY is_default DESC, address_seq""").param(memberId)
                .query((rs, i) -> new Address(rs.getInt(1), rs.getString(2), crypto.decrypt(rs.getBytes(3)), crypto.decrypt(rs.getBytes(4)),
                        rs.getString(5), rs.getString(6), crypto.decrypt(rs.getBytes(7)), rs.getBytes(8) == null ? null : crypto.decrypt(rs.getBytes(8)),
                        rs.getBoolean(9)))
                .list();
    }

    @Transactional
    public void updateAddress(long memberId, int seq, AddressForm a) {
        requireActive(memberId);
        lockAddress(memberId, seq);
        List<String> problems = new ArrayList<>();
        if (a.recipientName() == null || a.recipientName().isBlank()) problems.add("받는 사람 이름을 적어 주세요");
        String phone = a.recipientPhone() == null ? "" : a.recipientPhone().replaceAll("[^0-9]", "");
        if (!PHONE.matcher(phone).matches()) problems.add("받는 사람 연락처 형식이 아니에요");
        if (a.zipCode() == null || !ZIP.matcher(a.zipCode()).matches()) problems.add("우편번호는 숫자 5자리예요");
        if (a.roadAddress() == null || a.roadAddress().isBlank()) problems.add("도로명 주소를 적어 주세요");
        if (a.detailAddress() == null || a.detailAddress().isBlank()) problems.add("상세 주소를 적어 주세요");
        if (a.deliveryRequest() != null && a.deliveryRequest().strip().length() > com.fashionshop.order.OrderService.DELIVERY_REQUEST_MAX) problems.add(com.fashionshop.order.OrderService.DELIVERY_REQUEST_TOO_LONG);
        if (!problems.isEmpty()) throw new BusinessRuleException(problems);
        String by = "CUSTOMER:" + memberId;
        if (a.isDefault()) jdbc.sql("UPDATE member_address SET is_default = 0, updated_by = ? WHERE member_id = ? AND is_default = 1 AND address_seq <> ?")
                .params(by, memberId, seq).update();
        jdbc.sql("""
                UPDATE member_address SET address_alias = ?, recipient_name_encrypted = ?, recipient_phone_encrypted = ?, zip_code = ?, road_address = ?,
                       detail_address_encrypted = ?, delivery_request_encrypted = ?, is_default = IF(?, 1, is_default), updated_by = ?
                 WHERE member_id = ? AND address_seq = ?""")
                .params(a.alias() == null || a.alias().isBlank() ? null : a.alias().strip(), crypto.encrypt(a.recipientName().strip()),
                        crypto.encrypt(CustomerAccountService.formatPhone(phone)), a.zipCode(), a.roadAddress().strip(), crypto.encrypt(a.detailAddress().strip()),
                        a.deliveryRequest() == null || a.deliveryRequest().isBlank() ? null : crypto.encrypt(a.deliveryRequest().strip()),
                        a.isDefault(), by, memberId, seq)
                .update();
    }

    /** 배송지 삭제. 기본 배송지를 지우면 남은 것 중 가장 앞 번호가 기본이 돼요 */
    @Transactional
    public void deleteAddress(long memberId, int seq) {
        requireActive(memberId);
        boolean wasDefault = lockAddress(memberId, seq);
        jdbc.sql("DELETE FROM member_address WHERE member_id = ? AND address_seq = ?").params(memberId, seq).update();
        if (wasDefault) {
            jdbc.sql("UPDATE member_address SET is_default = 1, updated_by = ? WHERE member_id = ? ORDER BY address_seq LIMIT 1")
                    .params("CUSTOMER:" + memberId, memberId).update();
        }
    }

    @Transactional
    public void setDefaultAddress(long memberId, int seq) {
        requireActive(memberId);
        lockAddress(memberId, seq);
        String by = "CUSTOMER:" + memberId;
        jdbc.sql("UPDATE member_address SET is_default = 0, updated_by = ? WHERE member_id = ? AND is_default = 1").params(by, memberId).update();
        jdbc.sql("UPDATE member_address SET is_default = 1, updated_by = ? WHERE member_id = ? AND address_seq = ?").params(by, memberId, seq).update();
    }

    private boolean lockAddress(long memberId, int seq) {
        jdbc.sql("SELECT member_id FROM member WHERE member_id = ? FOR UPDATE").param(memberId).query(Long.class).single();
        return jdbc.sql("SELECT is_default FROM member_address WHERE member_id = ? AND address_seq = ?").params(memberId, seq).query(Boolean.class)
                .optional().orElseThrow(() -> new BusinessRuleException("배송지를 찾을 수 없어요"));
    }

    // ================================================================ 도우미

    private void requireActive(long memberId) {
        String st = jdbc.sql("SELECT status FROM member WHERE member_id = ?").param(memberId).query(String.class).single();
        if (!"MEMBER_STATUS.ACTIVE".equals(st)) throw new BusinessRuleException("정상 상태 회원만 바꿀 수 있어요 (탈퇴 신청 중이면 먼저 철회해 주세요)");
    }

    private long lastId() {
        return jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
    }
}
