package com.fashionshop.order;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.benefit.BenefitService;
import com.fashionshop.cart.CartService;
import com.fashionshop.cart.CartService.CartLine;
import com.fashionshop.cart.CartService.LineState;
import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.customer.CustomerAccountService;

/**
 * 비회원 주문 (축소 설계 01-customer: 고객 → 비회원 1:1, 비회원 주문 1건 = 비회원 1명).
 *
 * - 주문서: 브라우저 장바구니(저장 안 함)를 지금 가격·재고로 보여 주고, 주문자·받는 사람·주소를 직접 받아요. 쿠폰·적립금 없음(O-09)
 * - 주문: 고객(비회원) + 비회원(조회 비밀번호 bcrypt) + 개인정보(암호문) + 동의(비회원 개인정보) → 주문은 회원과 같은 {@link OrderService#place}
 *   → 결제용 세션(비회원 결제, 60분) 쿠키를 줘요. 결제는 회원과 같은 화면·API
 * - 주문 조회: 주문번호 + 조회 비밀번호. 5번 틀리면 30분 잠금(C-10, C-98) → 조회 세션(30분). 그 세션으로 주문 상세·취소·반품·구매 확정
 * - 개인정보 파기: 결제 전 만료·취소 + 1일, 모든 물건이 끝난 뒤 + 90일(C-97) → {@link #purge}
 */
@Service
public class GuestOrderService {

    public static final String COOKIE = com.fashionshop.customer.CustomerAuthFilter.GUEST_COOKIE;
    public static final int CHECKOUT_MINUTES = 60;   // C-67 비회원 결제 세션
    public static final int LOOKUP_MINUTES = 30;     // C-67 비회원 조회 세션
    public static final int FAIL_LIMIT = 5;          // C-10
    public static final int LOCK_MINUTES = 30;       // C-98
    public static final int KEEP_DAYS_AFTER_DONE = 90;   // C-97 (⚠️ 검증 필요)
    /** 조회 비밀번호: 회원 비밀번호와 같은 규칙(8~20자, 영문·숫자 섞기) */
    static final Pattern PASSWORD = Pattern.compile("^(?=.*[A-Za-z])(?=.*[0-9]).{8,20}$");
    static final Pattern PHONE = Pattern.compile("^01[016789][0-9]{7,8}$");
    static final Pattern ZIP = Pattern.compile("^[0-9]{5}$");
    /** 실패하면 언제나 이 말: 없는 주문번호·틀림·잠김을 구별하지 않아요 (2026-12-24 보안 점검 V3, 횟수도 보여 주지 않아요) */
    static final String WRONG = "주문번호 또는 조회 비밀번호가 맞지 않아요. " + FAIL_LIMIT + "번 틀리면 " + LOCK_MINUTES + "분 동안 잠겨요";

    private final JdbcClient jdbc;
    private final OrderService orders;
    private final CartService cart;
    private final CryptoService crypto;
    private final PasswordEncoder passwordEncoder;
    private final SecureRandom random = new SecureRandom();

    public GuestOrderService(JdbcClient jdbc, OrderService orders, CartService cart, CryptoService crypto, PasswordEncoder passwordEncoder) {
        this.jdbc = jdbc;
        this.orders = orders;
        this.cart = cart;
        this.crypto = crypto;
        this.passwordEncoder = passwordEncoder;
        this.dummyHash = passwordEncoder.encode("dummy-guest-password-for-timing");
    }

    /** 없는 주문번호도 비밀번호 확인과 같은 시간이 걸리게 (응답 시간으로 주문번호가 있는지 알 수 없게) */
    private final String dummyHash;

    // ================================================================ 주문서

    public record GuestCheckout(List<CartLine> lines, long itemsTotal, int itemCount, OrderService.ShippingQuote shipping,
                                OrderService.Terms purchaseTerms, OrderService.Terms privacyTerms, List<String> problems) {
    }

