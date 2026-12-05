package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import com.fashionshop.admin.AdminAccountService;
import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.admin.Totp;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.customer.CustomerAccountService;
import com.fashionshop.customer.CustomerAccountService.AddressForm;
import com.fashionshop.customer.CustomerAccountService.LoginType;
import com.fashionshop.customer.CustomerAccountService.SignupForm;
import com.fashionshop.inventory.InventoryAdminService;
import com.fashionshop.order.AdminOrderService;
import com.fashionshop.order.AdminOrderService.BulkResult;
import com.fashionshop.order.AdminOrderService.Search;
import com.fashionshop.product.admin.ProductAdminService;
import com.fashionshop.product.admin.ProductAdminService.NewProduct;
import com.fashionshop.product.admin.ProductAdminService.SizeDef;

import com.fashionshop.order.AdminShippingService;

/** 관리자 주문 관리 테스트 공용: 상품·재고 준비, 주문 만들기, 상태·재고 조회 도우미 */
abstract class AdminOrderTestBase extends IntegrationTest {

    static final AtomicInteger SEQ = new AtomicInteger();
    static final String PW = "orderPass1234";
    static final String TEMP = "tempPassword1234";
    static final String NEW_PW = "newAdminPass5678";

    @LocalServerPort int port;
    @Autowired ProductAdminService products;
    @Autowired InventoryAdminService inventory;
    @Autowired AdminAccountService admins;
    @Autowired CustomerAccountService accounts;
    @Autowired AdminOrderService adminOrders;
    @Autowired FakeToss toss;
    @Autowired JdbcTemplate jdbc;
    @Autowired AdminShippingService shipping;
    @Autowired com.fashionshop.demo.DemoProductSeeder productSeeder;
    @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbcClient;
    @org.springframework.beans.factory.annotation.Value("${shop.demo.admin-password}") String demoPassword;

    long writer;
    long approver;
    String sku;          // 29,000원, 재고 10개
    ActiveAdmin superA;  // 최고 관리자
    ActiveAdmin cs;      // 고객센터 (같은 관리자 번호에 역할만 바꿔서: 역할 검사는 역할 코드로 해요)
    ActiveAdmin wh;      // 물류센터

    @BeforeEach
    void setUp() {
        toss.reset();
        // 직원이 없으면 데모 관리자 넣기를 그대로 돌려요. 여기서 직원을 따로 만들면 데모 넣기가 "이미 있음"으로 건너뛰어서
        // 데모 관리자를 찾는 AdminAuthTest·SkeletonTest가 실행 순서에 따라 깨져요
        if (admins.countStaff() == 0) {
            new com.fashionshop.demo.DemoDataRunner(admins, demoPassword, productSeeder, jdbcClient,
                    new org.springframework.core.io.ClassPathResource("demo/없는-파일.json"), null, 0, "", passwordEncoder).run(null);
        }
        List<Long> staff = jdbc.queryForList("""
                SELECT a.admin_id FROM admin a JOIN admin_role r ON r.role_id = a.role_id
                 WHERE a.status = 'ADMIN_STATUS.ACTIVE' AND r.role_code = 'SUPER' ORDER BY a.admin_id LIMIT 2""", Long.class);
        if (staff.size() < 2) {
            long extra = admins.createActiveStaff(staff.get(0), "aoc" + System.nanoTime() % 100000 + "@example.com", "시험3", null, "SUPER",
                    "test-admin-password-1234");
            staff = List.of(staff.get(0), extra);
        }
        writer = staff.get(0);
        approver = staff.get(1);
        superA = new ActiveAdmin(writer, 0, "SUPER", true, false, true, true);
        cs = new ActiveAdmin(writer, 0, "CS", false, false, true, true);
        wh = new ActiveAdmin(approver, 0, "WAREHOUSE", false, false, true, true);

        String tag = "A" + SEQ.incrementAndGet() + System.nanoTime() % 100000;
        long top = products.createCategory(writer, null, "TOP-" + tag, "상의 " + tag, 1);
        long leaf = products.createCategory(writer, top, "TOP-TS-" + tag, "반팔티 " + tag, 1);
        long sizeGroup = products.createSizeGroup(writer, "알파벳 " + tag, List.of(new SizeDef("M", "M")));
        String colorCode = ("B" + tag).substring(0, Math.min(10, tag.length() + 1));
        long black = products.createColor(writer, colorCode, "블랙", "#111111", "블랙", 1);
        long warehouse = inventory.createWarehouse(writer, ("W" + tag).substring(0, Math.min(20, tag.length() + 1)), "창고", "12345", "경기도 시험시 1");
        long id = products.createProduct(writer, new NewProduct("P-" + tag, "시험 티셔츠 " + tag, leaf, 2026, "SEASON_TERM.SS",
                sizeGroup, "NOTICE_CATEGORY.CLOTHING", "설명", 5, null));
        long pc = products.addColor(writer, id, black);
        List<Long> skus = products.addSkusForAllSizes(writer, id, pc);
        products.addMedia(writer, id, pc, "https://images.example.com/" + tag + ".jpg", "블랙 티셔츠");
        for (long sizeId : jdbc.queryForList("SELECT size_id FROM size WHERE size_group_id = ?", Long.class, sizeGroup)) {
            products.setMeasurement(writer, id, "MEASUREMENT_ITEM.LENGTH", sizeId, new BigDecimal("70.5"));
        }
        products.setNotices(writer, id, Map.of(1, "면 100%", 2, "블랙", 3, "M", 4, "시험상사", 5, "대한민국",
                6, "찬물 손세탁", 7, "2026-03", 8, "관련 법 및 소비자분쟁해결기준에 따름", 9, "고객센터 1588-0000"));
        LocalDateTime start = jdbc.queryForObject("SELECT NOW(3)", LocalDateTime.class);
        products.createPriceDraft(writer, id, start, 29000, "첫 출시");
        products.confirmPrice(approver, id, start);
        inventory.receiveOpeningStock(writer, warehouse, Map.of(skus.get(0), 10));
        products.openSale(writer, id, null);
        sku = "P-" + tag + "-" + colorCode + "-M";
    }

