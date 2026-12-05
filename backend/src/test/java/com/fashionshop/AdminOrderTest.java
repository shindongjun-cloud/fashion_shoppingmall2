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
class AdminOrderTest extends AdminOrderTestBase {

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
        // 배송도 "배송 취소"(IV-168). 이력: 배송 대기 → 배송 취소, 관리자 입력 + 사유
        assertThat(jdbc.queryForMap("""
                SELECT d.status, d.cancel_reason, h.before_status, h.after_status, h.changed_by_type, h.change_source_type, h.change_reason
                  FROM delivery d JOIN shipment s USING (shipment_id) JOIN delivery_status_history h ON h.delivery_id = d.delivery_id
                 WHERE s.shipment_no = ? ORDER BY h.status_history_seq DESC LIMIT 1""", shipmentNo))
                .containsEntry("status", "DELIVERY_STATUS.CANCELED").containsEntry("cancel_reason", "재고 위치 오류")
                .containsEntry("before_status", "DELIVERY_STATUS.WAITING").containsEntry("after_status", "DELIVERY_STATUS.CANCELED")
                .containsEntry("changed_by_type", "ACTOR_TYPE.ADMIN").containsEntry("change_source_type", "DELIVERY_SOURCE_TYPE.ADMIN_INPUT")
                .containsEntry("change_reason", "출고 취소: 재고 위치 오류");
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

        // 피킹(바코드) → 포장(사진) → 송장 → 배송중 처리(집하)
        pickAndPack(packed, 1);
        pickAndPack(shipped, 1);
        shipping.registerTracking(wh, shipped, trackingNo());
        assertThat(shipping.pickUp(wh, List.of(shipped)).failed()).isEmpty();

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
