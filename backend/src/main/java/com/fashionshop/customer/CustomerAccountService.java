package com.fashionshop.customer;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 고객(회원) 쓰기 함수. 고객 테이블 12개는 이 클래스를 거쳐서만 바꿔요 (데모 데이터도 마찬가지).
 * 설계: docs/design/reduced/01-customer.md
 *
 * DB가 지키는 것: 개인정보 필수 칸·파기(CHECK C-12·C-15), 아이디 형식(C-23·C-25), 이메일 중복(조건부 UK C-96),
 *                 상태는 이력으로만(트리거 C-04), 마지막 로그인 수단(트리거 C-28), 탈퇴 순서(트리거 C-48)
 * 앱이 지키는 것: 만 19세(C-17), 인증 코드 확인(C-93·C-94), 탈퇴자 재가입 확인(C-37), 주소록 20개(C-38),
 *                 필수 약관 동의(C-64), 정지 중 탈퇴 금지(C-88, DB CHECK도 있음), 탈퇴 완료 순서(C-50)
 *
 * 시각은 모두 DB의 NOW(3)를 써요 (데모 데이터가 "DB 시계 돌리기"로 과거에 들어갈 수 있게).
 */
@Service
public class CustomerAccountService {

    public static final int ADULT_AGE = 19;
    public static final int MAX_ADDRESSES = 20;
    public static final int CODE_FAIL_LIMIT = 5;
    public static final int GRACE_DAYS = 7;
    public static final int REJOIN_CHECK_DAYS = 90;

    private static final Pattern LOGIN_ID = Pattern.compile("^[a-z][a-z0-9]{3,15}$");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern PHONE = Pattern.compile("^01[016789][0-9]{7,8}$");
    /** 비밀번호: 8~20자, 영문과 숫자를 모두 포함 (해시 전에 앱이 검사, C-26) */
    private static final Pattern PASSWORD = Pattern.compile("^(?=.*[A-Za-z])(?=.*[0-9]).{8,20}$");
    private static final Pattern ZIP = Pattern.compile("^[0-9]{5}$");

    /** 가입 때 동의해야 하는 필수 약관 (C-64) */
    private static final List<String> SIGNUP_REQUIRED_TERMS = List.of("TERMS_TYPE.SERVICE", "TERMS_TYPE.PRIVACY", "TERMS_TYPE.PURCHASE");

    public enum LoginType {
        OWN, KAKAO, NAVER, GOOGLE;

        String code() {
            return "LOGIN_METHOD_TYPE." + name();
        }
    }

    /** 가입 화면에서 받는 값. 자체 가입이면 loginId·password, 소셜이면 providerAccountId */
    public record SignupForm(String email, String name, LocalDate birthDate, String phone,
                             LoginType loginType, String loginId, String password, String providerAccountId,
                             boolean marketingAgreed, String ipMasked) {
    }

    /** 이메일로 보낼 인증 코드 (실제 서비스에서는 메일로만 보내고 화면에 돌려주지 않아요) */
    public record VerificationCode(long verificationId, String code) {
    }

    /** @param rejoined 최근 탈퇴한 이메일로 다시 가입함 → 가입 쿠폰을 주지 않아요 (C-37 ①②) */
    public record SignupResult(long memberId, boolean rejoined) {
    }

    public record AddressForm(String alias, String recipientName, String recipientPhone, String zipCode,
                              String roadAddress, String detailAddress, String deliveryRequest, boolean isDefault) {
    }

    private final JdbcClient jdbc;
    private final CryptoService crypto;
    private final PasswordEncoder passwordEncoder;
    private final com.fashionshop.benefit.BenefitService benefits;
    private final com.fashionshop.review.ReviewService reviews;
    private final MemberNotifier memberNotifier;
    private final SecureRandom random = new SecureRandom();

    public CustomerAccountService(JdbcClient jdbc, CryptoService crypto, PasswordEncoder passwordEncoder, com.fashionshop.benefit.BenefitService benefits,
                                  com.fashionshop.review.ReviewService reviews, MemberNotifier memberNotifier) {
        this.memberNotifier = memberNotifier;
        this.benefits = benefits;
        this.reviews = reviews;
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.passwordEncoder = passwordEncoder;
    }

    // ------------------------------------------------------------------ 가입

    /** 가입 화면에 보여 줄 약관 (지금 시행 중인 확정 버전): 필수 3개 + 마케팅 */
    public record TermsView(long termsId, String type, String version, String title, String content, boolean required) {
    }

    @Transactional(readOnly = true)
    public List<TermsView> signupTerms() {
        return java.util.stream.Stream.concat(SIGNUP_REQUIRED_TERMS.stream(), java.util.stream.Stream.of("TERMS_TYPE.MARKETING"))
                .map(type -> jdbc.sql("""
                        SELECT terms_id, terms_type, terms_version, terms_title, terms_content, is_required FROM terms
                         WHERE terms_type = ? AND status = 'TERMS_STATUS.FINAL' AND start_at <= NOW(3)
                         ORDER BY start_at DESC LIMIT 1""").param(type)
                        .query((rs, i) -> new TermsView(rs.getLong(1), rs.getString(2).substring("TERMS_TYPE.".length()), rs.getString(3),
                                rs.getString(4), rs.getString(5), rs.getBoolean(6)))
                        .single())
                .toList();
    }

