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

/**
 * 관리자 주문 관리 1단계 시나리오: 배송 준비중 → 출고 지시 → 배송 대기, 배송 보류·해제, 출고 취소 후 재지시,
 * 일괄 처리 일부 실패, 동시 지시, 역할, 출고 완료 뒤 취소 불가, 그리고 HTTP 화면 API.
 * 단계마다 주문 상품 상태·이력 사유·재고 예약·잔고를 실제 값으로 대조해요.
 */
class AdminOrderTest extends IntegrationTest {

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

    long writer;
    long approver;
    String sku;          // 29,000원, 재고 10개
    ActiveAdmin superA;  // 최고 관리자
    ActiveAdmin cs;      // 고객센터 (같은 관리자 번호에 역할만 바꿔서: 역할 검사는 역할 코드로 해요)
    ActiveAdmin wh;      // 물류센터

    @BeforeEach
    void setUp() {
        toss.reset();
        if (admins.countStaff() == 0) {
            long a = admins.createActiveStaff(admins.systemAdminId(), "ao1@example.com", "시험1", null, "SUPER", "test-admin-password-1234");
            admins.createActiveStaff(a, "ao2@example.com", "시험2", null, "SUPER", "test-admin-password-1234");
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

    record Member(long id, TestBrowser b) {
    }

    private Member member() throws Exception {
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
    private String order(int qty, boolean paid) throws Exception {
        Member m = member();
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

    private List<String> itemStatuses(String orderNo) {
        return jdbc.queryForList("""
                SELECT oi.status FROM order_item oi JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY oi.order_item_seq""", String.class, orderNo);
    }

    /** 주문 상품 1번 줄의 상태 이력 사유 (순서대로) */
    private List<String> itemReasons(String orderNo) {
        return jdbc.queryForList("""
                SELECT h.change_reason_type FROM order_item_status_history h JOIN orders o USING (order_id)
                 WHERE o.order_no = ? AND h.order_item_seq = 1 ORDER BY h.status_history_seq""", String.class, orderNo);
    }

    private List<Map<String, Object>> shipments(String orderNo) {
        return jdbc.queryForList("""
                SELECT s.shipment_no, s.status, s.shipment_type, s.instruction_round_type, s.cancel_reason,
                       (SELECT COUNT(*) FROM shipment_item si WHERE si.shipment_id = s.shipment_id) AS items
                  FROM shipment s JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY s.shipment_id""", orderNo);
    }

    private long reservedCount(String orderNo) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM stock_reservation r JOIN orders o USING (order_id)
                 WHERE o.order_no = ? AND r.status = 'RESERVATION_STATUS.RESERVED'""", Long.class, orderNo);
    }

    /** 이 SKU의 [실재고, 예약 수량] */
    private long[] balance() {
        return jdbc.queryForObject("""
                SELECT SUM(b.on_hand_quantity), SUM(b.reserved_quantity) FROM stock_balance b JOIN sku k ON k.sku_id = b.sku_id
                 WHERE k.sku_code = ? AND b.grade_type = 'STOCK_GRADE.NORMAL'""", (rs, i) -> new long[] { rs.getLong(1), rs.getLong(2) }, sku);
    }

    private static Search all() {
        return new Search(null, null, "ORDER_NO", "", "SHIP_DUE", 1, 100);
    }

    private static Search byNo(String orderNo) {
        return new Search(null, null, "ORDER_NO", orderNo, "SHIP_DUE", 1, 20);
    }

    // ------------------------------------------------------------------ 시나리오

    @Test
    void 시나리오1_결제_완료_주문을_출고_지시하면_상품_준비_중이_되고_배송_대기로_넘어간다() throws Exception {
        String no = order(2, true);
        long[] before = balance();

        // 단계 1: 배송 준비중 목록에 있어요 (수량 2, 금액 58,000원, 가린 이름, 출고 기한)
        var prep = adminOrders.prepareList(superA, "PREPARE", byNo(no));
        assertThat(prep.total()).isEqualTo(1);
        var row = prep.items().getFirst();
        assertThat(row.quantity()).isEqualTo(2);
        assertThat(row.finalAmount()).isEqualTo(58000);
        assertThat(row.ordererName()).isEqualTo("홍*동");
        assertThat(row.recipientName()).isEqualTo("김*수");
        assertThat(row.orderName()).startsWith("시험 티셔츠").doesNotContain(" 외 ");
        assertThat(row.shipDueDate()).isAfter(LocalDate.now());
        assertThat(itemStatuses(no)).containsOnly("ORDER_ITEM_STATUS.PAID");

        // 단계 2: 출고 지시 → 출고 1건(일반·출고 지시·회차), 출고 상품 2줄
        BulkResult r = adminOrders.instruct(wh, List.of(no));
        assertThat(r.failed()).isEmpty();
        assertThat(r.succeeded()).hasSize(1).first().asString().startsWith(no + " → S");
        var s = shipments(no);
        assertThat(s).hasSize(1);
        assertThat(s.getFirst()).containsEntry("status", "SHIPMENT_STATUS.INSTRUCTED").containsEntry("shipment_type", "DELIVERY_TYPE.NORMAL")
                .containsEntry("items", 2L);
        assertThat((String) s.getFirst().get("instruction_round_type")).isIn("INSTRUCTION_ROUND_TYPE.AM", "INSTRUCTION_ROUND_TYPE.PM");
        // 출고 상품은 각자 자기 예약을 가리키고, 실제 출고 SKU는 일단 주문 SKU
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM shipment_item si JOIN stock_reservation r ON r.stock_reservation_id = si.stock_reservation_id
                  JOIN order_item oi ON oi.order_id = si.order_id AND oi.order_item_seq = si.order_item_seq
                  JOIN orders o ON o.order_id = si.order_id
                 WHERE o.order_no = ? AND r.order_item_seq = si.order_item_seq AND si.shipped_sku_id = oi.sku_id
                   AND si.pick_location_id = r.stock_location_id AND si.status = 'SHIPMENT_ITEM_STATUS.WAITING'""", Long.class, no)).isEqualTo(2);

        // 단계 3: 주문 상품 = 상품 준비 중, 이력 사유 = 출고 준비. 주문 상태(돈)는 그대로 결제 완료
        assertThat(itemStatuses(no)).containsOnly("ORDER_ITEM_STATUS.PREPARING");
        assertThat(itemReasons(no)).containsExactly("ORDER_ITEM_STATUS_REASON_TYPE.CREATED", "ORDER_ITEM_STATUS_REASON_TYPE.PAID",
                "ORDER_ITEM_STATUS_REASON_TYPE.PREPARE");
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_no = ?", String.class, no)).isEqualTo("ORDER_STATUS.PAID");

        // 단계 4: 재고는 아직 안 줄어요 (출고 완료 = 택배 집하 때 차감). 예약 2건 그대로
        assertThat(reservedCount(no)).isEqualTo(2);
        assertThat(balance()).containsExactly(before);

        // 단계 5: 목록 이동 — 배송 준비중에서 빠지고 배송 대기에 1건(수량 2)
        assertThat(adminOrders.prepareList(superA, "PREPARE", byNo(no)).total()).isZero();
        var waiting = adminOrders.waitingList(superA, byNo(no));
        assertThat(waiting.total()).isEqualTo(1);
        assertThat(waiting.items().getFirst().quantity()).isEqualTo(2);
        assertThat(waiting.items().getFirst().shipmentStatus()).isEqualTo("INSTRUCTED");
        assertThat(waiting.items().getFirst().locationName()).isEqualTo("창고");

        // 단계 6: 같은 주문을 다시 지시하면 거절
        BulkResult again = adminOrders.instruct(wh, List.of(no));
        assertThat(again.succeeded()).isEmpty();
        assertThat(again.failed().getFirst().message()).contains("이미 출고 지시된 주문");
        assertThat(shipments(no)).hasSize(1);
    }

    @Test
    void 시나리오2_배송_보류가_걸린_주문은_출고_지시할_수_없고_풀면_다시_된다() throws Exception {
        String no = order(1, true);

        // 단계 1: 사유 없이 보류 → 거절, 사유를 넣으면 보류 메모(처리 필요)
        assertThatThrownBy(() -> adminOrders.hold(cs, List.of(no), "  ")).isInstanceOf(BusinessRuleException.class).hasMessageContaining("사유");
        assertThat(adminOrders.hold(cs, List.of(no), "고객 요청: 주소 확인 중").failed()).isEmpty();
        assertThat(jdbc.queryForMap("""
                SELECT m.memo_seq, m.memo_type, m.status, m.memo_content, m.destroy_scheduled_at > NOW() + INTERVAL 1094 DAY AS three_years
                  FROM order_admin_memo m JOIN orders o USING (order_id) WHERE o.order_no = ?""", no))
                .containsEntry("memo_type", "MEMO_TYPE.SHIP_HOLD").containsEntry("status", "MEMO_STATUS.NEEDED")
                .containsEntry("memo_content", "고객 요청: 주소 확인 중").containsEntry("three_years", 1L);

        // 단계 2: 두 번 보류는 거절, 목록은 보류 탭으로 이동(사유가 보여요)
        assertThat(adminOrders.hold(cs, List.of(no), "또").failed().getFirst().message()).contains("이미 배송 보류");
        assertThat(adminOrders.prepareList(superA, "PREPARE", byNo(no)).total()).isZero();
        var held = adminOrders.prepareList(superA, "HOLD", byNo(no));
        assertThat(held.total()).isEqualTo(1);
        assertThat(held.items().getFirst().holdReason()).isEqualTo("고객 요청: 주소 확인 중");

        // 단계 3: 보류 중 출고 지시 → 거절, 출고·상태 변화 없음 (O-52, IV-72)
        BulkResult r = adminOrders.instruct(wh, List.of(no));
        assertThat(r.failed().getFirst().message()).contains("배송 보류 중");
        assertThat(shipments(no)).isEmpty();
        assertThat(itemStatuses(no)).containsOnly("ORDER_ITEM_STATUS.PAID");

        // 단계 4: 보류 해제 → 메모 처리 완료(처리자·일시), 내용은 그대로. 출고 대기로 돌아와서 지시 성공
        assertThat(adminOrders.release(cs, List.of(no)).failed()).isEmpty();
        assertThat(jdbc.queryForMap("""
                SELECT m.status, m.processed_by_admin_id, m.processed_at IS NOT NULL AS done, m.memo_content
                  FROM order_admin_memo m JOIN orders o USING (order_id) WHERE o.order_no = ?""", no))
                .containsEntry("status", "MEMO_STATUS.DONE").containsEntry("done", 1L).containsEntry("memo_content", "고객 요청: 주소 확인 중");
        assertThat(adminOrders.release(cs, List.of(no)).failed().getFirst().message()).contains("보류 중인 주문이 아니에요");
        assertThat(adminOrders.prepareList(superA, "PREPARE", byNo(no)).total()).isEqualTo(1);
        assertThat(adminOrders.instruct(wh, List.of(no)).failed()).isEmpty();

        // 단계 5: 지시된 주문은 보류할 수 없어요 (출고 취소가 먼저)
        assertThat(adminOrders.hold(cs, List.of(no), "늦은 요청").failed().getFirst().message()).contains("출고를 취소한 뒤");
    }

    @Test
    void 시나리오3_출고를_취소하면_결제_완료로_돌아가고_예약은_유지되며_다시_지시할_수_있다() throws Exception {
        String no = order(2, true);
        adminOrders.instruct(wh, List.of(no));
        String shipmentNo = (String) shipments(no).getFirst().get("shipment_no");
        long[] before = balance();

        // 단계 1: 사유 없으면 거절, 고객센터 역할은 취소 불가
        assertThatThrownBy(() -> adminOrders.cancelShipments(wh, List.of(shipmentNo), "")).hasMessageContaining("출고 취소 사유");
        assertThatThrownBy(() -> adminOrders.cancelShipments(cs, List.of(shipmentNo), "재고 위치 오류")).hasMessageContaining("물류센터");

        // 단계 2: 취소 → 출고·출고 상품 "출고 취소", 주문 상품 결제 완료(사유: 출고 취소), 예약·잔고 그대로
        assertThat(adminOrders.cancelShipments(wh, List.of(shipmentNo), "재고 위치 오류").failed()).isEmpty();
        assertThat(shipments(no).getFirst()).containsEntry("status", "SHIPMENT_STATUS.CANCELED").containsEntry("cancel_reason", "재고 위치 오류");
        assertThat(jdbc.queryForList("""
                SELECT DISTINCT si.status FROM shipment_item si JOIN shipment s USING (shipment_id) WHERE s.shipment_no = ?""", String.class, shipmentNo))
                .containsExactly("SHIPMENT_ITEM_STATUS.CANCELED");
        assertThat(itemStatuses(no)).containsOnly("ORDER_ITEM_STATUS.PAID");
        assertThat(itemReasons(no)).endsWith("ORDER_ITEM_STATUS_REASON_TYPE.PREPARE", "ORDER_ITEM_STATUS_REASON_TYPE.SHIPMENT_CANCEL");
        assertThat(jdbc.queryForObject("""
                SELECT h.change_reason FROM order_item_status_history h JOIN orders o USING (order_id)
                 WHERE o.order_no = ? AND h.order_item_seq = 1 ORDER BY h.status_history_seq DESC LIMIT 1""", String.class, no))
                .isEqualTo("출고 취소 " + shipmentNo + ": 재고 위치 오류");
        assertThat(reservedCount(no)).isEqualTo(2);
        assertThat(balance()).containsExactly(before);

        // 단계 3: 같은 출고를 또 취소 → 거절
        assertThat(adminOrders.cancelShipments(wh, List.of(shipmentNo), "또").failed().getFirst().message()).contains("이미 취소된");

        // 단계 4: 다시 지시 → 새 출고(옛 출고는 취소로 남음). 같은 물건이 살아 있는 출고 2개에 들어가지 않아요(IV-83)
        assertThat(adminOrders.instruct(wh, List.of(no)).failed()).isEmpty();
        var s = shipments(no);
        assertThat(s).extracting(x -> x.get("status")).containsExactly("SHIPMENT_STATUS.CANCELED", "SHIPMENT_STATUS.INSTRUCTED");
        assertThat(s.get(1).get("shipment_no")).isNotEqualTo(shipmentNo);
        assertThat(itemStatuses(no)).containsOnly("ORDER_ITEM_STATUS.PREPARING");
    }

    @Test
    void 시나리오4_여러_건을_한_번에_지시하면_주문마다_따로_처리된다() throws Exception {
        String paid1 = order(1, true);
        String paid2 = order(1, true);
        String pending = order(1, false);   // 결제 전

        BulkResult r = adminOrders.instruct(wh, List.of(paid1, pending, "20990101-00000000", paid2, paid1));
        // 중복(paid1 두 번)은 한 번만, 실패한 주문이 있어도 나머지는 성공
        assertThat(r.succeeded()).hasSize(2);
        assertThat(r.failed()).extracting(AdminOrderService.Failure::key).containsExactly(pending, "20990101-00000000");
        assertThat(r.failed()).extracting(AdminOrderService.Failure::message).containsExactly("결제 완료된 주문이 아니에요", "주문을 찾을 수 없어요");
        assertThat(itemStatuses(paid1)).containsOnly("ORDER_ITEM_STATUS.PREPARING");
        assertThat(itemStatuses(paid2)).containsOnly("ORDER_ITEM_STATUS.PREPARING");
        assertThat(itemStatuses(pending)).containsOnly("ORDER_ITEM_STATUS.AWAITING_PAYMENT");
        assertThat(shipments(pending)).isEmpty();

        // 고객센터 역할은 지시할 수 없어요 (보기는 돼요)
        assertThatThrownBy(() -> adminOrders.instruct(cs, List.of(paid1))).hasMessageContaining("물류센터");
        assertThat(adminOrders.waitingList(cs, byNo(paid1)).total()).isEqualTo(1);
        assertThatThrownBy(() -> adminOrders.dashboard(new ActiveAdmin(writer, 0, "MARKETING", false, false, true, true)))
                .isInstanceOf(BusinessRuleException.class);
    }

    @Test
    void 시나리오5_두_관리자가_같은_주문을_동시에_지시해도_출고는_하나만_생긴다() throws Exception {
        String no = order(2, true);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<BulkResult> job = () -> adminOrders.instruct(wh, List.of(no));
            List<Future<BulkResult>> fs = new ArrayList<>();
            for (int i = 0; i < 2; i++) fs.add(pool.submit(job));
            int ok = 0;
            int fail = 0;
            for (var f : fs) {
                BulkResult r = f.get();
                ok += r.succeeded().size();
                fail += r.failed().size();
                r.failed().forEach(x -> assertThat(x.message()).contains("이미 출고 지시된 주문"));
            }
            assertThat(ok).isEqualTo(1);
            assertThat(fail).isEqualTo(1);
        } finally {
            pool.shutdown();
        }
        assertThat(shipments(no)).hasSize(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM shipment_item si JOIN orders o USING (order_id) WHERE o.order_no = ?""", Long.class, no)).isEqualTo(2);
    }

    @Test
    void 시나리오6_포장_완료까지는_취소되고_출고_완료되면_취소할_수_없다() throws Exception {
        String packedNo = order(1, true);
        String shippedNo = order(1, true);
        adminOrders.instruct(wh, List.of(packedNo, shippedNo));
        String packed = (String) shipments(packedNo).getFirst().get("shipment_no");
        String shipped = (String) shipments(shippedNo).getFirst().get("shipment_no");
        long[] before = balance();

        // 피킹 → 포장(사진) 은 다음 단계 기능이라 여기서는 DB로 직접 진행
        for (String s : List.of(packed, shipped)) {
            jdbc.update("UPDATE shipment SET status = 'SHIPMENT_STATUS.PICKING', updated_by = 'TEST' WHERE shipment_no = ?", s);
            jdbc.update("""
                    UPDATE shipment SET status = 'SHIPMENT_STATUS.PACKED', packed_at = NOW(3), packing_photo_url = 'https://photos.example.com/p.jpg',
                           updated_by = 'TEST' WHERE shipment_no = ?""", s);
        }
        jdbc.update("UPDATE shipment SET status = 'SHIPMENT_STATUS.SHIPPED', updated_by = 'TEST' WHERE shipment_no = ?", shipped);

        // 출고 완료(집하): T17이 예약 확정 + 원장 출고 → 실재고 −1, 예약 −1, 주문 상품 출고 완료
        assertThat(itemStatuses(shippedNo)).containsOnly("ORDER_ITEM_STATUS.SHIPPED");
        long[] after = balance();
        assertThat(after[0]).isEqualTo(before[0] - 1);
        assertThat(after[1]).isEqualTo(before[1] - 1);

        // 배송 대기 목록: 포장 완료는 남고, 출고 완료는 빠져요
        assertThat(adminOrders.waitingList(wh, byNo(packedNo)).items().getFirst().shipmentStatus()).isEqualTo("PACKED");
        assertThat(adminOrders.waitingList(wh, byNo(shippedNo)).total()).isZero();

        BulkResult r = adminOrders.cancelShipments(wh, List.of(packed, shipped), "고객 요청");
        assertThat(r.succeeded()).containsExactly(packed);
        assertThat(r.failed().getFirst().message()).contains("이미 출고 완료");
        assertThat(itemStatuses(packedNo)).containsOnly("ORDER_ITEM_STATUS.PAID");
        assertThat(itemStatuses(shippedNo)).containsOnly("ORDER_ITEM_STATUS.SHIPPED");
        // 포장 완료 출고를 취소해도 재고는 그대로 (차감은 집하 때만)
        assertThat(balance()).containsExactly(after);
    }

    @Test
    void 대시보드는_단계별_건수를_보여_준다() throws Exception {
        var d0 = adminOrders.dashboard(superA);
        String a = order(1, true);
        String b = order(1, true);
        String c = order(1, true);
        adminOrders.hold(superA, List.of(b), "부정 주문 의심");
        adminOrders.instruct(wh, List.of(c));
        var d1 = adminOrders.dashboard(superA);
        assertThat(d1.toPrepare() - d0.toPrepare()).isEqualTo(1);   // a
        assertThat(d1.onHold() - d0.onHold()).isEqualTo(1);         // b
        assertThat(d1.waiting() - d0.waiting()).isEqualTo(1);       // c
        assertThat(a).isNotBlank();
    }

    // ------------------------------------------------------------------ HTTP (화면이 쓰는 API)

    private TestBrowser loggedInAdmin(String role) throws Exception {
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

    @Test
    void 화면_API로_목록을_보고_출고_지시한다() throws Exception {
        assertThat(new TestBrowser(port).get("/api/admin/orders/dashboard").statusCode()).isEqualTo(401);
        String no = order(1, true);
        TestBrowser b = loggedInAdmin("WAREHOUSE");

        String dash = b.get("/api/admin/orders/dashboard").body();
        assertThat(dash).contains("\"toPrepare\":").contains("\"paymentUnknown\":");

        var list = b.get("/api/admin/orders/prepare?tab=PREPARE&keywordType=ORDER_NO&keyword=" + no);
        assertThat(list.statusCode()).as(list.body()).isEqualTo(200);
        assertThat(list.body()).contains("\"orderNo\":\"" + no + "\"").contains("\"ordererName\":\"홍*동\"").contains("\"total\":1")
                .doesNotContain("홍길동").doesNotContain("010-1234-5678");

        // 휴대폰 번호 일부로는 못 찾아요 → 400 + 안내
        var partial = b.get("/api/admin/orders/prepare?keywordType=ORDERER_PHONE&keyword=5678");
        assertThat(partial.statusCode()).isEqualTo(400);
        assertThat(partial.body()).contains("전체를 넣어");
        // 전체 번호로는 찾아요
        assertThat(b.get("/api/admin/orders/prepare?keywordType=RECIPIENT_PHONE&keyword=010-2222-3333").body()).contains(no);

        var r = b.post("/api/admin/orders/instruct", "{\"orderNos\":[\"" + no + "\"]}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        assertThat(r.body()).contains("\"failed\":[]");
        assertThat(b.get("/api/admin/orders/waiting?keywordType=ORDER_NO&keyword=" + no).body()).contains("\"shipmentStatus\":\"INSTRUCTED\"");

        // 고객센터 역할: 보기는 되고 지시는 400
        TestBrowser c = loggedInAdmin("CS");
        assertThat(c.get("/api/admin/orders/waiting").statusCode()).isEqualTo(200);
        assertThat(c.post("/api/admin/orders/instruct", "{\"orderNos\":[\"" + no + "\"]}").statusCode()).isEqualTo(400);
    }

    @Test
    void 기간_검색은_결제일_기준이다() throws Exception {
        String no = order(1, true);
        LocalDate today = LocalDate.now();
        assertThat(adminOrders.prepareList(superA, "PREPARE", new Search(today, today, "ORDER_NO", no, "SHIP_DUE", 1, 20)).total()).isEqualTo(1);
        assertThat(adminOrders.prepareList(superA, "PREPARE", new Search(today.minusDays(7), today.minusDays(1), "ORDER_NO", no, "SHIP_DUE", 1, 20)).total()).isZero();
        assertThat(adminOrders.prepareList(superA, "PREPARE", all()).total()).isPositive();
    }
}
