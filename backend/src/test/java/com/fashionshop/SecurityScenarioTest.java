package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.benefit.AdminBenefitService;
import com.fashionshop.benefit.AdminBenefitService.PolicyForm;

/**
 * 보안 시나리오 테스트 (2026-12-24, 보안 점검 문서 11절 "테스트로 증명")
 * 다른 테스트에 흩어져 있던 것은 docs/security-tests.md 표에 테스트 이름으로 모았고, 여기에는 비어 있던 공격만 더했어요.
 *  1. IDOR 쓰기: 남의 주문을 결제·취소·포기·조회하려는 시도
 *  2. 쿠폰·적립금 동시 사용: 같은 쿠폰을 동시에 두 주문에, 남의 쿠폰, 같은 적립금을 동시에 두 번
 *  3. 결제 금액 변조: 더 많이/적게, 음수 적립금·수량
 *  4. SQL 인젝션: 검색어·정렬에 SQL 넣기
 *  5. CSRF: 토큰 없이 쓰기
 *  6. 관리자 영역: 로그인 없이, 고객 로그인으로 관리자 API
 *  7. (외부 점검 2026-12-24 뒤) 인증 코드가 어떤 응답에도 없는지, 남의 리뷰·배송지를 고치거나 지울 수 없는지
 * 상품 29,000원, 재고 10개 (AdminOrderTestBase)
 */
class SecurityScenarioTest extends AdminOrderTestBase {

    @Autowired AdminBenefitService benefits;
    @Autowired CapturingMailer mail;

    String termsId(Member m) throws Exception {
        Matcher t = Pattern.compile("\"purchaseTerms\":\\{\"termsId\":(\\d+)").matcher(m.b().get("/api/checkout").body());
        assertThat(t.find()).isTrue();
        return t.group(1);
    }

    String orderBody(String terms, long expected, Long coupon, long point) {
        return "{\"requestKey\":\"" + UUID.randomUUID() + "\",\"addressSeq\":1,\"purchaseTermsId\":" + terms + ",\"purchaseAgreed\":true,\"expectedAmount\":"
                + expected + ",\"couponIssueId\":" + coupon + ",\"pointUse\":" + point + "}";
    }