    /** 같은 이메일로 1분 안에 코드를 이미 보냈나 (코드 요청 남발 막기) */
    @Transactional(readOnly = true)
    public boolean signupCodeSentRecently(String email) {
        return exists("""
                SELECT COUNT(*) FROM email_verification WHERE email_hash = ? AND verification_purpose_type = 'VERIFICATION_PURPOSE_TYPE.SIGNUP'
                   AND created_at > NOW(3) - INTERVAL 1 MINUTE""", emailHash(email));
    }

    /** 가입 인증 코드 요청: 같은 이메일의 대기 중 인증은 무효로 하고 새로 만들어요 (대기는 이메일당 1개, C-94) */
    @Transactional
    public VerificationCode requestSignupCode(String email) {
        String emailHash = emailHash(email);
        jdbc.sql("""
                UPDATE email_verification SET status = 'EMAIL_VERIFICATION_STATUS.INVALID', updated_by = 'SYSTEM'
                 WHERE email_hash = ? AND verification_purpose_type = 'VERIFICATION_PURPOSE_TYPE.SIGNUP'
                   AND status = 'EMAIL_VERIFICATION_STATUS.PENDING'""").param(emailHash).update();
        String code = String.format("%06d", random.nextInt(1_000_000));
        jdbc.sql("""
                INSERT INTO email_verification (email_hash, verification_purpose_type, code_hash, expires_at, created_by, updated_by)
                VALUES (?, 'VERIFICATION_PURPOSE_TYPE.SIGNUP', ?, NOW(3) + INTERVAL 10 MINUTE, 'SYSTEM', 'SYSTEM')""")
                .params(emailHash, codeHash(emailHash, code)).update();
        return new VerificationCode(lastId(), code);
    }

