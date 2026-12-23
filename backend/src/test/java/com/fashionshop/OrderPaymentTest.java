package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import com.fashionshop.FakeToss.Next;
import com.fashionshop.admin.AdminAccountService;
import com.fashionshop.customer.CustomerAccountService;
import com.fashionshop.customer.CustomerAccountService.AddressForm;
import com.fashionshop.customer.CustomerAccountService.LoginType;
import com.fashionshop.customer.CustomerAccountService.SignupForm;
import com.fashionshop.inventory.InventoryAdminService;
import com.fashionshop.order.OrderJobs;
import com.fashionshop.product.admin.ProductAdminService;
import com.fashionshop.product.admin.ProductAdminService.NewProduct;
import com.fashionshop.product.admin.ProductAdminService.SizeDef;

/**
 * 주문 + 결제 (가짜 토스): 주문서·배송비 → 주문(재고 예약) → 결제 시작 → 승인 → 결제 완료(장바구니 정리·출고 기한),
 * 그리고 사고 상황: 금액 위조, 두 번 클릭, 마지막 1개 경쟁, 카드 거절 후 재시도, 응답 없음, 5xx, 결제창 닫기, 결제 시간 초과
 */
class OrderPaymentTest extends IntegrationTest {

    static final AtomicInteger SEQ = new AtomicInteger();
    static final String PW = "orderPass1234";

    @LocalServerPort int port;
    @Autowired ProductAdminService products;
    @Autowired InventoryAdminService inventory;
    @Autowired AdminAccountService admins;
    @Autowired CustomerAccountService accounts;
    @Autowired OrderJobs jobs;
    @Autowired FakeToss toss;
    @Autowired JdbcTemplate jdbc;

    long writer;
    long approver;
    String sku;     // 29,000원, 재고 5개, 1회 최대 3개
    String last;    // 29,000원, 재고 1개 (마지막 1개)

    @BeforeEach
    void setUp() {
        toss.reset();
        if (admins.countStaff() == 0) {
            long a = admins.createActiveStaff(admins.systemAdminId(), "o1@example.com", "시험1", null, "SUPER", "test-admin-password-1234");
            admins.createActiveStaff(a, "o2@example.com", "시험2", null, "SUPER", "test-admin-password-1234");
        }
        List<Long> staff = jdbc.queryForList("""
                SELECT a.admin_id FROM admin a JOIN admin_role r ON r.role_id = a.role_id
                 WHERE a.status = 'ADMIN_STATUS.ACTIVE' AND r.role_code = 'SUPER' ORDER BY a.admin_id LIMIT 2""", Long.class);
        if (staff.size() < 2) {
            long extra = admins.createActiveStaff(staff.get(0), "oc" + System.nanoTime() % 100000 + "@example.com", "시험3", null, "SUPER",
                    "test-admin-password-1234");
            staff = List.of(staff.get(0), extra);
        }
        writer = staff.get(0);
        approver = staff.get(1);
        String tag = "O" + SEQ.incrementAndGet() + System.nanoTime() % 100000;
        long top = products.createCategory(writer, null, "TOP-" + tag, "상의 " + tag, 1);
        long leaf = products.createCategory(writer, top, "TOP-TS-" + tag, "반팔티 " + tag, 1);
        long sizeGroup = products.createSizeGroup(writer, "알파벳 " + tag, List.of(new SizeDef("M", "M")));
        String colorCode = ("B" + tag).substring(0, Math.min(10, tag.length() + 1));
        long black = products.createColor(writer, colorCode, "블랙", "#111111", "블랙", 1);
        long warehouse = inventory.createWarehouse(writer, ("W" + tag).substring(0, Math.min(20, tag.length() + 1)), "창고", "12345", "경기도 시험시 1");
        product("P-" + tag, leaf, sizeGroup, black, warehouse, 5);
        product("L-" + tag, leaf, sizeGroup, black, warehouse, 1);
        sku = "P-" + tag + "-" + colorCode + "-M";
        last = "L-" + tag + "-" + colorCode + "-M";
    }