    String status(String orderNo) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE order_no = ?", String.class, orderNo);
    }

    long balance(long memberId) {
        return jdbc.queryForObject("SELECT IFNULL(MAX(balance_point), 0) FROM member_point_balance WHERE member_id = ?", Long.class, memberId);
    }

    /** 3,000원(3만 원 이상) 보상 쿠폰 1장 (BenefitFlowTest와 같은 방식) */
    long giveCoupon(long memberId) {
        for (String c : jdbc.queryForList("""
                SELECT coupon_policy_code FROM coupon_policy WHERE status = 'COUPON_POLICY_STATUS.ISSUING' AND coupon_purpose_type = 'COUPON_PURPOSE_TYPE.COMPENSATION'
                   AND coupon_kind_type = 'COUPON_KIND_TYPE.ORDER'""", String.class)) {
            benefits.setPolicyStatus(superA, c, "END");
        }
        String code = benefits.createPolicy(superA, new PolicyForm("보안 시험 3,000원", "COMPENSATION", "AMOUNT", 3000, null, 30000, false, 30,
                null, null, List.of(), null, null));
        benefits.setPolicyStatus(superA, code, "START");
        assertThat(benefits.issue(cs, code, List.of(memberId), "보안 시험").issued()).isEqualTo(1);
        return jdbc.queryForObject("SELECT coupon_issue_id FROM coupon_issue WHERE member_id = ? ORDER BY coupon_issue_id DESC LIMIT 1", Long.class, memberId);
    }

    long liveCouponUses(long couponIssueId) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM order_coupon_use WHERE coupon_issue_id = ?
                   AND status IN ('COUPON_USE_STATUS.RESERVED','COUPON_USE_STATUS.USED')""", Long.class, couponIssueId);
    }

    /** 같은 요청을 동시에 n개 보내고 응답 상태·본문을 모아요 */
    static List<String> together(int n, Callable<String> call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<String>> fs = new ArrayList<>();
            for (int i = 0; i < n; i++) fs.add(pool.submit(() -> { start.await(); return call.call(); }));
            start.countDown();
            List<String> out = new ArrayList<>();
            for (var f : fs) out.add(f.get());
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    /** 로그인 쿠키는 그대로, CSRF 머리글만 빼거나(null) 바꿔서 보내요 */
    HttpResponse<String> postWithToken(TestBrowser b, String path, String json, String token) throws Exception {
        if (b.cookie("XSRF-TOKEN") == null) b.get("/api/csrf");
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Content-Type", "application/json");
        if (token != null) req.header("X-XSRF-TOKEN", token);
        return b.http.send(req.POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    // ------------------------------------------------------------------ 1. IDOR

    @Test
    void IDOR_남의_주문은_보기_결제_취소_포기_모두_안_되고_주문은_그대로() throws Exception {
        String orderNo = order(1, false);   // 32,000원 결제 대기
        Member owner = lastMember;
        String pg = field(owner.b().post("/api/orders/" + orderNo + "/payment", "{\"method\":\"CARD\",\"termsAgreed\":true}").body(), "pgOrderNo");
        assertThat(pg).isNotBlank();
        Member thief = member();

        assertThat(thief.b().get("/api/orders/" + orderNo).statusCode()).isEqualTo(404);
        // 남의 주문은 "없는 주문"과 같은 4xx로 답하고, 상품·금액 같은 내용은 하나도 돌려주지 않아요
        for (String path : List.of("/api/orders/" + orderNo + "/claim-form", "/api/payments/" + pg + "/status")) {
            var r = thief.b().get(path);
            assertThat(r.statusCode()).as(path + " " + r.body()).isBetween(400, 499);
            assertThat(r.body()).as(path).doesNotContain("시험 티셔츠").doesNotContain("32000").doesNotContain("김철수");
        }
        for (String path : List.of("/payment", "/abandon", "/cancel", "/cancel/quote", "/confirm", "/not-received")) {
            var r = thief.b().post("/api/orders/" + orderNo + path, "{\"method\":\"CARD\",\"termsAgreed\":true,\"reasonType\":\"CHANGE_OF_MIND\"}");
            assertThat(r.statusCode()).as(path + " " + r.body()).isBetween(400, 499);
        }
        // 남의 결제창 번호로 승인 요청: 토스에 보내지도 않아요
        String confirm = thief.b().post("/api/payments/confirm", "{\"paymentKey\":\"pk-" + UUID.randomUUID() + "\",\"orderId\":\"" + pg + "\",\"amount\":32000}").body();
        assertThat(confirm).doesNotContain("\"result\":\"PAID\"");
        assertThat(toss.confirmCalls.get()).isZero();
        assertThat(status(orderNo)).isEqualTo("ORDER_STATUS.PENDING");
        // 로그인하지 않으면 401
        assertThat(new TestBrowser(port).get("/api/orders/" + orderNo).statusCode()).isEqualTo(401);
        // 주인은 그대로 결제할 수 있어요 (위 시도가 주문을 망가뜨리지 않았어요)
        String ok = owner.b().post("/api/payments/confirm", "{\"paymentKey\":\"pk-" + UUID.randomUUID() + "\",\"orderId\":\"" + pg + "\",\"amount\":32000}").body();
        assertThat(ok).contains("\"result\":\"PAID\"");
    }

    // ------------------------------------------------------------------ 2. 쿠폰·적립금

    @Test
    void 쿠폰_남의_쿠폰은_못_쓰고_같은_쿠폰을_동시에_두_주문에_써도_살아_있는_사용은_1개() throws Exception {
        Member owner = member();
        long coupon = giveCoupon(owner.id());
        owner.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":2}");   // 58,000 − 3,000 = 55,000
        String terms = termsId(owner);

        // 남의 쿠폰 번호를 넣으면 거절
        Member thief = member();
        thief.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":2}");
        var stolen = thief.b().post("/api/orders", orderBody(termsId(thief), 55000, coupon, 0));
        assertThat(stolen.statusCode()).as(stolen.body()).isNotEqualTo(200);
        assertThat(liveCouponUses(coupon)).isZero();

        // 주인이 같은 쿠폰으로 동시에 주문 4개
        List<String> results = together(4, () -> {
            var r = owner.b().post("/api/orders", orderBody(terms, 55000, coupon, 0));
            return r.statusCode() + " " + r.body();
        });
        assertThat(results).anyMatch(s -> s.startsWith("200"));
        assertThat(liveCouponUses(coupon)).as(results.toString()).isEqualTo(1);
        // 쿠폰을 잡고 있는 살아 있는 주문도 1개뿐 (나머지는 실패했거나 "새 주문으로 대체"로 취소)
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM orders o JOIN order_coupon_use u USING (order_id)
                 WHERE u.coupon_issue_id = ? AND o.status = 'ORDER_STATUS.PENDING'""", Long.class, coupon)).isLessThanOrEqualTo(1);

        // 앱 검사를 건너뛰어도 DB가 막아요: 같은 쿠폰의 살아 있는 사용을 하나 더 넣으면
        // 1차로 트리거 T19("사용 가능한 쿠폰만 사용 예정으로"), 그걸 지나도 2차로 UNIQUE(uk_order_coupon_use_1)가 막아요
        // (쿠폰을 안 쓴 다른 주문에 붙여 봐요 → "주문마다 1장" 규칙이 아니라 "쿠폰마다 살아 있는 사용 1개" 규칙에 걸려요)
        String plain = order(1, false);
        Long otherOrder = jdbc.queryForObject("SELECT order_id FROM orders WHERE order_no = ?", Long.class, plain);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO order_coupon_use (order_id, coupon_use_seq, coupon_issue_id, coupon_kind_type, eligible_amount, discount_amount, status, created_by, updated_by)
                VALUES (?, 99, ?, 'COUPON_KIND_TYPE.ORDER', 58000, 3000, 'COUPON_USE_STATUS.RESERVED', 'test', 'test')""", otherOrder, coupon))
                .isInstanceOf(org.springframework.dao.DataAccessException.class).hasMessageContaining("T19");
        // 2차 UNIQUE: 살아 있는 사용이 생기면 쿠폰이 "사용 예정"으로 바뀌어 T19가 늘 먼저 막으므로, 실제로 걸리게 만들 수는 없어요.
        // 그래서 UNIQUE 제약이 DB에 있는지만 확인해요(트리거가 빠져도 남는 두 번째 벽)
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.statistics
                 WHERE table_schema = DATABASE() AND table_name = 'order_coupon_use' AND index_name = 'uk_order_coupon_use_1' AND non_unique = 0""", Long.class))
                .isGreaterThan(0);
    }

    @Test
    void 적립금_같은_적립금을_동시에_두_주문에_써도_잔액은_음수가_안_된다() throws Exception {
        Member m = member();
        benefits.grant(cs, m.id(), 5000, "ADMIN", "보안 시험");
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":2}");   // 58,000 − 5,000 = 53,000
        String terms = termsId(m);
        List<String> results = together(4, () -> {
            var r = m.b().post("/api/orders", orderBody(terms, 53000, null, 5000));
            return r.statusCode() + " " + r.body();
        });
        assertThat(results).anyMatch(s -> s.startsWith("200"));
        assertThat(balance(m.id())).isGreaterThanOrEqualTo(0);
        // 결제 대기 주문 중 적립금을 쓴 주문은 1개뿐이고, 쓴 합이 받은 5,000을 넘지 않아요
        Long used = jdbc.queryForObject("SELECT IFNULL(SUM(point_used_amount), 0) FROM orders WHERE customer_id = ? AND status = 'ORDER_STATUS.PENDING'",
                Long.class, m.id());
        assertThat(used).as(results.toString()).isLessThanOrEqualTo(5000);
        assertThat(balance(m.id()) + used).isEqualTo(5000);
    }

    // ------------------------------------------------------------------ 3. 금액 변조

    @Test
    void 금액_변조_더_많이_적게_음수_적립금_음수_수량은_모두_거절() throws Exception {
        Member m = member();
        benefits.grant(cs, m.id(), 3000, "ADMIN", "보안 시험");
        // 음수·0 수량은 장바구니에 못 담아요
        assertThat(m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":-3}").statusCode()).isBetween(400, 499);
        assertThat(m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":0}").statusCode()).isBetween(400, 499);
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":2}");   // 58,000
        String terms = termsId(m);

        // 음수 적립금: 결제 금액을 늘리거나 적립금을 만들어 내지 못해요
        var neg = m.b().post("/api/orders", orderBody(terms, 59000, null, -1000));
        assertThat(neg.statusCode()).as(neg.body()).isNotEqualTo(200);
        assertThat(balance(m.id())).isEqualTo(3000);
        // 가진 것보다 많은 적립금
        assertThat(m.b().post("/api/orders", orderBody(terms, 54000, null, 4000)).statusCode()).isNotEqualTo(200);
        // 화면이 본 금액과 서버 계산이 다르면 주문 안 만들어요
        assertThat(m.b().post("/api/orders", orderBody(terms, 1000, null, 0)).body()).contains("결제 금액이 바뀌었어요");

        var r = m.b().post("/api/orders", orderBody(terms, 58000, null, 0));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        String orderNo = field(r.body(), "orderNo");
        String pg = field(m.b().post("/api/orders/" + orderNo + "/payment", "{\"method\":\"CARD\",\"termsAgreed\":true}").body(), "pgOrderNo");
        // 승인 금액을 더 크게 보내도 실패 (토스에 보내지 않음)
        assertThat(m.b().post("/api/payments/confirm", "{\"paymentKey\":\"pk-" + UUID.randomUUID() + "\",\"orderId\":\"" + pg + "\",\"amount\":580000}").body())
                .contains("\"result\":\"FAILED\"");
        assertThat(toss.confirmCalls.get()).isZero();
        assertThat(status(orderNo)).isNotEqualTo("ORDER_STATUS.PAID");
    }

    // ------------------------------------------------------------------ 4. SQL 인젝션

    @Test
    void SQL_인젝션_검색어와_정렬에_SQL을_넣어도_글자로만_다뤄요() throws Exception {
        TestBrowser anon = new TestBrowser(port);
        long before = jdbc.queryForObject("SELECT COUNT(*) FROM product", Long.class);
        for (String q : List.of("' OR '1'='1", "%' OR 1=1 -- ", "\"; DROP TABLE product; --", "1' UNION SELECT login_id FROM member_login --")) {
            var r = anon.get("/api/products?q=" + java.net.URLEncoder.encode(q, java.nio.charset.StandardCharsets.UTF_8));
            assertThat(r.statusCode()).as(q).isEqualTo(200);
            assertThat(r.body()).as(q).contains("\"total\":0").doesNotContain("login_id");
        }
        // 정렬은 정해 둔 값만: 모르는 값은 기본 정렬로 (SQL에 그대로 붙지 않아요)
        var sort = anon.get("/api/products?sort=" + java.net.URLEncoder.encode("price; DROP TABLE product", java.nio.charset.StandardCharsets.UTF_8));
        assertThat(sort.statusCode()).isIn(200, 400);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product", Long.class)).isEqualTo(before);
    }

    // ------------------------------------------------------------------ 5. CSRF

    @Test
    void CSRF_토큰_없는_쓰기_요청은_403이고_아무것도_안_바뀐다() throws Exception {
        Member m = member();
        String add = "{\"skuCode\":\"" + sku + "\",\"quantity\":1}";
        assertThat(postWithToken(m.b(), "/api/cart/items", add, null).statusCode()).isEqualTo(403);
        // 토큰을 가짜로 바꿔도 403 (다른 사이트는 우리 쿠키 값을 읽을 수 없어서 맞는 토큰을 못 만들어요)
        assertThat(postWithToken(m.b(), "/api/cart/items", add, "forged-token").statusCode()).isEqualTo(403);
        assertThat(m.b().get("/api/cart").body()).doesNotContain(sku);
        // 맞는 토큰이면 돼요 (막힌 이유가 토큰이었다는 확인)
        assertThat(m.b().post("/api/cart/items", add).statusCode()).isEqualTo(200);
    }

    // ------------------------------------------------------------------ 6. 관리자 영역

    @Test
    void 관리자_API는_로그인_없이도_고객_로그인으로도_안_된다() throws Exception {
        Member m = member();
        TestBrowser anon = new TestBrowser(port);
        for (String path : List.of("/api/admin/orders/all", "/api/admin/customers", "/api/admin/stats/sales", "/api/admin/me")) {
            assertThat(anon.get(path).statusCode()).as(path).isEqualTo(401);
            assertThat(m.b().get(path).statusCode()).as("고객 쿠키 " + path).isEqualTo(401);
        }
        // 쓰기도 막혀요: 고객이 쿠폰 발급·적립금 지급을 부르면
        assertThat(m.b().post("/api/admin/points/members/" + m.id() + "/grant", "{\"amount\":100000,\"reason\":\"x\"}").statusCode()).isIn(401, 403);
        assertThat(balance(m.id())).isZero();
    }

    // ------------------------------------------------------------------ 7. 외부 점검(2026-12-24) 뒤에 더한 것

    /** 응답 본문에 6자리 숫자(인증 코드처럼 생긴 것)나 demoCode가 없어야 해요. 메일함으로 간 코드와도 달라야 해요 */
    static void noCode(String body, String mailed) {
        assertThat(body).doesNotContain("demoCode").doesNotContainPattern("(?<!\\d)\\d{6}(?!\\d)");
        if (mailed != null) assertThat(body).doesNotContain(mailed);
    }

    @Test
    void 인증_코드는_어떤_응답에도_없고_메일함으로만_간다() throws Exception {
        TestBrowser anon = new TestBrowser(port);
        String email = "nocode" + System.nanoTime() % 1000000 + "@example.com";
        var signup = anon.post("/api/auth/signup/code", "{\"email\":\"" + email + "\"}");
        assertThat(signup.statusCode()).as(signup.body()).isEqualTo(200);
        noCode(signup.body(), mail.last(email));
        assertThat(mail.last(email)).matches("\\d{6}");

        var phone = anon.post("/api/auth/phone/code", "{\"phone\":\"010-5555-1212\"}");
        assertThat(phone.statusCode()).as(phone.body()).isEqualTo(200);
        noCode(phone.body(), mail.last("01055551212"));

        Member m = member();
        var myPhone = m.b().post("/api/me/phone/code", "{\"phone\":\"010-5555-3434\"}");
        assertThat(myPhone.statusCode()).as(myPhone.body()).isEqualTo(200);
        noCode(myPhone.body(), mail.last("01055553434"));

        String newEmail = "nocode-chg" + System.nanoTime() % 1000000 + "@example.com";
        var myEmail = m.b().post("/api/me/email/code", "{\"email\":\"" + newEmail + "\"}");
        assertThat(myEmail.statusCode()).as(myEmail.body()).isEqualTo(200);
        noCode(myEmail.body(), mail.last(newEmail));
        assertThat(mail.last(newEmail)).matches("\\d{6}");

        String loginId = jdbc.queryForObject("SELECT login_id FROM login_method WHERE member_id = ? AND login_id IS NOT NULL", String.class, m.id());
        var reset = anon.post("/api/auth/password-reset/code", "{\"loginId\":\"" + loginId + "\",\"email\":\"" + loginId + "@example.com\"}");
        assertThat(reset.statusCode()).isEqualTo(200);
        noCode(reset.body(), mail.last(loginId + "@example.com"));
        assertThat(reset.body()).doesNotContain("verificationId");
    }

    @Test
    void 이메일_변경으로_남의_이메일이_가입됐는지_알아낼_수_없다() throws Exception {
        Member a = member();
        Member b = member();
        String aLogin = jdbc.queryForObject("SELECT login_id FROM login_method WHERE member_id = ? AND login_id IS NOT NULL", String.class, a.id());
        String taken = aLogin + "@example.com";
        String free = "free" + System.nanoTime() % 1000000 + "@example.com";
        var t = b.b().post("/api/me/email/code", "{\"email\":\"" + taken + "\"}");
        var f = b.b().post("/api/me/email/code", "{\"email\":\"" + free + "\"}");
        assertThat(t.statusCode()).isEqualTo(f.statusCode()).isEqualTo(200);
        assertThat(t.body().replaceAll("\"verificationId\":\\d+", "")).isEqualTo(f.body().replaceAll("\"verificationId\":\\d+", ""));
        // 코드는 그 메일 주인에게만 가요. 주인이 코드를 넣어야 "이미 쓰는 이메일"을 알 수 있어요
        String vid = field(t.body(), "verificationId");
        var confirm = b.b().post("/api/me/email", "{\"email\":\"" + taken + "\",\"verificationId\":" + vid + ",\"code\":\"" + mail.last(taken) + "\"}");
        assertThat(confirm.body()).contains("이미 다른 회원이 쓰는 이메일");
    }

    @Test
    void 남의_리뷰와_배송지는_고치거나_지울_수_없다() throws Exception {
        String no = pickedUp(1);
        Member owner = lastMember;
        assertThat(shipping.deliver(wh, List.of(deliveryNo(no)), "DOOR", "문 앞 배송").failed()).isEmpty();
        String code = jdbc.queryForObject("SELECT p.product_code FROM sku k JOIN product p USING (product_id) WHERE k.sku_code = ?", String.class, sku);
        String form = "{\"orderNo\":\"" + no + "\",\"productCode\":\"" + code + "\",\"rating\":5,\"sizeFeel\":\"TRUE_TO_SIZE\",\"content\":\"핏이 예쁘고 두께도 적당해요\"}";
        var w = owner.b().postFile("/api/me/reviews", "form", form, "photos", "", new byte[0]);
        assertThat(w.statusCode()).as(w.body()).isEqualTo(200);
        long reviewId = Long.parseLong(field(w.body(), "reviewId"));

        Member other = member();
        String edit = "{\"rating\":1,\"sizeFeel\":\"SMALL\",\"content\":\"남이 바꾼 내용이에요 남이 바꾼 내용\"}";
        assertThat(other.b().postFile("/api/me/reviews/" + reviewId, "form", edit, "photos", "", new byte[0]).statusCode()).isBetween(400, 499);
        assertThat(other.b().post("/api/me/reviews/" + reviewId + "/delete", "{}").statusCode()).isBetween(400, 499);
        assertThat(jdbc.queryForMap("SELECT status, rating, review_content FROM review WHERE review_id = ?", reviewId))
                .containsEntry("rating", 5).containsEntry("review_content", "핏이 예쁘고 두께도 적당해요");

        // 배송지 번호는 회원마다 1부터라서, 남이 "1번"을 고쳐도 자기 1번만 바뀌어요. 없는 번호는 거절
        String before = jdbc.queryForObject("SELECT CONCAT(address_alias, '|', is_default) FROM member_address WHERE member_id = ? AND address_seq = 1", String.class, owner.id());
        String addr = "{\"alias\":\"해킹\",\"recipientName\":\"남\",\"recipientPhone\":\"010-9999-9999\",\"zipCode\":\"06236\",\"roadAddress\":\"서울\",\"detailAddress\":\"1\",\"deliveryRequest\":\"\",\"isDefault\":true}";
        other.b().post("/api/me/addresses/1", addr);
        other.b().post("/api/me/addresses/1/delete", "{}");
        assertThat(other.b().post("/api/me/addresses/999/delete", "{}").statusCode()).isBetween(400, 499);
        assertThat(jdbc.queryForObject("SELECT CONCAT(address_alias, '|', is_default) FROM member_address WHERE member_id = ? AND address_seq = 1", String.class, owner.id()))
                .isEqualTo(before);
    }

    @Test
    void 토스가_승인한_금액이_주문과_다르면_주문을_완료하지_않고_바로_전액_취소한다() throws Exception {
        String orderNo = order(1, false);   // 32,000원
        Member m = lastMember;
        String pg = field(m.b().post("/api/orders/" + orderNo + "/payment", "{\"method\":\"CARD\",\"termsAgreed\":true}").body(), "pgOrderNo");
        toss.script.add(FakeToss.Next.OK_WRONG_AMOUNT);
        String r = m.b().post("/api/payments/confirm", "{\"paymentKey\":\"pk-" + UUID.randomUUID() + "\",\"orderId\":\"" + pg + "\",\"amount\":32000}").body();
        assertThat(r).doesNotContain("\"result\":\"PAID\"");
        assertThat(status(orderNo)).isNotEqualTo("ORDER_STATUS.PAID");
        assertThat(toss.cancelCalls.get()).isEqualTo(1);   // 돈이 빠졌을 수 있으니 바로 전액 취소
        assertThat(jdbc.queryForObject("""
                SELECT c.cancel_reason_type FROM payment_cancel c JOIN payment p USING (payment_id) WHERE p.pg_order_no = ?""", String.class, pg))
                .isEqualTo("CANCEL_REASON_TYPE.COMPENSATION");
    }

    @Test
    void 데모_메일함_설정으로_바깥_주소에_배포하면_서버가_켜지지_않는다() {
        // 내 PC 주소면 괜찮아요
        com.fashionshop.customer.SmtpMailerGuard.check("localhost", "");
        com.fashionshop.customer.SmtpMailerGuard.check("localhost", "http://localhost:5173");
        com.fashionshop.customer.SmtpMailerGuard.check("smtp.mailgun.org", "https://shop.example.com");   // 진짜 발송 업체
        assertThatThrownBy(() -> com.fashionshop.customer.SmtpMailerGuard.check("localhost", "https://shop.example.com"))
                .hasMessageContaining("데모 메일함");
        assertThatThrownBy(() -> com.fashionshop.customer.SmtpMailerGuard.check("127.0.0.1", "https://shop.example.com"))
                .hasMessageContaining("데모 메일함");
    }

    @Test
    void https로_배포하면서_쿠키_Secure를_끄면_서버가_켜지지_않고_XSRF_쿠키는_https_요청에_Secure가_붙는다() throws Exception {
        // 3차 점검 9번 권고: 운영(https)에서 쿠키 Secure
        com.fashionshop.common.security.CookieSecureGuard.check(false, "");                       // 내 PC
        com.fashionshop.common.security.CookieSecureGuard.check(false, "http://localhost:5173");
        com.fashionshop.common.security.CookieSecureGuard.check(true, "https://shop.example.com");
        assertThatThrownBy(() -> com.fashionshop.common.security.CookieSecureGuard.check(false, "https://shop.example.com"))
                .hasMessageContaining("SHOP_COOKIE_SECURE");
        // 믿는 프록시(여기서는 127.0.0.1)가 "https로 왔어요"라고 알려 주면 XSRF-TOKEN 쿠키에 Secure가 붙어요. http면 안 붙어요
        var http = java.net.http.HttpClient.newHttpClient();
        java.util.function.Function<String, String> xsrf = proto -> {
            try {
                var b = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + "/api/csrf"));
                if (proto != null) b.header("X-Forwarded-Proto", proto);
                return http.send(b.build(), java.net.http.HttpResponse.BodyHandlers.ofString()).headers().allValues("set-cookie").stream()
                        .filter(c -> c.startsWith("XSRF-TOKEN=")).findFirst().orElse("");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        assertThat(xsrf.apply("https")).startsWith("XSRF-TOKEN=").containsIgnoringCase("; Secure");
        assertThat(xsrf.apply(null)).startsWith("XSRF-TOKEN=").doesNotContainIgnoringCase("secure");
    }

    @Test
    void 같은_주문의_결제_승인이_동시에_여러_번_와도_토스는_한_번만_부르고_쿠폰은_한_번만_쓴다() throws Exception {
        // 3차 점검 7번 권고: "동일 주문 결제 2회"를 동시에
        Member m = member();
        long coupon = giveCoupon(m.id());
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":2}");   // 58,000 − 3,000 = 55,000
        var created = m.b().post("/api/orders", orderBody(termsId(m), 55000, coupon, 0));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        String orderNo = field(created.body(), "orderNo");
        String pg = field(m.b().post("/api/orders/" + orderNo + "/payment", "{\"method\":\"CARD\",\"termsAgreed\":true}").body(), "pgOrderNo");
        String paymentKey = "pk-" + UUID.randomUUID();
        List<String> results = together(4, () -> m.b().post("/api/payments/confirm",
                "{\"paymentKey\":\"" + paymentKey + "\",\"orderId\":\"" + pg + "\",\"amount\":55000}").body());
        assertThat(results).as(results.toString()).anyMatch(r -> r.contains("\"result\":\"PAID\""));
        assertThat(toss.confirmCalls.get()).as(results.toString()).isEqualTo(1);
        assertThat(status(orderNo)).isEqualTo("ORDER_STATUS.PAID");
        assertThat(jdbc.queryForObject("SELECT status FROM coupon_issue WHERE coupon_issue_id = ?", String.class, coupon)).isEqualTo("COUPON_ISSUE_STATUS.USED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_coupon_use WHERE coupon_issue_id = ? AND status = 'COUPON_USE_STATUS.USED'", Long.class, coupon))
                .isEqualTo(1);
    }

    @Test
    void 배송_완료된_구매자도_이미지가_아닌_파일은_리뷰_반품_사진으로_못_올린다() throws Exception {
        // 3차 점검 10번: 밖에서는 배송 완료 주문이 없어 확인 못 한 부분 → 실제 구매자 경로로
        String no = pickedUp(1);
        Member m = lastMember;
        assertThat(shipping.deliver(wh, List.of(deliveryNo(no)), "DOOR", "문 앞 배송").failed()).isEmpty();
        String code = jdbc.queryForObject("SELECT p.product_code FROM sku k JOIN product p USING (product_id) WHERE k.sku_code = ?", String.class, sku);
        String form = "{\"orderNo\":\"" + no + "\",\"productCode\":\"" + code + "\",\"rating\":5,\"sizeFeel\":\"TRUE_TO_SIZE\",\"content\":\"핏이 예쁘고 두께도 적당해요\"}";
        java.util.Map<String, byte[]> fakes = new java.util.LinkedHashMap<>();
        fakes.put("x.svg", "<svg xmlns=\"http://www.w3.org/2000/svg\" onload=\"alert(1)\"><script>alert(1)</script></svg>".getBytes());
        fakes.put("shell.php", "<?php echo 'x'; ?>".getBytes());
        fakes.put("page.jpg", "<html><script>alert(1)</script></html>".getBytes());   // 이름만 jpg
        fakes.put("anim.gif", "GIF89a\u0001\u0000\u0001\u0000".getBytes());           // 허용 안 하는 형식
        fakes.put("half.jpg", new byte[] { (byte) 0xFF, (byte) 0xD8 });                    // 머리가 덜 맞음
        String claimForm = "{\"type\":\"RETURN\",\"items\":[{\"seq\":1}],\"reasonCode\":\"DEFECT\",\"detail\":\"불량\",\"pickupPlace\":\"DOOR\"}";
        for (var f : fakes.entrySet()) {
            var r = m.b().postFile("/api/me/reviews", "form", form, "photos", f.getKey(), f.getValue());
            assertThat(r.statusCode()).as(f.getKey() + " " + r.body()).isBetween(400, 499);
            assertThat(r.body()).as(f.getKey()).contains("JPG·PNG·WEBP");
            var c = m.b().postFile("/api/orders/" + no + "/claims", "form", claimForm, "photos", f.getKey(), f.getValue());
            assertThat(c.statusCode()).as("반품 " + f.getKey() + " " + c.body()).isBetween(400, 499);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review r JOIN orders o USING (order_id) WHERE o.order_no = ?", Long.class, no)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM claim c JOIN orders o USING (order_id) WHERE o.order_no = ?", Long.class, no)).isZero();
        // 진짜 JPEG는 받아요 (검사가 모두 막아 버리는 게 아님을 확인)
        var ok = m.b().postFile("/api/me/reviews", "form", form, "photos", "real.jpg", JPEG);
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
    }
}