    /**
     * 가입 완료: 코드 확인 + 회원 만들기를 한 트랜잭션에서 (C-93).
     * 코드가 틀리면 실패 횟수만 올리고(5번이면 무효) 예외를 던져요. 실패 횟수는 남겨야 해서 noRollbackFor.
     */
    @Transactional(noRollbackFor = BusinessRuleException.class)
    public SignupResult completeSignup(long verificationId, String code, SignupForm f) {
        String email = normalizeEmail(f.email());
        String emailHash = emailHash(email);
        checkCode(verificationId, emailHash, code);

        // 입력값 검사 (틀린 곳을 한 번에 모두 알려 줘요)
        var problems = new java.util.ArrayList<String>();
        if (f.name() == null || f.name().isBlank() || f.name().length() > 30) problems.add("이름을 1~30자로 적어 주세요");
        String phone = f.phone() == null ? "" : f.phone().replaceAll("[^0-9]", "");
        if (!PHONE.matcher(phone).matches()) problems.add("휴대폰 번호 형식이 아니에요");
        LocalDate today = jdbc.sql("SELECT CURDATE()").query(LocalDate.class).single();
        if (f.birthDate() == null) problems.add("생년월일을 적어 주세요");
        else if (Period.between(f.birthDate(), today).getYears() < ADULT_AGE)
            problems.add("[C-17] 만 " + ADULT_AGE + "세 이상만 가입할 수 있어요");
        String loginId = null;
        if (f.loginType() == LoginType.OWN) {
            loginId = f.loginId() == null ? "" : f.loginId().toLowerCase(Locale.ROOT);
            if (!LOGIN_ID.matcher(loginId).matches()) problems.add("[C-25] 아이디는 영문 소문자로 시작하는 영문·숫자 4~16자예요");
            if (f.password() == null || !PASSWORD.matcher(f.password()).matches()) problems.add("비밀번호는 영문과 숫자를 섞어 8~20자로 적어 주세요");
        } else if (f.providerAccountId() == null || f.providerAccountId().isBlank()) {
            problems.add("소셜 계정 식별값이 없어요");
        }
        if (!problems.isEmpty()) throw new BusinessRuleException(problems);

        if (exists("SELECT COUNT(*) FROM customer_privacy WHERE customer_type = 'CUSTOMER_TYPE.MEMBER' AND status = 'PRIVACY_STATUS.KEPT' AND email_hash = ?", emailHash))
            throw new BusinessRuleException("[C-96] 이미 가입한 이메일이에요");
        if (loginId != null && exists("SELECT COUNT(*) FROM login_method WHERE login_id = ?", loginId))
            throw new BusinessRuleException("[C-23] 이미 쓰는 아이디예요");
        String loginKeyHash = loginKeyHash(f.loginType(), loginId, f.providerAccountId());
        if (f.loginType() != LoginType.OWN && exists("SELECT COUNT(*) FROM login_method WHERE login_method_type = ? AND provider_account_id = ?",
                f.loginType().code(), f.providerAccountId()))
            throw new BusinessRuleException("[C-24] 이미 다른 회원에 연결된 소셜 계정이에요");

        // 탈퇴자 재가입 확인 (C-37): 재가입 확인 기간 안의 탈퇴 기록만 봐요
        boolean emailRejoin = exists("""
                SELECT COUNT(*) FROM member_withdrawal WHERE status = 'WITHDRAWAL_STATUS.DONE'
                   AND rejoin_check_end_at > NOW(3) AND rejoin_email_hash = ?""", emailHash);
        boolean loginKeyRejoin = exists("""
                SELECT COUNT(*) FROM member_withdrawal WHERE status = 'WITHDRAWAL_STATUS.DONE'
                   AND rejoin_check_end_at > NOW(3) AND rejoin_login_key_hash = ?""", loginKeyHash);
        if (loginKeyRejoin && !exists("""
                SELECT COUNT(*) FROM member_withdrawal WHERE status = 'WITHDRAWAL_STATUS.DONE'
                   AND rejoin_check_end_at > NOW(3) AND rejoin_login_key_hash = ? AND rejoin_email_hash = ?""", loginKeyHash, emailHash))
            throw new BusinessRuleException("[C-37] 최근 탈퇴한 아이디라서 쓸 수 없어요. 다른 아이디로 가입해 주세요");

        // 1) 고객 → 2) 회원
        jdbc.sql("INSERT INTO customer (customer_type, created_by, updated_by) VALUES ('CUSTOMER_TYPE.MEMBER', 'CUSTOMER:SIGNUP', 'CUSTOMER:SIGNUP')").update();
        long memberId = lastId();
        String by = "CUSTOMER:" + memberId;
        jdbc.sql("INSERT INTO member (member_id, pg_customer_key, created_by, updated_by) VALUES (?, ?, ?, ?)")
                .params(memberId, UUID.randomUUID().toString(), by, by).update();

        // 3) 개인정보 (암호문 + 검색값 + 표시값)
        String name = f.name().trim();
        String phoneText = formatPhone(phone);
        jdbc.sql("""
                INSERT INTO customer_privacy (customer_id, customer_type, name_encrypted, name_masked,
                       birth_date_encrypted, birth_month_day, phone_encrypted, phone_hash, phone_masked,
                       email_encrypted, email_hash, email_masked, created_by, updated_by)
                VALUES (?, 'CUSTOMER_TYPE.MEMBER', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(memberId, crypto.encrypt(name), maskName(name),
                        crypto.encrypt(f.birthDate().toString()), String.format("%02d%02d", f.birthDate().getMonthValue(), f.birthDate().getDayOfMonth()),
                        crypto.encrypt(phoneText), crypto.hash(phone), maskPhone(phone),
                        crypto.encrypt(email), emailHash, maskEmail(email), by, by)
                .update();

        // 4) 로그인 수단
        insertLoginMethod(memberId, f.loginType(), loginId, f.password(), f.providerAccountId(), by);

        // 5) 약관 동의: 지금 시행 중인 필수 약관 전부 + 선택한 마케팅 (C-61·C-64)
        for (String type : SIGNUP_REQUIRED_TERMS) {
            insertConsent(memberId, currentTermsId(type), "CONSENT_ACTION_TYPE.AGREE", f.ipMasked(), by);
        }
        if (f.marketingAgreed()) {
            insertConsent(memberId, currentTermsId("TERMS_TYPE.MARKETING"), "CONSENT_ACTION_TYPE.AGREE", f.ipMasked(), by);
        }

        // 6) 상태 이력: 가입 (변경 전 없음 → 정상). 트리거가 순번을 매겨요
        jdbc.sql("""
                INSERT INTO member_status_history (member_id, status_history_seq, before_status, after_status,
                       change_reason_type, changed_by_type, changed_by_id, created_by, updated_by)
                VALUES (?, 0, NULL, 'MEMBER_STATUS.ACTIVE', 'MEMBER_STATUS_REASON_TYPE.SIGNUP', 'ACTOR_TYPE.CUSTOMER', ?, ?, ?)""")
                .params(memberId, memberId, by, by).update();

        // 7) 인증 완료 표시 (회원ID가 채워진 인증은 다시 쓸 수 없어요, C-93)
        jdbc.sql("""
                UPDATE email_verification SET status = 'EMAIL_VERIFICATION_STATUS.DONE', member_id = ?, updated_by = ?
                 WHERE email_verification_id = ?""").params(memberId, by, verificationId).update();

        // 8) 가입 쿠폰 (발급 중인 정책이 있으면, 최근 탈퇴 후 재가입이면 없음 BN-41)
        benefits.issueSignupCoupon(memberId, emailRejoin || loginKeyRejoin);

        return new SignupResult(memberId, emailRejoin);
    }

    private void checkCode(long verificationId, String emailHash, String code) {
        var row = jdbc.sql("""
                SELECT email_hash, code_hash, status, fail_count, member_id, expires_at > NOW(3) AS alive
                  FROM email_verification
                 WHERE email_verification_id = ? AND verification_purpose_type = 'VERIFICATION_PURPOSE_TYPE.SIGNUP'
                 FOR UPDATE""")
                .param(verificationId).query().singleRow();
        if (!emailHash.equals(row.get("email_hash")))
            throw new BusinessRuleException("인증한 이메일과 가입 이메일이 달라요");
        if (!"EMAIL_VERIFICATION_STATUS.PENDING".equals(row.get("status")) || row.get("member_id") != null)
            throw new BusinessRuleException("[C-93] 이미 쓴 인증이거나 무효가 된 인증이에요. 코드를 다시 받아 주세요");
        if (!Boolean.TRUE.equals(toBool(row.get("alive"))))
            throw new BusinessRuleException("[C-94] 인증 시간(10분)이 지났어요. 코드를 다시 받아 주세요");
        if (!codeHash(emailHash, code == null ? "" : code).equals(row.get("code_hash"))) {
            int fails = ((Number) row.get("fail_count")).intValue() + 1;
            jdbc.sql("""
                    UPDATE email_verification SET fail_count = ?, updated_by = 'SYSTEM',
                           status = IF(? >= ?, 'EMAIL_VERIFICATION_STATUS.INVALID', status)
                     WHERE email_verification_id = ?""").params(fails, fails, CODE_FAIL_LIMIT, verificationId).update();
            throw new BusinessRuleException(fails >= CODE_FAIL_LIMIT
                    ? "[C-94] 코드를 " + CODE_FAIL_LIMIT + "번 틀려서 인증이 무효가 됐어요. 코드를 다시 받아 주세요"
                    : "인증 코드가 틀렸어요 (" + fails + "/" + CODE_FAIL_LIMIT + ")");
        }
    }

    // ------------------------------------------------------------------ 로그인 수단·주소록·마케팅

    /** 소셜 로그인 추가 연결 (같은 종류는 회원당 1개, C-29) */
    @Transactional
    public void linkSocialLogin(long memberId, LoginType type, String providerAccountId) {
        if (type == LoginType.OWN) throw new IllegalArgumentException("자체 로그인은 가입 때만 만들어요");
        requireMemberStatus(memberId, "MEMBER_STATUS.ACTIVE");
        if (exists("SELECT COUNT(*) FROM login_method WHERE member_id = ? AND login_method_type = ?", memberId, type.code()))
            throw new BusinessRuleException("[C-29] 이미 연결한 로그인 수단이에요");
        if (exists("SELECT COUNT(*) FROM login_method WHERE login_method_type = ? AND provider_account_id = ?", type.code(), providerAccountId))
            throw new BusinessRuleException("[C-24] 이미 다른 회원에 연결된 소셜 계정이에요");
        insertLoginMethod(memberId, type, null, null, providerAccountId, "CUSTOMER:" + memberId);
    }

    /** 배송지 추가. 첫 배송지는 자동으로 기본 배송지가 돼요. 20개까지 (C-38·C-39·C-40) */
    @Transactional
    public int addAddress(long memberId, AddressForm a) {
        requireMemberStatus(memberId, "MEMBER_STATUS.ACTIVE");
        var problems = new java.util.ArrayList<String>();
        if (a.recipientName() == null || a.recipientName().isBlank()) problems.add("받는 사람 이름을 적어 주세요");
        String phone = a.recipientPhone() == null ? "" : a.recipientPhone().replaceAll("[^0-9]", "");
        if (!PHONE.matcher(phone).matches()) problems.add("받는 사람 연락처 형식이 아니에요");
        if (a.zipCode() == null || !ZIP.matcher(a.zipCode()).matches()) problems.add("[C-40] 우편번호는 숫자 5자리예요");
        if (a.roadAddress() == null || a.roadAddress().isBlank()) problems.add("도로명 주소를 골라 주세요");
        if (a.detailAddress() == null || a.detailAddress().isBlank()) problems.add("상세 주소를 적어 주세요");
        if (a.deliveryRequest() != null && a.deliveryRequest().strip().length() > com.fashionshop.order.OrderService.DELIVERY_REQUEST_MAX) problems.add(com.fashionshop.order.OrderService.DELIVERY_REQUEST_TOO_LONG);
        if (!problems.isEmpty()) throw new BusinessRuleException(problems);

        // 회원 행을 잠가서 두 탭에서 동시에 추가해도 순번·개수가 꼬이지 않게
        jdbc.sql("SELECT member_id FROM member WHERE member_id = ? FOR UPDATE").param(memberId).query(Long.class).single();
        int count = jdbc.sql("SELECT COUNT(*) FROM member_address WHERE member_id = ?").param(memberId).query(Integer.class).single();
        if (count >= MAX_ADDRESSES) throw new BusinessRuleException("[C-38] 배송지는 " + MAX_ADDRESSES + "개까지 저장할 수 있어요");
        int seq = jdbc.sql("SELECT COALESCE(MAX(address_seq), 0) + 1 FROM member_address WHERE member_id = ?").param(memberId).query(Integer.class).single();
        if (seq > MAX_ADDRESSES) {   // 중간 번호가 비어 있으면 빈 번호를 써요
            seq = jdbc.sql("""
                    SELECT MIN(n) FROM (SELECT 1 AS n UNION ALL SELECT address_seq + 1 FROM member_address WHERE member_id = ?) t
                     WHERE n <= ? AND n NOT IN (SELECT address_seq FROM member_address WHERE member_id = ?)""")
                    .params(memberId, MAX_ADDRESSES, memberId).query(Integer.class).single();
        }
        boolean makeDefault = a.isDefault() || count == 0;
        String by = "CUSTOMER:" + memberId;
        if (makeDefault) {
            jdbc.sql("UPDATE member_address SET is_default = 0, updated_by = ? WHERE member_id = ? AND is_default = 1").params(by, memberId).update();
        }
        jdbc.sql("""
                INSERT INTO member_address (member_id, address_seq, address_alias, recipient_name_encrypted, recipient_phone_encrypted,
                       zip_code, road_address, detail_address_encrypted, is_default, delivery_request_encrypted, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(memberId, seq, a.alias(), crypto.encrypt(a.recipientName().trim()), crypto.encrypt(formatPhone(phone)),
                        a.zipCode(), a.roadAddress().trim(), crypto.encrypt(a.detailAddress().trim()), makeDefault ? 1 : 0,
                        a.deliveryRequest() == null || a.deliveryRequest().isBlank() ? null : crypto.encrypt(a.deliveryRequest().trim()), by, by)
                .update();
        return seq;
    }

    /** 마케팅 수신 동의·철회. 지금 상태와 같으면 아무것도 하지 않아요 (현재 상태 = 마지막 행) */
    @Transactional
    public boolean setMarketingConsent(long memberId, boolean agree, String ipMasked) {
        requireMemberStatus(memberId, "MEMBER_STATUS.ACTIVE");
        long termsId = currentTermsId("TERMS_TYPE.MARKETING");
        String last = jdbc.sql("""
                SELECT c.consent_action_type FROM customer_consent c JOIN terms t USING (terms_id)
                 WHERE c.customer_id = ? AND t.terms_type = 'TERMS_TYPE.MARKETING'
                 ORDER BY c.consent_id DESC LIMIT 1""").param(memberId).query(String.class).optional().orElse(null);
        boolean agreedNow = "CONSENT_ACTION_TYPE.AGREE".equals(last);
        if (agreedNow == agree) return false;
        insertConsent(memberId, termsId, agree ? "CONSENT_ACTION_TYPE.AGREE" : "CONSENT_ACTION_TYPE.WITHDRAW", ipMasked, "CUSTOMER:" + memberId);
        return true;
    }

    // ------------------------------------------------------------------ 정지 (관리자)

    /** 회원 정지: 사유 필수 (C-45). 회원 상태는 이력을 넣으면 트리거가 바꿔요 (C-04) */
    @Transactional
    public void suspend(long adminId, long memberId, String reason) {
        if (reason == null || reason.isBlank()) throw new BusinessRuleException("[C-45] 정지 사유를 적어 주세요");
        requireMemberStatus(memberId, "MEMBER_STATUS.ACTIVE");
        insertStatusHistory(memberId, "MEMBER_STATUS.ACTIVE", "MEMBER_STATUS.SUSPENDED", "MEMBER_STATUS_REASON_TYPE.ABUSE", reason.trim(),
                "ACTOR_TYPE.ADMIN", adminId);
    }

    @Transactional
    public void releaseSuspension(long adminId, long memberId, String reason) {
        requireMemberStatus(memberId, "MEMBER_STATUS.SUSPENDED");
        insertStatusHistory(memberId, "MEMBER_STATUS.SUSPENDED", "MEMBER_STATUS.ACTIVE", "MEMBER_STATUS_REASON_TYPE.ADMIN_RELEASE", reason,
                "ACTOR_TYPE.ADMIN", adminId);
    }

    // ------------------------------------------------------------------ 탈퇴

    /**
     * 탈퇴 신청: 정상 회원만 (정지 중에는 불가, C-88).
     * 진행 중인 주문·클레임·환불이 없으면 바로 유예 7일, 있으면 "보류"로 시작해요(C-51, 2026-12-06 사용자 결정).
     * 보류는 정기 작업({@link #promoteHeldWithdrawals})이 다 끝난 것을 보고 유예(그때부터 7일)로 넘겨요
     *
     * @param reasonType PRODUCT, DELIVERY, LOW_USE, PRIVACY, ETC (ETC면 상세 필수)
     * @return 회원 탈퇴ID
     */
    @Transactional
    public long requestWithdrawal(long memberId, String reasonType, String reason) {
        String status = memberStatus(memberId);
        if ("MEMBER_STATUS.SUSPENDED".equals(status))
            throw new BusinessRuleException("[C-88] 정지된 회원은 탈퇴를 신청할 수 없어요. 고객센터로 문의해 주세요");
        if (!"MEMBER_STATUS.ACTIVE".equals(status))
            throw new BusinessRuleException("탈퇴를 신청할 수 없는 상태예요: " + status);
        if ("ETC".equals(reasonType) && (reason == null || reason.isBlank()))
            throw new BusinessRuleException("기타 사유를 적어 주세요");
        String by = "CUSTOMER:" + memberId;
        insertStatusHistory(memberId, "MEMBER_STATUS.ACTIVE", "MEMBER_STATUS.WITHDRAW_REQUESTED", "MEMBER_STATUS_REASON_TYPE.SELF_REQUEST", null,
                "ACTOR_TYPE.CUSTOMER", memberId);
        String hold = holdReason(memberId);
        if (hold == null) {
            jdbc.sql("""
                    INSERT INTO member_withdrawal (member_id, withdraw_reason_type, withdraw_reason, status, grace_end_at, created_by, updated_by)
                    VALUES (?, ?, ?, 'WITHDRAWAL_STATUS.GRACE', NOW(3) + INTERVAL ? DAY, ?, ?)""")
                    .params(memberId, "WITHDRAW_REASON_TYPE." + reasonType, reason, GRACE_DAYS, by, by).update();
        } else {
            jdbc.sql("""
                    INSERT INTO member_withdrawal (member_id, withdraw_reason_type, withdraw_reason, status, hold_reason, created_by, updated_by)
                    VALUES (?, ?, ?, 'WITHDRAWAL_STATUS.HOLD', ?, ?, ?)""")
                    .params(memberId, "WITHDRAW_REASON_TYPE." + reasonType, reason, hold, by, by).update();
        }
        return lastId();
    }

    /**
     * C-51 보류 사유: 진행 중인 주문(결제 중·배송 전·배송 중·구매 확정 전), 진행 중인 교환·반품·취소, 끝나지 않은 환불.
     * 없으면 null. 구매 확정 전 상품을 넣은 건 아직 반품할 수 있고 적립 예정이 남아 있어서예요(자동 확정까지 기다려요)
     */
    public String holdReason(long memberId) {
        List<String> why = new java.util.ArrayList<>();
        long paying = jdbc.sql("SELECT COUNT(*) FROM orders WHERE customer_id = ? AND status = 'ORDER_STATUS.PENDING'").param(memberId).query(Long.class).single();
        if (paying > 0) why.add("결제 진행 중인 주문 " + paying + "건");
        long open = jdbc.sql("""
                SELECT COUNT(DISTINCT o.order_id) FROM orders o JOIN order_item oi ON oi.order_id = o.order_id
                 WHERE o.customer_id = ? AND o.status = 'ORDER_STATUS.PAID'
                   AND oi.status IN ('ORDER_ITEM_STATUS.PAID', 'ORDER_ITEM_STATUS.PREPARING', 'ORDER_ITEM_STATUS.SHIPPED', 'ORDER_ITEM_STATUS.DELIVERED')""")
                .param(memberId).query(Long.class).single();
        if (open > 0) why.add("배송 중이거나 구매 확정 전인 주문 " + open + "건");
        long claims = jdbc.sql("""
                SELECT COUNT(*) FROM claim c JOIN orders o ON o.order_id = c.order_id
                 WHERE o.customer_id = ? AND c.status NOT IN ('CLAIM_STATUS.COMPLETED', 'CLAIM_STATUS.WITHDRAWN')""")
                .param(memberId).query(Long.class).single();
        if (claims > 0) why.add("진행 중인 교환·반품·취소 " + claims + "건");
        long refunds = jdbc.sql("""
                SELECT COUNT(*) FROM refund r JOIN orders o ON o.order_id = r.order_id
                 WHERE o.customer_id = ? AND r.status NOT IN ('REFUND_STATUS.COMPLETED', 'REFUND_STATUS.CANCELED')""")
                .param(memberId).query(Long.class).single();
        if (refunds > 0) why.add("끝나지 않은 환불 " + refunds + "건");
        return why.isEmpty() ? null : String.join(", ", why);
    }

    /**
     * 보류 중인 탈퇴: 진행 중인 일이 다 끝났으면 유예(지금부터 7일)로, 아니면 보류 사유를 지금 상태로 고쳐요 (1시간마다).
     * @return 유예로 넘긴 수
     */
    @Transactional
    public int promoteHeldWithdrawals() {
        int moved = 0;
        for (var w : jdbc.sql("SELECT withdrawal_id, member_id, hold_reason FROM member_withdrawal WHERE status = 'WITHDRAWAL_STATUS.HOLD' FOR UPDATE")
                .query().listOfRows()) {
            String hold = holdReason(((Number) w.get("member_id")).longValue());
            if (hold == null) {
                jdbc.sql("""
                        UPDATE member_withdrawal SET status = 'WITHDRAWAL_STATUS.GRACE', grace_end_at = NOW(3) + INTERVAL ? DAY, updated_by = 'SYSTEM'
                         WHERE withdrawal_id = ?""").params(GRACE_DAYS, w.get("withdrawal_id")).update();
                moved++;
            } else if (!hold.equals(w.get("hold_reason"))) {
                jdbc.sql("UPDATE member_withdrawal SET hold_reason = ?, updated_by = 'SYSTEM' WHERE withdrawal_id = ?").params(hold, w.get("withdrawal_id")).update();
            }
        }
        return moved;
    }

    /** 내 탈퇴 신청 (진행 중인 것만): 보류면 사유, 유예면 끝나는 때 */
    public record MyWithdrawal(String status, String holdReason, LocalDateTime graceEndAt, LocalDateTime requestedAt) {
    }

    @Transactional(readOnly = true)
    public MyWithdrawal myWithdrawal(long memberId) {
        return jdbc.sql("""
                SELECT status, hold_reason, grace_end_at, created_at FROM member_withdrawal
                 WHERE member_id = ? AND status IN ('WITHDRAWAL_STATUS.HOLD', 'WITHDRAWAL_STATUS.GRACE')""")
                .param(memberId).query((rs, i) -> new MyWithdrawal(rs.getString(1).substring("WITHDRAWAL_STATUS.".length()), rs.getString(2),
                        rs.getObject(3, LocalDateTime.class), rs.getObject(4, LocalDateTime.class))).optional().orElse(null);
    }

    /** 탈퇴 철회 (유예·보류 중에만) */
    @Transactional
    public void cancelWithdrawal(long memberId) {
        long withdrawalId = openWithdrawalId(memberId);
        String by = "CUSTOMER:" + memberId;
        jdbc.sql("UPDATE member_withdrawal SET status = 'WITHDRAWAL_STATUS.CANCELED', updated_by = ? WHERE withdrawal_id = ?")
                .params(by, withdrawalId).update();
        insertStatusHistory(memberId, "MEMBER_STATUS.WITHDRAW_REQUESTED", "MEMBER_STATUS.ACTIVE", "MEMBER_STATUS_REASON_TYPE.WITHDRAW_CANCEL", null,
                "ACTOR_TYPE.CUSTOMER", memberId);
    }

    /** 유예가 끝난 탈퇴를 모두 완료해요 (매일 돌리는 작업). @return 완료한 수 */
    @Transactional
    public int completeDueWithdrawals() {
        List<Long> due = jdbc.sql("""
                SELECT withdrawal_id FROM member_withdrawal
                 WHERE status = 'WITHDRAWAL_STATUS.GRACE' AND grace_end_at <= NOW(3) ORDER BY withdrawal_id""")
                .query(Long.class).list();
        due.forEach(this::completeWithdrawal);
        return due.size();
    }

    /**
     * 탈퇴 완료 (한 트랜잭션, C-50 순서). 리뷰·적립금·쿠폰·장바구니까지 정리해요.
     * 진행 중인 주문이 있으면 신청 때 보류로 시작해서 여기까지 오지 않아요(C-51)
     */
    @Transactional
    public void completeWithdrawal(long withdrawalId) {
        var w = jdbc.sql("""
                SELECT member_id, status, grace_end_at <= NOW(3) AS due FROM member_withdrawal WHERE withdrawal_id = ? FOR UPDATE""")
                .param(withdrawalId).query().singleRow();
        long memberId = ((Number) w.get("member_id")).longValue();
        if (!"WITHDRAWAL_STATUS.GRACE".equals(w.get("status")) || !Boolean.TRUE.equals(toBool(w.get("due"))))
            throw new BusinessRuleException("[C-48] 유예 기간이 끝난 탈퇴만 완료할 수 있어요");
        String by = "SYSTEM";

        // ① 재가입 확인용 검색값 복사 (개인정보를 지우기 전에)
        String emailHash = jdbc.sql("SELECT email_hash FROM customer_privacy WHERE customer_id = ?").param(memberId).query(String.class).single();
        var first = jdbc.sql("""
                SELECT login_method_type, login_id, provider_account_id FROM login_method WHERE member_id = ?
                 ORDER BY login_method_type = 'LOGIN_METHOD_TYPE.OWN' DESC, login_method_id LIMIT 1""")
                .param(memberId).query().singleRow();
        String loginKeyHash = loginKeyHash(LoginType.valueOf(((String) first.get("login_method_type")).substring("LOGIN_METHOD_TYPE.".length())),
                (String) first.get("login_id"), (String) first.get("provider_account_id"));
        // ② 상태 → 탈퇴 (트리거가 에이전트 위임도 철회해요). 로그인 수단 삭제보다 먼저 (K2)
        insertStatusHistory(memberId, "MEMBER_STATUS.WITHDRAW_REQUESTED", "MEMBER_STATUS.WITHDRAWN", "MEMBER_STATUS_REASON_TYPE.WITHDRAW_DONE", null,
                "ACTOR_TYPE.SYSTEM", null);
        // ③ 로그인 수단 삭제
        jdbc.sql("DELETE FROM login_method WHERE member_id = ?").param(memberId).update();
        // ④ 세션 강제 종료
        jdbc.sql("UPDATE session SET status = 'SESSION_STATUS.REVOKED', updated_by = ? WHERE customer_id = ? AND status = 'SESSION_STATUS.ACTIVE'")
                .params(by, memberId).update();
        // ④-1 리뷰 삭제(RV-16, 개인정보 파기 전에) → 적립금 탈퇴 소멸·쿠폰 소멸 → 장바구니 비우기
        reviews.onWithdraw(memberId, by);
        benefits.voidOnWithdraw(memberId, by);
        jdbc.sql("DELETE FROM cart_item WHERE member_id = ?").param(memberId).update();
        // ④-2 탈퇴 완료 알림: 개인정보를 지우기 전에 바로 보내요(설계 10 표 8 "탈퇴 완료는 개인정보 파기 전")
        memberNotifier.recordAndSendNow(memberId, "WITHDRAW_DONE", null, by);
        // ⑤ 개인정보 파기 (모든 암호문·검색값·표시값을 비워요, C-15)
        jdbc.sql("""
                UPDATE customer_privacy SET name_encrypted = NULL, name_masked = NULL, birth_date_encrypted = NULL, birth_month_day = NULL,
                       phone_encrypted = NULL, phone_hash = NULL, phone_masked = NULL, email_encrypted = NULL, email_hash = NULL, email_masked = NULL,
                       status = 'PRIVACY_STATUS.DESTROYED', destroyed_at = NOW(3), updated_by = ?
                 WHERE customer_id = ?""").params(by, memberId).update();
        // ⑥ 주소록·이메일 인증 삭제
        jdbc.sql("DELETE FROM member_address WHERE member_id = ?").param(memberId).update();
        jdbc.sql("DELETE FROM email_verification WHERE member_id = ?").param(memberId).update();
        // ⑦ 완료
        jdbc.sql("""
                UPDATE member_withdrawal SET status = 'WITHDRAWAL_STATUS.DONE', rejoin_email_hash = ?, rejoin_login_key_hash = ?,
                       rejoin_check_end_at = NOW(3) + INTERVAL ? DAY, updated_by = ?
                 WHERE withdrawal_id = ?""").params(emailHash, loginKeyHash, REJOIN_CHECK_DAYS, by, withdrawalId).update();
    }

    // ------------------------------------------------------------------ 도우미

    private void insertLoginMethod(long memberId, LoginType type, String loginId, String rawPassword, String providerAccountId, String by) {
        if (type == LoginType.OWN) {
            jdbc.sql("""
                    INSERT INTO login_method (member_id, login_method_type, login_id, password_hash, password_changed_at, created_by, updated_by)
                    VALUES (?, ?, ?, ?, NOW(3), ?, ?)""")
                    .params(memberId, type.code(), loginId, passwordEncoder.encode(rawPassword), by, by).update();
        } else {
            jdbc.sql("""
                    INSERT INTO login_method (member_id, login_method_type, provider_account_id, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?)""")
                    .params(memberId, type.code(), providerAccountId, by, by).update();
        }
    }

    private void insertConsent(long customerId, long termsId, String action, String ipMasked, String by) {
        jdbc.sql("""
                INSERT INTO customer_consent (customer_id, terms_id, consent_action_type, ip_masked, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?)""").params(customerId, termsId, action, ipMasked, by, by).update();
    }

    private void insertStatusHistory(long memberId, String before, String after, String reasonType, String reason,
                                     String actorType, Long actorId) {
        String by = actorId == null ? "SYSTEM" : actorType.substring("ACTOR_TYPE.".length()) + ":" + actorId;
        jdbc.sql("""
                INSERT INTO member_status_history (member_id, status_history_seq, before_status, after_status, change_reason_type,
                       change_reason, changed_by_type, changed_by_id, created_by, updated_by)
                VALUES (?, 0, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(memberId, before, after, reasonType, reason, actorType, actorId, by, by).update();
    }

    /** 지금 시행 중인 확정 약관 = 시행이 시작된 가장 최근 확정 버전 */
    private long currentTermsId(String termsType) {
        return jdbc.sql("""
                SELECT terms_id FROM terms WHERE terms_type = ? AND status = 'TERMS_STATUS.FINAL' AND start_at <= NOW(3)
                 ORDER BY start_at DESC LIMIT 1""").param(termsType).query(Long.class).optional()
                .orElseThrow(() -> new IllegalStateException("[C-61] 시행 중인 약관이 없어요: " + termsType));
    }

    private String memberStatus(long memberId) {
        return jdbc.sql("SELECT status FROM member WHERE member_id = ? FOR UPDATE").param(memberId).query(String.class).optional()
                .orElseThrow(() -> new BusinessRuleException("없는 회원이에요"));
    }

    private void requireMemberStatus(long memberId, String expected) {
        String status = memberStatus(memberId);
        if (!expected.equals(status)) throw new BusinessRuleException("회원 상태가 " + status + "라서 할 수 없어요");
    }

    private long openWithdrawalId(long memberId) {
        return jdbc.sql("""
                SELECT withdrawal_id FROM member_withdrawal
                 WHERE member_id = ? AND status IN ('WITHDRAWAL_STATUS.HOLD', 'WITHDRAWAL_STATUS.GRACE') FOR UPDATE""")
                .param(memberId).query(Long.class).optional()
                .orElseThrow(() -> new BusinessRuleException("진행 중인 탈퇴가 없어요"));
    }

    private boolean exists(String countSql, Object... params) {
        return jdbc.sql(countSql).params(params).query(Long.class).single() > 0;
    }

    private long lastId() {
        return jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
    }

    private static Boolean toBool(Object v) {
        return v == null ? null : v instanceof Boolean b ? b : ((Number) v).intValue() != 0;
    }

    // ------------------------------------------------------------------ 검색값·표시값 (테스트에서도 써요)

    public static String normalizeEmail(String email) {
        String e = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        if (!EMAIL.matcher(e).matches() || e.length() > 100) throw new BusinessRuleException("이메일 형식이 아니에요");
        return e;
    }

    public String emailHash(String email) {
        return crypto.hash("email:" + normalizeEmail(email));
    }

    /** 휴대폰 번호 검색값 (숫자만 넣어 만들어요. 관리자 고객 찾기용) */
    public String phoneHash(String phone) {
        return crypto.hash(phone == null ? "" : phone.replaceAll("\\D", ""));
    }

    private String codeHash(String emailHash, String code) {
        return crypto.hash("signup-code:" + emailHash + ":" + code);
    }

    /** 재가입 확인용 로그인 식별 검색값: 자체 아이디(소문자) 또는 "소셜 종류:식별값" */
    private String loginKeyHash(LoginType type, String loginId, String providerAccountId) {
        return type == LoginType.OWN
                ? crypto.hash("login:own:" + loginId.toLowerCase(Locale.ROOT))
                : crypto.hash("login:" + type.name().toLowerCase(Locale.ROOT) + ":" + providerAccountId);
    }

    public static String formatPhone(String digits) {
        return digits.length() == 11
                ? digits.substring(0, 3) + "-" + digits.substring(3, 7) + "-" + digits.substring(7)
                : digits.substring(0, 3) + "-" + digits.substring(3, 6) + "-" + digits.substring(6);
    }

    /** 홍길동 → 홍*동, 이산 → 이*, 남궁민수 → 남**수 */
    public static String maskName(String name) {
        if (name.length() <= 1) return "*";
        if (name.length() == 2) return name.charAt(0) + "*";
        return name.charAt(0) + "*".repeat(name.length() - 2) + name.charAt(name.length() - 1);
    }

    /** 01012345678 → 010-****-5678 */
    public static String maskPhone(String digits) {
        return digits.substring(0, 3) + "-****-" + digits.substring(digits.length() - 4);
    }

    /** honggildong@example.com → hon***@example.com */
    public static String maskEmail(String email) {
        int at = email.indexOf('@');
        String local = email.substring(0, at);
        return local.substring(0, Math.min(3, local.length())) + "***" + email.substring(at);
    }
}