    private void product(String code, long leaf, long sizeGroup, long color, long warehouse, int stock) {
        long id = products.createProduct(writer, new NewProduct(code, "시험 티셔츠 " + code, leaf, 2026, "SEASON_TERM.SS",
                sizeGroup, "NOTICE_CATEGORY.CLOTHING", "설명", 3, null));
        long pc = products.addColor(writer, id, color);
        List<Long> skus = products.addSkusForAllSizes(writer, id, pc);
        products.addMedia(writer, id, pc, "https://images.example.com/" + code + ".jpg", "블랙 티셔츠");
        for (long sizeId : jdbc.queryForList("SELECT size_id FROM size WHERE size_group_id = ?", Long.class, sizeGroup)) {
            products.setMeasurement(writer, id, "MEASUREMENT_ITEM.LENGTH", sizeId, new BigDecimal("70.5"));
        }
        products.setNotices(writer, id, Map.of(1, "면 100%", 2, "블랙", 3, "M", 4, "시험상사", 5, "대한민국",
                6, "찬물 손세탁", 7, "2026-03", 8, "관련 법 및 소비자분쟁해결기준에 따름", 9, "고객센터 1588-0000"));
        LocalDateTime start = jdbc.queryForObject("SELECT NOW(3)", LocalDateTime.class);
        products.createPriceDraft(writer, id, start, 29000, "첫 출시");
        products.confirmPrice(approver, id, start);
        inventory.receiveOpeningStock(writer, warehouse, Map.of(skus.get(0), stock));
        products.openSale(writer, id, null);
    }

    /** 회원 + 배송지(zip) + 로그인한 브라우저 */
    record Member(long id, TestBrowser b) {
    }

    private Member member(String zip) throws Exception {
        String loginId = "op" + SEQ.incrementAndGet() + System.nanoTime() % 100000;
        String email = loginId + "@example.com";
        var code = accounts.requestSignupCode(email);
        long id = accounts.completeSignup(code.verificationId(), code.code(), new SignupForm(email, "주문자", LocalDate.of(1990, 1, 1),
                "010-1234-5678", LoginType.OWN, loginId, PW, null, false, null)).memberId();
        accounts.addAddress(id, new AddressForm("집", "받는이", "010-2222-3333", zip, "서울특별시 시험로 1", "101동 202호", "문 앞", true));
        TestBrowser b = new TestBrowser(port);
        assertThat(b.post("/api/auth/login", "{\"loginId\":\"" + loginId + "\",\"password\":\"" + PW + "\",\"remember\":false}").statusCode()).isEqualTo(200);
        return new Member(id, b);
    }

