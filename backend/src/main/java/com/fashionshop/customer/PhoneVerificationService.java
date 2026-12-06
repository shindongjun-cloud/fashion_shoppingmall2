package com.fashionshop.customer;

import java.security.SecureRandom;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 휴대폰 인증번호 (V35, 데모용 가짜 문자): 가입·휴대폰 변경 때 그 번호를 가진 사람인지 확인해요.
 * 보내기(3분) → 확인(맞으면 30분 안에 사용) → 가입·변경에 쓰기(한 번만).
 * - 같은 번호는 1분에 한 번, 하루 5번까지 / 같은 IP는 하루 20번까지 (문자 비용·폭탄 방지)
 * - 5번 틀리면 무효, 새로 받으면 이전 번호는 무효
 * ⚠️ 번호 소유 확인일 뿐 법적 본인 인증(PASS·NICE)이 아니에요. 그건 사업자 계약이 필요해요(검증 필요)
 */
@Service
public class PhoneVerificationService {

    public static final int CODE_MINUTES = 3;
    public static final int USE_MINUTES = 30;
    public static final int FAIL_LIMIT = 5;
    public static final int PHONE_DAILY_LIMIT = 5;
    public static final int IP_DAILY_LIMIT = 20;
    static final Pattern PHONE = Pattern.compile("^01[016789][0-9]{7,8}$");
    static final java.util.Set<String> PURPOSES = java.util.Set.of("SIGNUP", "CHANGE_PHONE");

    private final JdbcClient jdbc;
    private final CryptoService crypto;
    private final ShopMailer mailer;
    private final SecureRandom random = new SecureRandom();