    /** 주문서: 브라우저 장바구니에서 고른 줄 + 배송비(우편번호를 넣었으면 그 지역, 아니면 기본) + 약관 2개 */
    @Transactional(readOnly = true)
    public GuestCheckout checkout(List<CartService.Item> items, String zipCode) {
        List<CartLine> chosen = cart.preview(items).lines().stream().filter(CartLine::selected).toList();
        List<String> problems = new ArrayList<>();
        if (chosen.isEmpty()) problems.add("주문할 상품을 장바구니에서 골라 주세요");
        for (CartLine l : chosen) {
            if (l.state() != LineState.OK) problems.add(l.productName() + " (" + l.colorName() + "/" + l.sizeName() + "): " + l.message());
        }
        long itemsTotal = chosen.stream().filter(l -> l.state() == LineState.OK).mapToLong(CartLine::lineTotal).sum();
        int count = chosen.stream().filter(l -> l.state() == LineState.OK).mapToInt(CartLine::quantity).sum();
        String zip = zipCode != null && ZIP.matcher(zipCode).matches() ? zipCode : "00000";
        return new GuestCheckout(chosen, itemsTotal, count, orders.quote(itemsTotal, zip), orders.purchaseTerms(), privacyTerms(), problems);
    }

    private OrderService.Terms privacyTerms() {
        return jdbc.sql("""
                SELECT terms_id, terms_title, terms_content FROM terms
                 WHERE terms_type = 'TERMS_TYPE.GUEST_PRIVACY' AND status = 'TERMS_STATUS.FINAL' AND start_at <= NOW(3)
                 ORDER BY start_at DESC LIMIT 1""")
                .query((rs, i) -> new OrderService.Terms(rs.getLong(1), rs.getString(2), rs.getString(3))).single();
    }

    // ================================================================ 주문 만들기

    public record GuestCreateRequest(String requestKey, List<CartService.Item> items, String ordererName, String ordererPhone, String ordererEmail,
                                     String lookupPassword, String lookupPasswordConfirm, String recipientName, String recipientPhone,
                                     String zipCode, String roadAddress, String detailAddress, String deliveryRequest,
                                     Long purchaseTermsId, boolean purchaseAgreed, Long privacyTermsId, boolean privacyAgreed, boolean adultConfirmed,
                                     Long expectedAmount) {
    }

    public record GuestCreated(OrderService.Created order, String token) {
    }