    static String field(String json, String name) {
        Matcher m = Pattern.compile("\"" + name + "\":\"?([^\",}]*)").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    private long termsId(TestBrowser b) throws Exception {
        String body = b.get("/api/checkout").body();
        Matcher m = Pattern.compile("\"purchaseTerms\":\\{\"termsId\":(\\d+)").matcher(body);
        assertThat(m.find()).as(body).isTrue();
        return Long.parseLong(m.group(1));
    }

    private String createOrder(Member m, long expected, String key) throws Exception {
        var r = m.b().post("/api/orders", "{\"requestKey\":\"" + key + "\",\"addressSeq\":1,\"purchaseTermsId\":" + termsId(m.b())
                + ",\"purchaseAgreed\":true,\"expectedAmount\":" + expected + "}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return field(r.body(), "orderNo");
    }

    private String startPayment(Member m, String orderNo, String method) throws Exception {
        var r = m.b().post("/api/orders/" + orderNo + "/payment", "{\"method\":\"" + method + "\",\"termsAgreed\":true}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return field(r.body(), "pgOrderNo");
    }

    private String confirm(Member m, String pgOrderNo, String paymentKey, long amount) throws Exception {
        return m.b().post("/api/payments/confirm", "{\"paymentKey\":\"" + paymentKey + "\",\"orderId\":\"" + pgOrderNo + "\",\"amount\":" + amount + "}").body();
    }

    private String status(String orderNo) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE order_no = ?", String.class, orderNo);
    }

    private long reserved(String skuCode) {
        return jdbc.queryForObject("SELECT SUM(b.reserved_quantity) FROM stock_balance b JOIN sku k ON k.sku_id = b.sku_id WHERE k.sku_code = ?",
                Long.class, skuCode);
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }

    // ---------------------------------------------------------------------------------------------

    @Test
    void 장바구니에서_고른_상품을_주문하고_카드로_결제하면_결제_완료되고_장바구니에서_빠진다() throws Exception {
        Member m = member("06236");
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":2}");
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + last + "\",\"quantity\":1}");
        m.b().post("/api/cart/items/" + last, "{\"selected\":false}");   // 이건 이번에 안 사요

        // 주문서: 29,000 × 2 = 58,000 → 5만 원 이상이라 배송비 0
        String checkout = m.b().get("/api/checkout").body();
        assertThat(checkout).contains("\"itemsTotal\":58000").contains("\"baseFee\":0").contains("\"problems\":[]")
                .contains("받는이").contains("101동 202호").contains("구매 조건 확인");

        // 화면이 본 금액과 다르면 주문을 만들지 않아요
        var wrong = m.b().post("/api/orders", "{\"requestKey\":\"" + key() + "\",\"addressSeq\":1,\"purchaseTermsId\":" + termsId(m.b())
                + ",\"purchaseAgreed\":true,\"expectedAmount\":61000}");
        assertThat(wrong.body()).contains("결제 금액이 바뀌었어요");
        var noAgree = m.b().post("/api/orders", "{\"requestKey\":\"" + key() + "\",\"addressSeq\":1,\"purchaseTermsId\":" + termsId(m.b())
                + ",\"purchaseAgreed\":false,\"expectedAmount\":58000}");
        assertThat(noAgree.body()).contains("구매 조건");

        String orderNo = createOrder(m, 58000, key());
        assertThat(orderNo).matches("\\d{8}-\\d{8}");
        assertThat(status(orderNo)).isEqualTo("ORDER_STATUS.PENDING");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_item oi JOIN orders o USING (order_id) WHERE o.order_no = ?", Long.class, orderNo))
                .isEqualTo(2);   // 물건 1개 = 1줄
        assertThat(reserved(sku)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_status_history h JOIN orders o USING (order_id) WHERE o.order_no = ?", Long.class, orderNo))
                .isEqualTo(1);

        // 계좌이체 같은 수단은 받지 않아요 (카드·토스페이만)
        assertThat(m.b().post("/api/orders/" + orderNo + "/payment", "{\"method\":\"TRANSFER\",\"termsAgreed\":true}").body()).contains("카드·토스페이");
        String pg = startPayment(m, orderNo, "CARD");

        // 주소창의 금액을 바꿔 보내면 토스에 승인을 보내지 않고 실패
        // (위조는 이 결제창 시도만 실패시켜요 → 다시 결제창을 열어야 해요)
        String forged = confirm(m, pg, "pk-forged-" + key(), 100);
        assertThat(forged).contains("\"result\":\"FAILED\"");
        assertThat(toss.confirmCalls.get()).isZero();

        pg = startPayment(m, orderNo, "CARD");
        String paymentKey = "pk-" + key();
        String ok = confirm(m, pg, paymentKey, 58000);
        assertThat(ok).contains("\"result\":\"PAID\"").contains(orderNo);
        assertThat(status(orderNo)).isEqualTo("ORDER_STATUS.PAID");
        assertThat(confirm(m, pg, paymentKey, 58000)).contains("\"result\":\"PAID\"");   // 성공 화면 새로고침: 다시 승인하지 않아요
        assertThat(toss.confirmCalls.get()).isEqualTo(1);

        // 결제 완료 연쇄: 주문 상품 결제 완료, 예약 만료 없음(출고까지 유지), 출고 기한, 수단 상세, 결제 상태 이력
        assertThat(jdbc.queryForList("SELECT DISTINCT oi.status FROM order_item oi JOIN orders o USING (order_id) WHERE o.order_no = ?", String.class, orderNo))
                .containsExactly("ORDER_ITEM_STATUS.PAID");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM stock_reservation r JOIN orders o USING (order_id)
                 WHERE o.order_no = ? AND r.status = 'RESERVATION_STATUS.RESERVED' AND r.expires_at IS NULL""", Long.class, orderNo)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_item oi JOIN orders o USING (order_id) WHERE o.order_no = ? AND oi.ship_due_date > CURDATE()",
                Long.class, orderNo)).isEqualTo(2);
        assertThat(jdbc.queryForMap("""
                SELECT d.card_issuer_code, d.card_type FROM payment_method_detail d JOIN payment p USING (payment_id) WHERE p.pg_order_no = ?""", pg))
                .containsEntry("card_issuer_code", "CARD_ISSUER.SHINHAN").containsEntry("card_type", "CARD_TYPE.CREDIT");
        assertThat(jdbc.queryForList("""
                SELECT h.change_reason_type FROM payment_status_history h JOIN payment p USING (payment_id) WHERE p.pg_order_no = ? ORDER BY h.history_seq""", String.class, pg))
                .containsExactly("PAYMENT_STATUS_REASON_TYPE.OPENED", "PAYMENT_STATUS_REASON_TYPE.APPROVED");

        // O-181: 결제한 SKU만 장바구니에서 빠지고, 고르지 않은 상품은 남아요
        String cart = m.b().get("/api/cart").body();
        assertThat(cart).doesNotContain(sku).contains(last);

        // 내 주문: 목록·상세. 다른 회원은 같은 주문번호를 "없음"으로 받아요
        assertThat(m.b().get("/api/orders").body()).contains(orderNo).contains("PAID");
        assertThat(m.b().get("/api/orders/" + orderNo).body()).contains("\"finalAmount\":58000").contains("\"quantity\":2").contains("신한");
        Member other = member("06236");
        assertThat(other.b().get("/api/orders/" + orderNo).statusCode()).isEqualTo(404);
        assertThat(new TestBrowser(port).get("/api/orders").statusCode()).isEqualTo(401);
    }

    @Test
    void 주문서에서_고른_배송_요청이_그_주문에만_저장되고_안_보내면_주소록_요청을_쓴다() throws Exception {
        Member m = member("06236");   // 주소록 요청: "문 앞"
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":2}");
        String base = "{\"addressSeq\":1,\"purchaseTermsId\":" + termsId(m.b()) + ",\"purchaseAgreed\":true,\"expectedAmount\":58000";

        // 요청을 안 보내면(옛 화면·에이전트) 주소록 값
        String first = createOrder(m, 58000, key());
        assertThat(m.b().get("/api/orders/" + first).body()).contains("\"deliveryRequest\":\"문 앞\"");

        // 100자가 넘으면 막아요 (전에는 길이 제한이 없었어요)
        var tooLong = m.b().post("/api/orders", base + ",\"requestKey\":\"" + key() + "\",\"deliveryRequest\":\"" + "가".repeat(101) + "\"}");
        assertThat(tooLong.body()).contains("100자까지");

        // 목록에서 고른 요청은 이 주문에만. 주소록은 그대로
        var picked = m.b().post("/api/orders", base + ",\"requestKey\":\"" + key() + "\",\"deliveryRequest\":\" 부재 시 경비실에 맡겨 주세요. \"}");
        assertThat(picked.statusCode()).as(picked.body()).isEqualTo(200);
        assertThat(m.b().get("/api/orders/" + field(picked.body(), "orderNo")).body()).contains("\"deliveryRequest\":\"부재 시 경비실에 맡겨 주세요.\"");
        assertThat(m.b().get("/api/me/addresses").body()).contains("문 앞").doesNotContain("경비실");

        // 빈 값 = 이번 주문은 요청 없음
        var none = m.b().post("/api/orders", base + ",\"requestKey\":\"" + key() + "\",\"deliveryRequest\":\"\"}");
        assertThat(m.b().get("/api/orders/" + field(none.body(), "orderNo")).body()).contains("\"deliveryRequest\":null");
    }

    @Test
    void 제주_배송비와_두_번_클릭_그리고_새_주문이_이전_결제_대기_주문을_대체한다() throws Exception {
        Member m = member("63100");   // 제주
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":1}");
        // 29,000 → 기본 3,000 + 제주 3,000
        assertThat(m.b().get("/api/checkout").body()).contains("\"zoneType\":\"JEJU\"").contains("\"baseFee\":3000").contains("\"surchargeFee\":3000");

        String k = key();
        String first = createOrder(m, 35000, k);
        assertThat(createOrder(m, 35000, k)).isEqualTo(first);   // 같은 요청 키 = 같은 주문
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE customer_id = ?", Long.class, m.id())).isEqualTo(1);
        assertThat(reserved(sku)).isEqualTo(1);

        // 앞 주문의 결제창을 열어 둔 채(승인 요청 전) 새 주문을 만들면: 그 결제는 "새 시도로 대체", 주문도 대체
        String pgFirst = startPayment(m, first, "CARD");
        String second = createOrder(m, 35000, key());
        assertThat(second).isNotEqualTo(first);
        assertThat(status(first)).isEqualTo("ORDER_STATUS.CANCELED");
        assertThat(jdbc.queryForObject("SELECT status FROM payment WHERE pg_order_no = ?", String.class, pgFirst)).isEqualTo("PAYMENT_STATUS.ABORTED");
        // 옛 결제창에서 뒤늦게 결제를 끝내도 승인 요청을 보내지 않아요 (돈이 빠지지 않음)
        assertThat(confirm(m, pgFirst, "pk-late-" + key(), 35000)).contains("\"result\":\"FAILED\"");
        assertThat(toss.confirmCalls.get()).isZero();
        assertThat(jdbc.queryForObject("SELECT o2.order_no FROM orders o1 JOIN orders o2 ON o2.order_id = o1.replaced_by_order_id WHERE o1.order_no = ?",
                String.class, first)).isEqualTo(second);
        assertThat(reserved(sku)).isEqualTo(1);   // 앞 주문 예약은 풀리고 새 주문이 1개 예약
    }

    @Test
    void 마지막_1개는_먼저_주문한_사람만_예약되고_결제창을_닫으면_다시_결제하거나_취소할_수_있다() throws Exception {
        Member a = member("06236");
        Member b = member("06236");
        a.b().post("/api/cart/items", "{\"skuCode\":\"" + last + "\",\"quantity\":1}");
        b.b().post("/api/cart/items", "{\"skuCode\":\"" + last + "\",\"quantity\":1}");
        String orderA = createOrder(a, 32000, key());

        // B는 주문서에서 이미 "품절"로 보이고, 주문도 안 돼요
        var rb = b.b().post("/api/orders", "{\"requestKey\":\"" + key() + "\",\"addressSeq\":1,\"purchaseTermsId\":" + termsId(b.b())
                + ",\"purchaseAgreed\":true,\"expectedAmount\":32000}");
        assertThat(rb.statusCode()).isEqualTo(400);
        assertThat(rb.body()).contains("품절");

        // A가 결제창을 닫음 → 결제는 포기, 주문은 그대로 결제 대기(다시 결제 가능)
        String pg = startPayment(a, orderA, "TOSSPAY");
        assertThat(a.b().post("/api/payments/fail", "{\"orderId\":\"" + pg + "\",\"code\":\"PAY_PROCESS_CANCELED\",\"message\":\"사용자가 결제를 취소했습니다\"}").body())
                .contains("\"result\":\"FAILED\"").contains("다시 시도");
        assertThat(jdbc.queryForObject("SELECT status FROM payment WHERE pg_order_no = ?", String.class, pg)).isEqualTo("PAYMENT_STATUS.ABORTED");
        assertThat(status(orderA)).isEqualTo("ORDER_STATUS.PENDING");

        // 결제창을 연 채로 다시 열면 앞 시도는 "새 시도로 대체"
        String pg2 = startPayment(a, orderA, "TOSSPAY");
        String pg3 = startPayment(a, orderA, "TOSSPAY");
        assertThat(jdbc.queryForObject("SELECT status FROM payment WHERE pg_order_no = ?", String.class, pg2)).isEqualTo("PAYMENT_STATUS.ABORTED");

        // 결제창이 열려 있으면(진행 중) 취소를 막고, 닫은 뒤 취소하면 예약이 풀려 B가 살 수 있어요
        a.b().post("/api/payments/fail", "{\"orderId\":\"" + pg3 + "\",\"code\":\"USER_CANCEL\",\"message\":\"x\"}");
        assertThat(a.b().post("/api/orders/" + orderA + "/abandon", "{}").statusCode()).isEqualTo(200);
        assertThat(status(orderA)).isEqualTo("ORDER_STATUS.CANCELED");
        assertThat(reserved(last)).isZero();
        String orderB = createOrder(b, 32000, key());
        String pgB = startPayment(b, orderB, "TOSSPAY");
        toss.script.add(Next.OK_TOSSPAY);
        assertThat(confirm(b, pgB, "pk-" + key(), 32000)).contains("\"result\":\"PAID\"");
        assertThat(jdbc.queryForMap("""
                SELECT d.method_type, d.easy_pay_provider_type, d.easy_pay_method_type FROM payment_method_detail d JOIN payment p USING (payment_id)
                 WHERE p.pg_order_no = ?""", pgB))
                .containsEntry("method_type", "PAYMENT_METHOD_TYPE.EASY_PAY").containsEntry("easy_pay_method_type", "EASY_PAY_METHOD_TYPE.CARD");
    }

    @Test
    void 카드사가_거절하면_실패로_남고_다시_결제할_수_있다() throws Exception {
        Member m = member("06236");
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":1}");
        String orderNo = createOrder(m, 32000, key());
        // 위젯 입력 확인(카드사를 안 고름)은 "카드사 거절"이 아니라 "포기"로 남겨요 (돈과 무관, 안내 문구도 다시 시도)
        String pg0 = startPayment(m, orderNo, "CARD");
        assertThat(m.b().post("/api/payments/fail", "{\"orderId\":\"" + pg0 + "\",\"code\":\"NEED_CARD_PAYMENT_DETAIL\",\"message\":\"카드 결제 정보를 선택해주세요.\"}").body())
                .doesNotContain("카드사에서");
        assertThat(jdbc.queryForObject("SELECT status FROM payment WHERE pg_order_no = ?", String.class, pg0)).isEqualTo("PAYMENT_STATUS.ABORTED");
        String pg = startPayment(m, orderNo, "CARD");
        toss.script.add(Next.REJECT);
        assertThat(confirm(m, pg, "pk-" + key(), 32000)).contains("\"result\":\"FAILED\"").contains("카드사");
        assertThat(jdbc.queryForMap("SELECT status, fail_code FROM payment WHERE pg_order_no = ?", pg))
                .containsEntry("status", "PAYMENT_STATUS.FAILED").containsEntry("fail_code", "REJECT_CARD_COMPANY");
        assertThat(status(orderNo)).isEqualTo("ORDER_STATUS.PENDING");

        String pg2 = startPayment(m, orderNo, "CARD");
        assertThat(confirm(m, pg2, "pk-" + key(), 32000)).contains("\"result\":\"PAID\"");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment p JOIN orders o USING (order_id) WHERE o.order_no = ?", Long.class, orderNo))
                .isEqualTo(3);   // 결제 1행 = 결제창 1번 (포기 1 + 거절 1 + 완료 1, 실패도 남아요)
    }

    @Test
    void 응답이_없으면_확인_필요로_두고_조회해서_결제됐으면_완료한다() throws Exception {
        Member m = member("06236");
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":1}");
        String orderNo = createOrder(m, 32000, key());

        // (1) 토스에서는 결제됐는데 응답만 못 받음 → "확인 중" → 조회해 보니 DONE → 결제 완료
        String pg = startPayment(m, orderNo, "CARD");
        toss.script.add(Next.NO_RESPONSE_APPLIED);
        String pk = "pk-" + key();
        assertThat(confirm(m, pg, pk, 32000)).contains("\"result\":\"PROCESSING\"");
        assertThat(jdbc.queryForObject("SELECT status FROM payment WHERE pg_order_no = ?", String.class, pg)).isEqualTo("PAYMENT_STATUS.UNKNOWN");
        // 확인 중에는 주문을 취소·만료할 수 없어요 (돈이 빠졌을 수 있어서, O-128)
        assertThat(m.b().post("/api/orders/" + orderNo + "/abandon", "{}").body()).contains("확인하는 중");
        jdbc.update("UPDATE payment SET last_pg_checked_at = NOW(3) - INTERVAL 10 SECOND WHERE pg_order_no = ?", pg);
        assertThat(m.b().get("/api/payments/" + pg + "/status").body()).contains("\"result\":\"PAID\"");
        assertThat(status(orderNo)).isEqualTo("ORDER_STATUS.PAID");
        assertThat(jdbc.queryForList("""
                SELECT h.change_reason_type FROM payment_status_history h JOIN payment p USING (payment_id) WHERE p.pg_order_no = ? ORDER BY h.history_seq""", String.class, pg))
                .containsExactly("PAYMENT_STATUS_REASON_TYPE.OPENED", "PAYMENT_STATUS_REASON_TYPE.NO_RESPONSE", "PAYMENT_STATUS_REASON_TYPE.PG_QUERY");

        // (2) 응답도 없고 결제도 안 됨 → 정기 작업이 10분 안에 같은 멱등키로 다시 승인 → 완료
        Member n = member("06236");
        n.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":1}");
        String order2 = createOrder(n, 32000, key());
        String pg2 = startPayment(n, order2, "CARD");
        toss.script.add(Next.NO_RESPONSE_NOT_APPLIED);
        assertThat(confirm(n, pg2, "pk-" + key(), 32000)).contains("PROCESSING");
        String keyBefore = jdbc.queryForObject("SELECT confirm_idempotency_key FROM payment WHERE pg_order_no = ?", String.class, pg2);
        jdbc.update("UPDATE payment SET last_pg_checked_at = NULL WHERE pg_order_no = ?", pg2);
        jobs.runOnce();
        assertThat(status(order2)).isEqualTo("ORDER_STATUS.PAID");
        assertThat(jdbc.queryForObject("SELECT confirm_idempotency_key FROM payment WHERE pg_order_no = ?", String.class, pg2)).isEqualTo(keyBefore);
    }

    @Test
    void 토스_5xx면_조회하고_결제_안_됐을_때만_새_키로_다시_보낸다() throws Exception {
        Member m = member("06236");
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":1}");
        String orderNo = createOrder(m, 32000, key());
        String pg = startPayment(m, orderNo, "CARD");
        toss.script.add(Next.SERVER_ERROR);
        assertThat(confirm(m, pg, "pk-" + key(), 32000)).contains("\"result\":\"PAID\"");
        assertThat(toss.confirmCalls.get()).isEqualTo(2);
        assertThat(toss.queryCalls.get()).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT confirm_retry_count, confirm_idempotency_key FROM payment WHERE pg_order_no = ?", pg))
                .containsEntry("confirm_retry_count", 1).containsEntry("confirm_idempotency_key", "confirm-" + pg + "-r1");

        // 5xx가 계속되면 3번까지만 다시 보내고 실패 ("다른 결제 수단" 안내)
        Member n = member("06236");
        n.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":1}");
        String order2 = createOrder(n, 32000, key());
        String pg2 = startPayment(n, order2, "CARD");
        for (int i = 0; i < 4; i++) toss.script.add(Next.SERVER_ERROR);
        assertThat(confirm(n, pg2, "pk-" + key(), 32000)).contains("FAILED").contains("다른 결제 수단");
        assertThat(jdbc.queryForObject("SELECT confirm_retry_count FROM payment WHERE pg_order_no = ?", Integer.class, pg2)).isEqualTo(3);
    }

    @Test
    void 결제_시간이_지나면_정기_작업이_주문을_만료하고_재고_예약을_푼다() throws Exception {
        Member m = member("06236");
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + last + "\",\"quantity\":1}");
        String orderNo = createOrder(m, 32000, key());
        String pg = startPayment(m, orderNo, "CARD");   // 결제창만 열고 돌아오지 않음
        assertThat(reserved(last)).isEqualTo(1);
        jdbc.update("UPDATE orders SET created_at = NOW(3) - INTERVAL 70 MINUTE, payment_expires_at = NOW(3) - INTERVAL 1 MINUTE WHERE order_no = ?", orderNo);

        jobs.runOnce();
        assertThat(jdbc.queryForObject("SELECT status FROM payment WHERE pg_order_no = ?", String.class, pg)).isEqualTo("PAYMENT_STATUS.EXPIRED");
        assertThat(status(orderNo)).isEqualTo("ORDER_STATUS.EXPIRED");
        assertThat(jdbc.queryForObject("""
                SELECT n.status FROM member_notification n JOIN orders o USING (order_id)
                 WHERE o.order_no = ? AND n.notification_type = 'NOTIFICATION_TYPE.PAYMENT_EXPIRED'""", String.class, orderNo))
                .isEqualTo("NOTIFICATION_STATUS.SENT");   // 결제 기한 만료 알림 (같은 작업이 바로 보내요)
        assertThat(reserved(last)).isZero();
        assertThat(jdbc.queryForList("SELECT DISTINCT r.status FROM stock_reservation r JOIN orders o USING (order_id) WHERE o.order_no = ?", String.class, orderNo))
                .containsExactly("RESERVATION_STATUS.EXPIRED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_orderer oo JOIN orders o USING (order_id) WHERE o.order_no = ? AND oo.destroy_scheduled_at IS NOT NULL",
                Long.class, orderNo)).isEqualTo(1);   // 결제 전 만료 → 개인정보 + 1일 뒤 파기 예정
        // 만료된 주문은 결제를 시작할 수 없어요
        assertThat(m.b().post("/api/orders/" + orderNo + "/payment", "{\"method\":\"CARD\",\"termsAgreed\":true}").body()).contains("결제 대기 중인 주문이 아니에요");
    }
}