    public PhoneVerificationService(JdbcClient jdbc, CryptoService crypto, ShopMailer mailer) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.mailer = mailer;
    }

    public record Sent(long verificationId, String code) {
    }

    static String digits(String phone) {
        return phone == null ? "" : phone.replaceAll("[^0-9]", "");
    }

    private String phoneHash(String digits) {
        return crypto.hash(digits);   // 회원 phone_hash와 같은 방식
    }

    private String codeHash(long id, String code) {
        return crypto.hash("phone-code:" + id + ":" + code);
    }

    /** 인증번호 보내기. 변경은 memberId 필수 */
    @Transactional
    public Sent send(String phone, String purpose, Long memberId, String ipMasked) {
        String d = digits(phone);
        if (!PHONE.matcher(d).matches()) throw new BusinessRuleException("휴대폰 번호 형식이 아니에요 (예: 010-1234-5678)");
        if (!PURPOSES.contains(purpose)) throw new BusinessRuleException("인증 목적이 올바르지 않아요");
        if (purpose.equals("CHANGE_PHONE") && memberId == null) throw new BusinessRuleException("로그인이 필요해요");
        String hash = phoneHash(d);
        Map<String, Object> c = jdbc.sql("""
                SELECT SUM(created_at > NOW(3) - INTERVAL 1 MINUTE) AS last_min, COUNT(*) AS today
                  FROM phone_verification WHERE phone_hash = ? AND created_at > NOW(3) - INTERVAL 1 DAY""").param(hash).query().singleRow();
        if (c.get("last_min") != null && ((Number) c.get("last_min")).intValue() > 0) {
            throw new BusinessRuleException("인증번호는 1분에 한 번만 받을 수 있어요. 잠시 뒤에 다시 눌러 주세요");
        }
        if (((Number) c.get("today")).intValue() >= PHONE_DAILY_LIMIT) {
            throw new BusinessRuleException("이 번호로는 오늘 인증번호를 더 받을 수 없어요. 내일 다시 시도해 주세요");
        }
        if (ipMasked != null && jdbc.sql("SELECT COUNT(*) FROM phone_verification WHERE request_ip_masked = ? AND created_at > NOW(3) - INTERVAL 1 DAY")
                .param(ipMasked).query(Long.class).single() >= IP_DAILY_LIMIT) {
            throw new BusinessRuleException("오늘 인증번호 요청이 너무 많아요. 내일 다시 시도해 주세요");
        }
        jdbc.sql("UPDATE phone_verification SET status = 'INVALID', updated_by = 'SYSTEM' WHERE phone_hash = ? AND purpose_type = ? AND status IN ('SENT', 'VERIFIED')")
                .params(hash, purpose).update();
        String code = String.format("%06d", random.nextInt(1_000_000));
        String by = memberId == null ? "SYSTEM" : "CUSTOMER:" + memberId;
        jdbc.sql("""
                INSERT INTO phone_verification (phone_hash, purpose_type, member_id, code_hash, expires_at, request_ip_masked, created_by, updated_by)
                VALUES (?, ?, ?, 'pending', NOW(3) + INTERVAL 3 MINUTE, ?, ?, ?)""")
                .params(hash, purpose, memberId, ipMasked, by, by).update();
        long id = jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
        jdbc.sql("UPDATE phone_verification SET code_hash = ? WHERE phone_verification_id = ?").params(codeHash(id, code), id).update();
        mailer.sendPhoneCode(d, code);
        return new Sent(id, code);
    }

    /** 인증번호 확인. 틀리면 횟수만 올리고(5번이면 무효) 예외. 실패 횟수는 남겨야 해서 롤백하지 않아요 */
    @Transactional(noRollbackFor = BusinessRuleException.class)
    public void verify(long verificationId, String phone, String code) {
        var r = row(verificationId, phone);
        if (!"SENT".equals(r.get("status"))) {
            throw new BusinessRuleException("VERIFIED".equals(r.get("status")) ? "이미 확인된 번호예요" : "인증번호를 다시 받아 주세요");
        }
        if (((Number) r.get("expired")).intValue() == 1) throw new BusinessRuleException("입력 시간(3분)이 지났어요. 인증번호를 다시 받아 주세요");
        String input = code == null ? "" : code.replaceAll("\\s", "");
        if (!java.security.MessageDigest.isEqual(codeHash(verificationId, input).getBytes(), ((String) r.get("code_hash")).getBytes())) {
            int fails = ((Number) r.get("fail_count")).intValue() + 1;
            jdbc.sql("UPDATE phone_verification SET fail_count = ?, status = IF(? >= ?, 'INVALID', status), updated_by = 'SYSTEM' WHERE phone_verification_id = ?")
                    .params(fails, fails, FAIL_LIMIT, verificationId).update();
            throw new BusinessRuleException(fails >= FAIL_LIMIT ? "5번 틀려서 인증번호가 무효가 됐어요. 다시 받아 주세요"
                    : "인증번호가 맞지 않아요 (" + fails + "/" + FAIL_LIMIT + ")");
        }
        jdbc.sql("UPDATE phone_verification SET status = 'VERIFIED', verified_at = NOW(3), updated_by = 'SYSTEM' WHERE phone_verification_id = ?")
                .param(verificationId).update();
    }

    /**
     * 확인된 인증을 가입·변경에 쓰기 (호출한 쪽 거래 안). 번호·목적이 같고, 확인 30분 안이고, 아직 안 쓴 것만.
     * 쓰면 "사용함"이 돼서 같은 인증으로 두 번 가입·변경할 수 없어요
     */
    @Transactional
    public void use(Long verificationId, String phone, String purpose, long memberId) {
        if (verificationId == null) throw new BusinessRuleException("휴대폰 인증을 먼저 해 주세요");
        var r = row(verificationId, phone);
        if (!purpose.equals(r.get("purpose_type")) || !"VERIFIED".equals(r.get("status"))) throw new BusinessRuleException("휴대폰 인증을 먼저 해 주세요");
        if (((Number) r.get("use_expired")).intValue() == 1) throw new BusinessRuleException("휴대폰 인증 후 30분이 지났어요. 다시 인증해 주세요");
        int n = jdbc.sql("""
                UPDATE phone_verification SET status = 'USED', member_id = ?, updated_by = ?
                 WHERE phone_verification_id = ? AND status = 'VERIFIED' AND (member_id IS NULL OR member_id = ?)""")
                .params(memberId, "CUSTOMER:" + memberId, verificationId, memberId).update();
        if (n != 1) throw new BusinessRuleException("휴대폰 인증을 먼저 해 주세요");
    }

    /** 쓰기 전에 미리 확인만 (가입처럼 회원 번호가 나중에 생길 때) */
    @Transactional
    public void requireVerified(Long verificationId, String phone, String purpose) {
        if (verificationId == null) throw new BusinessRuleException("휴대폰 인증을 먼저 해 주세요");
        var r = row(verificationId, phone);
        if (!purpose.equals(r.get("purpose_type")) || !"VERIFIED".equals(r.get("status"))) throw new BusinessRuleException("휴대폰 인증을 먼저 해 주세요");
        if (((Number) r.get("use_expired")).intValue() == 1) throw new BusinessRuleException("휴대폰 인증 후 30분이 지났어요. 다시 인증해 주세요");
    }

    private Map<String, Object> row(long verificationId, String phone) {
        return jdbc.sql("""
                SELECT purpose_type, status, code_hash, fail_count, expires_at < NOW(3) AS expired,
                       (verified_at IS NOT NULL AND verified_at < NOW(3) - INTERVAL 30 MINUTE) AS use_expired
                  FROM phone_verification WHERE phone_verification_id = ? AND phone_hash = ? FOR UPDATE""")
                .params(verificationId, phoneHash(digits(phone))).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("휴대폰 인증을 찾을 수 없어요. 인증번호를 다시 받아 주세요"));
    }
}