    @Transactional
    public GuestCreated create(GuestCreateRequest req, String ipMasked, String ipHash) {
        if (req.requestKey() == null || !req.requestKey().matches("[A-Za-z0-9-]{16,64}")) throw new BusinessRuleException("주문 요청 키가 올바르지 않아요. 새로고침해 주세요");
        // 같은 요청 키: 비회원은 누가 보냈는지 알 수 없어서 다시 돌려주지 않고 조회로 안내해요
        if (jdbc.sql("SELECT COUNT(*) FROM orders WHERE order_request_key = ?").param(req.requestKey()).query(Long.class).single() > 0) {
            throw new BusinessRuleException("이미 접수한 주문이에요. 주문 조회에서 확인해 주세요");
        }
        List<String> problems = new ArrayList<>();
        String name = trim(req.ordererName());
        String phone = digits(req.ordererPhone());
        String email = null;
        if (name.isEmpty() || name.length() > 30) problems.add("주문하는 분 이름을 적어 주세요(30자까지)");
        if (!PHONE.matcher(phone).matches()) problems.add("주문하는 분 휴대폰 번호 형식이 아니에요");
        try {
            email = CustomerAccountService.normalizeEmail(req.ordererEmail());
        } catch (BusinessRuleException e) {
            problems.add("주문 확인 메일을 받을 이메일 형식이 아니에요");
        }
        String pw = req.lookupPassword() == null ? "" : req.lookupPassword();
        if (!PASSWORD.matcher(pw).matches()) problems.add("주문 조회 비밀번호는 영문과 숫자를 섞어 8~20자로 적어 주세요");
        else if (!pw.equals(req.lookupPasswordConfirm())) problems.add("주문 조회 비밀번호 확인이 맞지 않아요");
        String recipient = trim(req.recipientName());
        String rPhone = digits(req.recipientPhone());
        if (recipient.isEmpty() || recipient.length() > 30) problems.add("받는 분 이름을 적어 주세요");
        if (!PHONE.matcher(rPhone).matches()) problems.add("받는 분 연락처 형식이 아니에요");
        if (req.zipCode() == null || !ZIP.matcher(req.zipCode()).matches()) problems.add("우편번호는 숫자 5자리예요");
        if (trim(req.roadAddress()).isEmpty()) problems.add("도로명 주소를 적어 주세요");
        if (trim(req.detailAddress()).isEmpty()) problems.add("상세 주소를 적어 주세요");
        if (trim(req.deliveryRequest()).length() > OrderService.DELIVERY_REQUEST_MAX) problems.add(OrderService.DELIVERY_REQUEST_TOO_LONG);
        if (!req.adultConfirmed()) problems.add("만 19세 이상만 주문할 수 있어요. 확인란에 체크해 주세요 (C-17)");
        if (!req.privacyAgreed()) problems.add("비회원 주문 개인정보 수집·이용에 동의해 주세요");
        if (!req.purchaseAgreed()) problems.add("구매 조건을 확인하고 동의해 주세요 (전자상거래법 8조)");
        if (!problems.isEmpty()) throw new BusinessRuleException(problems);

        GuestCheckout c = checkout(req.items(), req.zipCode());
        if (!c.problems().isEmpty()) throw new BusinessRuleException(c.problems());
        if (req.purchaseTermsId() == null || req.purchaseTermsId() != c.purchaseTerms().termsId()
                || req.privacyTermsId() == null || req.privacyTermsId() != c.privacyTerms().termsId()) {
            throw new BusinessRuleException("약관이 바뀌었어요. 새로고침해서 다시 확인해 주세요");
        }
        OrderService.ShippingQuote ship = c.shipping();
        if (!ship.available()) throw new BusinessRuleException("이 주소는 배송할 수 없는 지역이에요");
        long finalAmount = c.itemsTotal() + ship.total();
        if (req.expectedAmount() == null || req.expectedAmount() != finalAmount) {
            throw new BusinessRuleException("그 사이 결제 금액이 바뀌었어요 (" + won(req.expectedAmount()) + " → " + won(finalAmount) + "). 새로고침해서 확인해 주세요");
        }

        // 1) 고객(비회원) + 비회원 + 개인정보 + 동의
        jdbc.sql("INSERT INTO customer (customer_type, created_by, updated_by) VALUES ('CUSTOMER_TYPE.GUEST', 'CUSTOMER:GUEST', 'CUSTOMER:GUEST')").update();
        long guestId = jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
        String by = "CUSTOMER:" + guestId;
        jdbc.sql("INSERT INTO guest (guest_id, lookup_password_hash, created_by, updated_by) VALUES (?, ?, ?, ?)")
                .params(guestId, passwordEncoder.encode(pw), by, by).update();
        jdbc.sql("""
                INSERT INTO customer_privacy (customer_id, customer_type, name_encrypted, name_masked, phone_encrypted, phone_hash, phone_masked,
                                              email_encrypted, email_hash, email_masked, created_by, updated_by)
                VALUES (?, 'CUSTOMER_TYPE.GUEST', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(guestId, crypto.encrypt(name), CustomerAccountService.maskName(name), crypto.encrypt(CustomerAccountService.formatPhone(phone)),
                        crypto.hash(phone), CustomerAccountService.maskPhone(phone), crypto.encrypt(email), crypto.hash("email:" + email),
                        CustomerAccountService.maskEmail(email), by, by)
                .update();
        jdbc.sql("""
                INSERT INTO customer_consent (customer_id, terms_id, consent_action_type, ip_masked, created_by, updated_by)
                VALUES (?, ?, 'CONSENT_ACTION_TYPE.AGREE', ?, ?, ?)""").params(guestId, c.privacyTerms().termsId(), ipMasked, by, by).update();

        // 2) 주문 (회원과 같은 공통 부분). 주소록이 없어서 받는 사람을 바로 넣어요
        var addr = new OrderService.AddressOption(0, null, recipient, CustomerAccountService.formatPhone(rPhone), req.zipCode(), trim(req.roadAddress()),
                trim(req.detailAddress()), trim(req.deliveryRequest()).isEmpty() ? null : trim(req.deliveryRequest()), false, ship);
        List<CartLine> lines = c.lines();
        long orderId = orders.place(new OrderService.Placement(guestId, "CUSTOMER_TYPE.GUEST", req.requestKey(), lines, c.itemsTotal(), addr, ship,
                BenefitService.Plan.none(c.itemCount()), finalAmount, c.purchaseTerms(), ipMasked, ipHash, by));
        orders.reserve(orderId, by);
        String orderNo = jdbc.sql("SELECT order_no FROM orders WHERE order_id = ?").param(orderId).query(String.class).single();

        // 3) 결제용 세션 (60분): 이 쿠키로 결제·결과 화면을 볼 수 있어요
        return new GuestCreated(orders.summary(orderNo), openSession(guestId, "SESSION_TYPE.GUEST_CHECKOUT", CHECKOUT_MINUTES, ipMasked));
    }

    // ================================================================ 주문 조회 (로그인 대신)

    /** 주문번호 + 조회 비밀번호 → 조회 세션(30분) 토큰. 5번 틀리면 30분 잠금, 잠금이 끝난 뒤 첫 시도에서 0부터(C-98) */
    @Transactional(noRollbackFor = BusinessRuleException.class)
    public String lookup(String orderNo, String password, String ipMasked) {
        long guestId = verify(orderNo, password);
        return openSession(guestId, "SESSION_TYPE.GUEST_LOOKUP", LOOKUP_MINUTES, ipMasked);
    }

    /**
     * 주문번호 + 조회 비밀번호 확인 → 비회원 고객ID. 틀리면 실패 횟수를 올리고(부르는 쪽은 noRollbackFor로 남겨요), 5번이면 30분 잠금.
     * 조회와 "회원으로 가져오기"가 같은 잠금을 써요(가져오기로 비밀번호를 무한히 맞혀 볼 수 없게)
     */
    private long verify(String orderNo, String password) {
        String no = trim(orderNo);
        Map<String, Object> g = jdbc.sql("""
                SELECT g.guest_id, g.lookup_password_hash, g.lookup_fail_count, g.lookup_locked_at, g.status,
                       g.lookup_locked_at > NOW(3) - INTERVAL %d MINUTE AS locked,
                       TIMESTAMPDIFF(MINUTE, NOW(3), g.lookup_locked_at + INTERVAL %d MINUTE) + 1 AS minutes_left
                  FROM orders o JOIN guest g ON g.guest_id = o.customer_id
                 WHERE o.order_no = ? AND o.orderer_type = 'CUSTOMER_TYPE.GUEST' FOR UPDATE""".formatted(LOCK_MINUTES, LOCK_MINUTES))
                .param(no).query().listOfRows().stream().findFirst().orElse(null);
        if (g == null) {
            passwordEncoder.matches(password == null ? "" : password, dummyHash);
            throw new BusinessRuleException(WRONG);
        }
        long guestId = ((Number) g.get("guest_id")).longValue();
        String by = "CUSTOMER:" + guestId;
        int fails = ((Number) g.get("lookup_fail_count")).intValue();
        if (g.get("lookup_locked_at") != null) {
            if (((Number) g.get("locked")).intValue() == 1) {
                // 잠김(C-98): 비밀번호를 확인하지 않고 같은 말 (맞는지 알려 주면 잠금이 소용없어요)
                passwordEncoder.matches(password == null ? "" : password, dummyHash);
                throw new BusinessRuleException(WRONG);
            }
            fails = 0;   // 잠금이 끝났어요: 0부터 다시
            jdbc.sql("UPDATE guest SET lookup_fail_count = 0, lookup_locked_at = NULL, updated_by = ? WHERE guest_id = ?").params(by, guestId).update();
        }
        if (password == null || !passwordEncoder.matches(password, (String) g.get("lookup_password_hash"))) {
            int next = fails + 1;
            jdbc.sql("UPDATE guest SET lookup_fail_count = ?, lookup_locked_at = IF(? >= ?, NOW(3), NULL), updated_by = ? WHERE guest_id = ?")
                    .params(next, next, FAIL_LIMIT, by, guestId).update();
            throw new BusinessRuleException(WRONG);
        }
        // 보관 끝·회원으로 옮김은 비밀번호가 맞을 때만 알려요 (주문번호만으로 상태를 알 수 없게)
        if ("GUEST_STATUS.DESTROYED".equals(g.get("status"))) throw new BusinessRuleException("보관 기간이 지나 조회할 수 없는 주문이에요. 고객센터로 문의해 주세요");
        if ("GUEST_STATUS.CLAIMED".equals(g.get("status"))) throw new BusinessRuleException("회원 계정으로 옮긴 주문이에요. 그 계정으로 로그인해서 주문 내역에서 보세요");
        if (fails > 0) jdbc.sql("UPDATE guest SET lookup_fail_count = 0, updated_by = ? WHERE guest_id = ?").params(by, guestId).update();
        return guestId;
    }

    // ================================================================ 회원으로 가져오기 (C-08, C-09, C-69)

    /**
     * 로그인한 회원이 주문번호 + 조회 비밀번호로 비회원 주문을 자기 계정에 연결해요.
     * - 주문의 주인(고객ID·주문자 구분)은 그대로예요(복합 FK라 바꿀 수 없음). 비회원 행에 연결된 회원ID·연결 일시를 한 번만 적어요(C-08 트리거)
     * - 정상 회원만(C-09), 결제한 주문만(결제 전 주문은 결제를 마친 뒤에)
     * - 연결하면 비회원 세션을 모두 끊어요(C-69). 비회원 개인정보는 회원 정보로 대신하니 바로 파기해요(주문의 주문자·배송지 스냅샷은 그대로)
     * - 적립·리뷰는 주문 때 비회원이었으니 생기지 않아요
     */
    @Transactional(noRollbackFor = BusinessRuleException.class)
    public String claim(long memberId, String orderNo, String password) {
        String status = jdbc.sql("SELECT status FROM member WHERE member_id = ? FOR UPDATE").param(memberId).query(String.class).single();
        if (!"MEMBER_STATUS.ACTIVE".equals(status)) throw new BusinessRuleException("정상 상태인 회원만 비회원 주문을 가져올 수 있어요");
        long guestId = verify(orderNo, password);
        String orderStatus = jdbc.sql("SELECT status FROM orders WHERE customer_id = ? LIMIT 1").param(guestId).query(String.class).single();
        if (!"ORDER_STATUS.PAID".equals(orderStatus)) throw new BusinessRuleException("결제한 주문만 가져올 수 있어요");
        String by = "CUSTOMER:" + memberId;
        int n = jdbc.sql("""
                UPDATE guest SET claimed_member_id = ?, claimed_at = NOW(3), status = 'GUEST_STATUS.CLAIMED', destroy_scheduled_at = NULL, updated_by = ?
                 WHERE guest_id = ? AND status = 'GUEST_STATUS.ACTIVE' AND claimed_member_id IS NULL""").params(memberId, by, guestId).update();
        if (n != 1) throw new BusinessRuleException("이미 다른 계정으로 옮긴 주문이에요");
        jdbc.sql("UPDATE session SET status = 'SESSION_STATUS.REVOKED', updated_by = ? WHERE customer_id = ? AND status = 'SESSION_STATUS.ACTIVE'")
                .params(by, guestId).update();
        destroyPrivacy(guestId, by);
        return jdbc.sql("SELECT order_no FROM orders WHERE customer_id = ? LIMIT 1").param(guestId).query(String.class).single();
    }

    /** 이 회원이 가져간 비회원 주문도 "내 주문"이에요. SQL에서 o.customer_id = ? 대신 쓰는 조건 (? = 회원ID 하나) */
    public static final String OWNED_BY = "? IN (o.customer_id, (SELECT gx.claimed_member_id FROM guest gx WHERE gx.guest_id = o.customer_id))";

    private void destroyPrivacy(long guestId, String by) {
        jdbc.sql("""
                UPDATE customer_privacy SET name_encrypted = NULL, name_masked = NULL, phone_encrypted = NULL, phone_hash = NULL, phone_masked = NULL,
                       email_encrypted = NULL, email_hash = NULL, email_masked = NULL, status = 'PRIVACY_STATUS.DESTROYED', destroyed_at = NOW(3),
                       updated_by = ? WHERE customer_id = ? AND status = 'PRIVACY_STATUS.KEPT'""").params(by, guestId).update();
    }

    /** 쿠키 토큰 → 살아 있는 비회원 세션의 고객ID (결제·조회 둘 다). 파기·연결된 비회원은 비어 있어요 */
    public record ActiveGuest(long guestId, long sessionId, String orderNo) {
    }

    @Transactional(readOnly = true)
    public Optional<ActiveGuest> check(String token) {
        if (token == null || token.isBlank() || token.length() > 100) return Optional.empty();
        return jdbc.sql("""
                SELECT s.customer_id, s.session_id, (SELECT o.order_no FROM orders o WHERE o.customer_id = s.customer_id LIMIT 1)
                  FROM session s JOIN guest g ON g.guest_id = s.customer_id
                 WHERE s.session_token_hash = ? AND s.session_type IN ('SESSION_TYPE.GUEST_CHECKOUT', 'SESSION_TYPE.GUEST_LOOKUP')
                   AND s.status = 'SESSION_STATUS.ACTIVE' AND s.expires_at > NOW(3) AND g.status = 'GUEST_STATUS.ACTIVE'""")
                .param(tokenHash(token)).query((rs, i) -> new ActiveGuest(rs.getLong(1), rs.getLong(2), rs.getString(3))).optional();
    }

    @Transactional
    public void logout(String token) {
        if (token == null || token.isBlank()) return;
        jdbc.sql("""
                UPDATE session SET status = 'SESSION_STATUS.ENDED', updated_by = CONCAT('CUSTOMER:', customer_id)
                 WHERE session_token_hash = ? AND status = 'SESSION_STATUS.ACTIVE'""").param(tokenHash(token)).update();
    }

    private String openSession(long guestId, String type, int minutes, String ipMasked) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String by = "CUSTOMER:" + guestId;
        jdbc.sql("""
                INSERT INTO session (customer_id, customer_type, session_type, session_token_hash, expires_at, ip_masked, created_by, updated_by)
                VALUES (?, 'CUSTOMER_TYPE.GUEST', ?, ?, NOW(3) + INTERVAL ? MINUTE, ?, ?, ?)""")
                .params(guestId, type, tokenHash(token), minutes, ipMasked, by, by).update();
        return token;
    }

    /** 회원 세션과 같은 방식(서버 비밀 키로 만든 검색값) */
    private String tokenHash(String token) {
        return crypto.hash("session:" + token);
    }

    // ================================================================ 개인정보 파기 (C-97, 정기 작업)

    /**
     * 1) 결제 없이 끝난 주문(만료·취소)의 비회원: 파기 예정 = 끝난 때 + 1일 (주문 닫을 때 넣어요)
     * 2) 결제한 주문의 모든 물건이 끝났고(확정·취소·반품 완료) 열린 클레임·환불이 없으면: 파기 예정 = 지금 + 90일
     * 3) 파기 예정이 지난 비회원: 고객 개인정보를 비우고 "파기", 비회원 "파기", 살아 있는 세션 강제 종료.
     *    주문의 주문자·배송지 스냅샷은 거래 기록이라 주문 개인정보 규칙(보관 5년)을 따로 따라요
     * 돌려준 값 = 파기한 비회원 수
     */
    @Transactional
    public int purge(String by) {
        jdbc.sql("""
                UPDATE guest g JOIN orders o ON o.customer_id = g.guest_id
                   SET g.destroy_scheduled_at = NOW(3) + INTERVAL %d DAY, g.updated_by = ?
                 WHERE g.status = 'GUEST_STATUS.ACTIVE' AND g.destroy_scheduled_at IS NULL AND o.status = 'ORDER_STATUS.PAID'
                   AND NOT EXISTS (SELECT 1 FROM order_item oi WHERE oi.order_id = o.order_id
                                    AND oi.status NOT IN ('ORDER_ITEM_STATUS.CONFIRMED', 'ORDER_ITEM_STATUS.CANCELED', 'ORDER_ITEM_STATUS.RETURNED'))
                   AND NOT EXISTS (SELECT 1 FROM claim_item ci WHERE ci.order_id = o.order_id
                                    AND ci.status NOT IN ('CLAIM_ITEM_STATUS.REFUNDED', 'CLAIM_ITEM_STATUS.EXCHANGED', 'CLAIM_ITEM_STATUS.WITHDRAWN', 'CLAIM_ITEM_STATUS.SENT_BACK'))
                   AND NOT EXISTS (SELECT 1 FROM refund r WHERE r.order_id = o.order_id AND r.status NOT IN ('REFUND_STATUS.COMPLETED', 'REFUND_STATUS.CANCELED'))"""
                .formatted(KEEP_DAYS_AFTER_DONE)).param(by).update();
        List<Long> due = jdbc.sql("""
                SELECT guest_id FROM guest WHERE status = 'GUEST_STATUS.ACTIVE' AND destroy_scheduled_at <= NOW(3) ORDER BY destroy_scheduled_at LIMIT 500""")
                .query(Long.class).list();
        for (long id : due) {
            destroyPrivacy(id, by);
            jdbc.sql("UPDATE guest SET status = 'GUEST_STATUS.DESTROYED', updated_by = ? WHERE guest_id = ?").params(by, id).update();
            jdbc.sql("UPDATE session SET status = 'SESSION_STATUS.REVOKED', updated_by = ? WHERE customer_id = ? AND status = 'SESSION_STATUS.ACTIVE'")
                    .params(by, id).update();
        }
        return due.size();
    }

    // ================================================================ 도우미

    private static String trim(String s) {
        return s == null ? "" : s.strip();
    }

    private static String digits(String s) {
        return s == null ? "" : s.replaceAll("[^0-9]", "");
    }

    private static String won(Long v) {
        return v == null ? "?" : String.format("%,d원", v);
    }
}