    // ------------------------------------------------------------------ 주문 만들기 도우미

    /** 마지막으로 order()가 만든 고객 (고객 화면 API 시험용) */
    Member lastMember;

    record Member(long id, TestBrowser b) {
    }

    Member member() throws Exception {
        String loginId = "ao" + SEQ.incrementAndGet() + System.nanoTime() % 100000;
        String email = loginId + "@example.com";
        var code = accounts.requestSignupCode(email);
        long id = accounts.completeSignup(code.verificationId(), code.code(), new SignupForm(email, "홍길동", LocalDate.of(1990, 1, 1),
                "010-1234-5678", LoginType.OWN, loginId, PW, null, false, null)).memberId();
        accounts.addAddress(id, new AddressForm("집", "김철수", "010-2222-3333", "06236", "서울특별시 시험로 1", "101동 202호", "문 앞", true));
        TestBrowser b = new TestBrowser(port);
        assertThat(b.post("/api/auth/login", "{\"loginId\":\"" + loginId + "\",\"password\":\"" + PW + "\",\"remember\":false}").statusCode()).isEqualTo(200);
        return new Member(id, b);
    }

    static String field(String json, String name) {
        Matcher m = Pattern.compile("\"" + name + "\":\"?([^\",}]*)").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    /** 장바구니에 qty개 → 주문(결제 대기). paid=true면 카드 결제까지 */
    String order(int qty, boolean paid) throws Exception {
        Member m = member();
        lastMember = m;
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":" + qty + "}");
        String checkout = m.b().get("/api/checkout").body();
        Matcher t = Pattern.compile("\"purchaseTerms\":\\{\"termsId\":(\\d+)").matcher(checkout);
        assertThat(t.find()).as(checkout).isTrue();
        long amount = 29000L * qty + (29000L * qty >= 50000 ? 0 : 3000);
        var r = m.b().post("/api/orders", "{\"requestKey\":\"" + UUID.randomUUID() + "\",\"addressSeq\":1,\"purchaseTermsId\":" + t.group(1)
                + ",\"purchaseAgreed\":true,\"expectedAmount\":" + amount + "}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        String orderNo = field(r.body(), "orderNo");
        if (!paid) return orderNo;
        var p = m.b().post("/api/orders/" + orderNo + "/payment", "{\"method\":\"CARD\",\"termsAgreed\":true}");
        assertThat(p.statusCode()).as(p.body()).isEqualTo(200);
        String ok = m.b().post("/api/payments/confirm", "{\"paymentKey\":\"pk-" + UUID.randomUUID() + "\",\"orderId\":\"" + field(p.body(), "pgOrderNo")
                + "\",\"amount\":" + amount + "}").body();
        assertThat(ok).contains("\"result\":\"PAID\"");
        return orderNo;
    }

    List<String> itemStatuses(String orderNo) {
        return jdbc.queryForList("""
                SELECT oi.status FROM order_item oi JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY oi.order_item_seq""", String.class, orderNo);
    }

    /** 주문 상품 1번 줄의 상태 이력 사유 (순서대로) */
    List<String> itemReasons(String orderNo) {
        return jdbc.queryForList("""
                SELECT h.change_reason_type FROM order_item_status_history h JOIN orders o USING (order_id)
                 WHERE o.order_no = ? AND h.order_item_seq = 1 ORDER BY h.status_history_seq""", String.class, orderNo);
    }

    List<Map<String, Object>> shipments(String orderNo) {
        return jdbc.queryForList("""
                SELECT s.shipment_no, s.status, s.shipment_type, s.instruction_round_type, s.cancel_reason,
                       (SELECT COUNT(*) FROM shipment_item si WHERE si.shipment_id = s.shipment_id) AS items
                  FROM shipment s JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY s.shipment_id""", orderNo);
    }

    long reservedCount(String orderNo) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM stock_reservation r JOIN orders o USING (order_id)
                 WHERE o.order_no = ? AND r.status = 'RESERVATION_STATUS.RESERVED'""", Long.class, orderNo);
    }

    /** 이 SKU의 [실재고, 예약 수량] */
    long[] balance() {
        return jdbc.queryForObject("""
                SELECT SUM(b.on_hand_quantity), SUM(b.reserved_quantity) FROM stock_balance b JOIN sku k ON k.sku_id = b.sku_id
                 WHERE k.sku_code = ? AND b.grade_type = 'STOCK_GRADE.NORMAL'""", (rs, i) -> new long[] { rs.getLong(1), rs.getLong(2) }, sku);
    }

    /** 가장 작은 JPEG 머리 (사진 형식 확인용) */
    static final byte[] JPEG = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10, 'J', 'F', 'I', 'F', 0, (byte) 0xFF, (byte) 0xD9 };
    static final AtomicInteger TRACK = new AtomicInteger((int) (System.nanoTime() % 1_000_000));

    /** 겹치지 않는 송장번호 (숫자 12자리) */
    static String trackingNo() {
        return String.format("6%011d", TRACK.incrementAndGet());
    }

    /** 바코드(SKU 코드)를 qty번 찍고 포장 완료(상자 S, 사진) */
    void pickAndPack(String shipmentNo, int qty) {
        for (int i = 0; i < qty; i++) shipping.scan(wh, shipmentNo, sku);
        shipping.pack(wh, shipmentNo, "S", JPEG);
    }

    /** 결제 → 출고 지시 → 피킹·포장 → 송장 → 집하(배송 중). 돌려준 값 = 주문번호 */
    String pickedUp(int qty) throws Exception {
        String no = order(qty, true);
        assertThat(adminOrders.instruct(wh, List.of(no)).failed()).isEmpty();
        String s = (String) shipments(no).getFirst().get("shipment_no");
        pickAndPack(s, qty);
        shipping.registerTracking(wh, s, trackingNo());
        assertThat(shipping.pickUp(wh, List.of(s)).failed()).isEmpty();
        return no;
    }

    String deliveryNo(String orderNo) {
        return jdbc.queryForObject("SELECT d.delivery_no FROM delivery d JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY d.delivery_id DESC LIMIT 1",
                String.class, orderNo);
    }

    long orderIdOf(String orderNo) {
        return jdbc.queryForObject("SELECT order_id FROM orders WHERE order_no = ?", Long.class, orderNo);
    }

    String shipmentStatus(String shipmentNo) {
        return jdbc.queryForObject("SELECT status FROM shipment WHERE shipment_no = ?", String.class, shipmentNo);
    }

    TestBrowser loggedInAdmin(String role) throws Exception {
        String email = "aoh" + SEQ.incrementAndGet() + "-" + System.nanoTime() % 100000 + "@example.com";
        long id = admins.createActiveStaff(writer, email, "직원", "물류팀", role, TEMP + "-old");
        admins.reissueTempPassword(approver, id, TEMP, "테스트 임시 비밀번호");
        TestBrowser b = new TestBrowser(port);
        assertThat(b.post("/api/admin/login", "{\"email\":\"" + email + "\",\"password\":\"" + TEMP + "\",\"otp\":null}").body()).contains("SETUP");
        String secret = b.get("/api/admin/setup").body().replaceAll(".*\"otpSecret\":\"([A-Z2-7]+)\".*", "$1");
        var done = b.post("/api/admin/setup", "{\"newPassword\":\"" + NEW_PW + "\",\"otp\":\"" + Totp.codeAt(secret, Instant.now()) + "\",\"agreePledge\":true}");
        assertThat(done.statusCode()).isEqualTo(204);
        return b;
    }

    static Search all() {
        return new Search(null, null, "ORDER_NO", "", "SHIP_DUE", 1, 100);
    }

    static Search byNo(String orderNo) {
        return new Search(null, null, "ORDER_NO", orderNo, "SHIP_DUE", 1, 20);
    }
}
