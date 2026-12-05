package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;

import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.order.AdminOrderService.BulkResult;
import com.fashionshop.order.AdminOrderService.Failure;
import com.fashionshop.order.AdminOrderService.Search;
import com.fashionshop.order.AdminShippingService;
import com.fashionshop.order.OrderService;

/**
 * 관리자 주문 관리 2단계 시나리오: 피킹(바코드) → 포장(상자·사진) → 송장 → 배송중 처리(집하, 재고 차감) → 배송완료 처리.
 * 잘못 스캔·수동 입력·재포장·송장 재입력·배송지 변경·일괄 일부 실패·트리거(IV-86)·HTTP를 단계마다 실제 값으로 대조해요.
 */
class AdminShippingTest extends AdminOrderTestBase {

    static final Path PHOTOS = Path.of("build/test-packing-photos").toAbsolutePath();

    @Autowired OrderService orderService;

    private String instructOne(String orderNo) {
        assertThat(adminOrders.instruct(wh, List.of(orderNo)).failed()).isEmpty();
        return (String) shipments(orderNo).getFirst().get("shipment_no");
    }

    private Map<String, Object> delivery(String shipmentNo) {
        return jdbc.queryForMap("""
                SELECT d.* FROM delivery d JOIN shipment s USING (shipment_id) WHERE s.shipment_no = ?""", shipmentNo);
    }

    private Map<String, Object> lastDeliveryHistory(String shipmentNo) {
        return jdbc.queryForMap("""
                SELECT h.* FROM delivery_status_history h JOIN delivery d USING (delivery_id) JOIN shipment s ON s.shipment_id = d.shipment_id
                 WHERE s.shipment_no = ? ORDER BY h.status_history_seq DESC LIMIT 1""", shipmentNo);
    }

    private List<Map<String, Object>> items(String shipmentNo) {
        return jdbc.queryForList("""
                SELECT si.* FROM shipment_item si JOIN shipment s USING (shipment_id) WHERE s.shipment_no = ? ORDER BY si.shipment_item_seq""", shipmentNo);
    }

    private String photoKey(String shipmentNo) {
        return jdbc.queryForObject("SELECT packing_photo_url FROM shipment WHERE shipment_no = ?", String.class, shipmentNo);
    }

    private static Search byNo(String orderNo, String type) {
        return new Search(null, null, type, orderNo, "", 1, 20);
    }

    // ------------------------------------------------------------------ 시나리오

    @Test
    void 시나리오1_피킹_포장_송장_집하_배송완료까지_끝까지_진행한다() throws Exception {
        String no = order(2, true);
        long[] before = balance();
        var d0 = adminOrders.dashboard(superA);

        // 단계 1: 출고 지시 → 배송도 "배송 대기"로 함께 (배송지 버전 1, 송장 없음)
        String s = instructOne(no);
        assertThat(delivery(s)).containsEntry("status", "DELIVERY_STATUS.WAITING").containsEntry("delivery_type", "DELIVERY_TYPE.NORMAL")
                .containsEntry("address_version", 1L).containsEntry("tracking_no", null).containsEntry("carrier_code", null);
        assertThat((String) delivery(s).get("delivery_no")).startsWith("D");

        // 단계 2: 바코드 1개 → 출고 "피킹 중", 1번 물건 피킹(바코드·작업자·시각)
        var p1 = shipping.scan(wh, s, sku);
        assertThat(p1.picked()).isEqualTo(1);
        assertThat(p1.total()).isEqualTo(2);
        assertThat(shipmentStatus(s)).isEqualTo("SHIPMENT_STATUS.PICKING");
        assertThat(items(s).getFirst()).containsEntry("pick_confirm_type", "PICK_CONFIRM_TYPE.BARCODE");
        assertThat(((Number) items(s).getFirst().get("picked_by_id")).longValue()).isEqualTo(wh.adminId());
        assertThat(items(s).get(1)).containsEntry("picked_at", null);

        // 단계 3: 하나 남았는데 포장 → 거절 (IV-86)
        assertThatThrownBy(() -> shipping.pack(wh, s, "S", JPEG)).hasMessageContaining("피킹하지 않은 상품이 1개");
        assertThat(shipmentStatus(s)).isEqualTo("SHIPMENT_STATUS.PICKING");

        // 단계 4: 2번째 스캔 → 2/2, 3번째 스캔은 "이미 다 찍었어요"
        assertThat(shipping.scan(wh, s, sku).picked()).isEqualTo(2);
        assertThatThrownBy(() -> shipping.scan(wh, s, sku)).hasMessageContaining("이미 필요한 수량");

        // 단계 5: 상자 크기 없음·사진 아님 → 거절, 올바르면 포장 완료(상자 S, 사진 파일 저장)
        assertThatThrownBy(() -> shipping.pack(wh, s, "XL", JPEG)).hasMessageContaining("상자 크기");
        assertThatThrownBy(() -> shipping.pack(wh, s, "S", "not image".getBytes())).hasMessageContaining("JPG·PNG·WEBP");
        shipping.pack(wh, s, "S", JPEG);
        assertThat(shipmentStatus(s)).isEqualTo("SHIPMENT_STATUS.PACKED");
        assertThat(jdbc.queryForObject("SELECT box_size_type FROM shipment WHERE shipment_no = ?", String.class, s)).isEqualTo("BOX_SIZE_TYPE.S");
        assertThat(photoKey(s)).startsWith("packing-photos/" + s + "-").endsWith(".jpg");
        assertThat(Files.readAllBytes(PHOTOS.resolve(photoKey(s).substring("packing-photos/".length())))).isEqualTo(JPEG);
        assertThat(shipping.photo(cs, s)).isEqualTo(JPEG);   // 고객센터도 볼 수 있어요(분쟁 확인)

        // 단계 6: 송장 없이 배송중 처리 → 거절(DL-43). 재고 그대로
        assertThat(shipping.pickUp(wh, List.of(s)).failed().getFirst().message()).contains("송장번호를 먼저");
        assertThat(balance()).containsExactly(before);

        // 단계 7: 송장 형식 오류 → 거절, 올바르면 택배사(CJ)와 함께 저장
        assertThatThrownBy(() -> shipping.registerTracking(wh, s, "abc-123")).hasMessageContaining("숫자와 -");
        String tn = trackingNo();
        shipping.registerTracking(wh, s, tn);
        assertThat(delivery(s)).containsEntry("tracking_no", tn).containsEntry("carrier_code", "CARRIER.CJ");

        // 단계 8: 배송중 처리(집하) → 배송 집하 완료 → 출고 완료(출고 일시 = 집하 일시) → 재고 −2, 예약 −2
        BulkResult r = shipping.pickUp(wh, List.of(s));
        assertThat(r.failed()).isEmpty();
        var d = delivery(s);
        assertThat(d).containsEntry("status", "DELIVERY_STATUS.PICKED_UP");
        Map<String, Object> sh = jdbc.queryForMap("SELECT * FROM shipment WHERE shipment_no = ?", s);
        assertThat(sh).containsEntry("status", "SHIPMENT_STATUS.SHIPPED");
        assertThat(sh.get("shipped_at")).isEqualTo(d.get("picked_up_at"));
        // 포장 사진 파기 예정 = 출고일 + 4개월 (IV-80)
        LocalDate shippedDay = ((LocalDateTime) sh.get("shipped_at")).toLocalDate();
        assertThat(String.valueOf(sh.get("packing_photo_delete_due_date"))).isEqualTo(shippedDay.plusMonths(4).toString());
        long[] after = balance();
        assertThat(after[0]).isEqualTo(before[0] - 2);
        assertThat(after[1]).isEqualTo(before[1] - 2);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM stock_reservation r JOIN orders o USING (order_id)
                 WHERE o.order_no = ? AND r.status = 'RESERVATION_STATUS.CONFIRMED'""", Long.class, no)).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT SUM(l.change_quantity) FROM stock_ledger l JOIN shipment s USING (shipment_id)
                 WHERE s.shipment_no = ? AND l.movement_type = 'STOCK_MOVEMENT_TYPE.SHIPMENT'""", Long.class, s)).isEqualTo(-2);
        assertThat(items(s)).extracting(x -> x.get("status")).containsOnly("SHIPMENT_ITEM_STATUS.SHIPPED");
        assertThat(itemStatuses(no)).containsOnly("ORDER_ITEM_STATUS.SHIPPED");
        assertThat(itemReasons(no)).endsWith("ORDER_ITEM_STATUS_REASON_TYPE.PREPARE", "ORDER_ITEM_STATUS_REASON_TYPE.SHIPPED");
        // 배송 이력: 대기 → 집하 완료, 관리자 입력 + 사유
        assertThat(lastDeliveryHistory(s)).containsEntry("before_status", "DELIVERY_STATUS.WAITING")
                .containsEntry("after_status", "DELIVERY_STATUS.PICKED_UP").containsEntry("changed_by_type", "ACTOR_TYPE.ADMIN")
                .containsEntry("change_source_type", "DELIVERY_SOURCE_TYPE.ADMIN_INPUT").containsEntry("change_reason", "택배 집하 확인(관리자 입력)");

        // 단계 9: 목록 이동 — 배송 대기에서 빠지고 배송 중에 1건, 대시보드 "배송 중" +1. 두 번 집하는 거절
        assertThat(adminOrders.waitingList(wh, byNo(no, "ORDER_NO")).total()).isZero();
        var list = shipping.shippingList(cs, "SHIPPING", byNo(tn, "TRACKING_NO"));
        assertThat(list.total()).isEqualTo(1);
        assertThat(list.items().getFirst()).extracting("orderNo", "trackingNo", "carrierName", "quantity", "deliveryStatus")
                .containsExactly(no, tn, "CJ대한통운", 2, "PICKED_UP");
        assertThat(adminOrders.dashboard(superA).shipping() - d0.shipping()).isEqualTo(1);
        assertThat(shipping.pickUp(wh, List.of(s)).failed().getFirst().message()).contains("이미 배송중 처리");

        // 단계 10: 고객 주문 상세에 송장과 조회 링크
        long memberId = jdbc.queryForObject("SELECT customer_id FROM orders WHERE order_no = ?", Long.class, no);
        var t = orderService.detail(memberId, no).trackings();
        assertThat(t).hasSize(1);
        assertThat(t.getFirst().trackingNo()).isEqualTo(tn);
        assertThat(t.getFirst().url()).endsWith("wblNo=" + tn);
        assertThat(t.getFirst().status()).isEqualTo("PICKED_UP");

        // 단계 11: 배송완료 처리 — 사유 필수, 수령 장소 확인. 주문 상품 배송 완료, 자동 확정 = 완료 + 7일
        String dno = (String) d.get("delivery_no");
        assertThatThrownBy(() -> shipping.deliver(wh, List.of(dno), "DOOR", " ")).hasMessageContaining("사유");
        assertThatThrownBy(() -> shipping.deliver(wh, List.of(dno), "ROOF", "확인")).hasMessageContaining("수령 장소");
        assertThatThrownBy(() -> shipping.deliver(cs, List.of(dno), "DOOR", "확인")).hasMessageContaining("물류센터");
        assertThat(shipping.deliver(wh, List.of(dno), "DOOR", "고객 수령 확인 전화").failed()).isEmpty();
        var dd = delivery(s);
        assertThat(dd).containsEntry("status", "DELIVERY_STATUS.DELIVERED").containsEntry("delivered_place_type", "DELIVERED_PLACE_TYPE.DOOR")
                .containsEntry("delivered_evidence_type", "DELIVERY_SOURCE_TYPE.ADMIN_INPUT");
        assertThat(itemStatuses(no)).containsOnly("ORDER_ITEM_STATUS.DELIVERED");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM order_item oi JOIN orders o USING (order_id)
                 WHERE o.order_no = ? AND oi.delivered_at = ? AND oi.auto_confirm_at = oi.delivered_at + INTERVAL 7 DAY""",
                Long.class, no, dd.get("delivered_at"))).isEqualTo(2);
        assertThat(lastDeliveryHistory(s)).containsEntry("after_status", "DELIVERY_STATUS.DELIVERED")
                .containsEntry("change_reason", "배송완료 처리: 고객 수령 확인 전화");
        assertThat(shipping.shippingList(wh, "SHIPPING", byNo(tn, "TRACKING_NO")).total()).isZero();
        assertThat(shipping.shippingList(wh, "DELIVERED", byNo(tn, "TRACKING_NO")).items().getFirst().deliveredPlace()).isEqualTo("DOOR");
        assertThat(shipping.deliver(wh, List.of(dno), null, "또").failed().getFirst().message()).contains("이미 배송 완료");
        // 재고는 배송 완료 때 다시 움직이지 않아요
        assertThat(balance()).containsExactly(after);
    }

    @Test
    void 시나리오2_다른_상품_바코드는_거절하고_수동_입력은_사유가_필요하다() throws Exception {
        String no = order(2, true);
        String s = instructOne(no);

        // 단계 1: 이 상자에 없는 SKU 코드 → 거절, 아무것도 바뀌지 않음(출고 지시 그대로)
        assertThatThrownBy(() -> shipping.scan(wh, s, "WRONG-SKU-M")).hasMessageContaining("이 상자의 상품이 아니에요");
        assertThat(shipmentStatus(s)).isEqualTo("SHIPMENT_STATUS.INSTRUCTED");
        assertThat(items(s)).extracting(x -> x.get("picked_at")).containsOnlyNulls();

        // 단계 2: 고객센터는 피킹 불가, 빈 바코드 거절
        assertThatThrownBy(() -> shipping.scan(cs, s, sku)).hasMessageContaining("물류센터");
        assertThatThrownBy(() -> shipping.scan(wh, s, " ")).hasMessageContaining("바코드를 찍어");

        // 단계 3: 바코드는 대소문자 무시
        assertThat(shipping.scan(wh, s, sku.toLowerCase()).seq()).isEqualTo(1);

        // 단계 4: 수동 입력 — 사유 없으면 거절, 있으면 MANUAL + 사유 (IV-85). 같은 물건 또 수동 → 거절
        assertThatThrownBy(() -> shipping.manualPick(wh, s, 2, "")).hasMessageContaining("수동 입력 사유");
        shipping.manualPick(wh, s, 2, "바코드 라벨 훼손");
        assertThat(items(s).get(1)).containsEntry("pick_confirm_type", "PICK_CONFIRM_TYPE.MANUAL").containsEntry("manual_pick_reason", "바코드 라벨 훼손");
        assertThatThrownBy(() -> shipping.manualPick(wh, s, 2, "또")).hasMessageContaining("이미 피킹");
        assertThatThrownBy(() -> shipping.manualPick(wh, s, 9, "없는 순번")).hasMessageContaining("없는 상품 순번");

        // 단계 5: 화면용 작업 정보: 2/2 피킹, 배송 대기, 송장 없음
        var w = shipping.work(cs, s);
        assertThat(w.status()).isEqualTo("PICKING");
        assertThat(w.items()).extracting(AdminShippingService.PickItem::pickType).containsExactly("BARCODE", "MANUAL");
        assertThat(w.deliveryStatus()).isEqualTo("WAITING");
        assertThat(w.trackingNo()).isNull();
    }

    @Test
    void 시나리오3_피킹하지_않고_포장_완료로_바꾸면_트리거가_막는다() throws Exception {
        String s = instructOne(order(1, true));
        jdbc.update("UPDATE shipment SET status = 'SHIPMENT_STATUS.PICKING', updated_by = 'TEST' WHERE shipment_no = ?", s);
        // 앱을 거치지 않고 DB로 바로 포장 완료 → V21의 T17이 거절 (IV-86)
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE shipment SET status = 'SHIPMENT_STATUS.PACKED', packed_at = NOW(3), packing_photo_url = 'packing-photos/x.jpg',
                       updated_by = 'TEST' WHERE shipment_no = ?""", s))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("IV-86");
        assertThat(shipmentStatus(s)).isEqualTo("SHIPMENT_STATUS.PICKING");
    }

    @Test
    void 시나리오4_재포장하면_사진을_지우고_다시_포장한다() throws Exception {
        String no = order(1, true);
        String s = instructOne(no);
        pickAndPack(s, 1);
        Path oldPhoto = PHOTOS.resolve(photoKey(s).substring("packing-photos/".length()));
        assertThat(oldPhoto).exists();

        // 단계 1: 포장 완료 상태에서 스캔 → [재포장] 안내
        assertThatThrownBy(() -> shipping.scan(wh, s, sku)).hasMessageContaining("재포장");
        // 단계 2: 사유 없으면 거절. 재포장 → 피킹 중, 포장 일시·사진·상자 비움, 피킹 기록은 유지, 메모(기타) 남김, 옛 사진 파일 삭제
        assertThatThrownBy(() -> shipping.repack(wh, s, "")).hasMessageContaining("재포장 사유");
        shipping.repack(wh, s, "상자 파손으로 다시 포장");
        Map<String, Object> sh = jdbc.queryForMap("SELECT * FROM shipment WHERE shipment_no = ?", s);
        assertThat(sh).containsEntry("status", "SHIPMENT_STATUS.PICKING").containsEntry("packed_at", null)
                .containsEntry("packing_photo_url", null).containsEntry("box_size_type", null);
        assertThat(items(s).getFirst().get("picked_at")).isNotNull();
        assertThat(jdbc.queryForMap("""
                SELECT m.memo_type, m.status, m.memo_content FROM order_admin_memo m JOIN orders o USING (order_id)
                 WHERE o.order_no = ? ORDER BY m.memo_seq DESC LIMIT 1""", no))
                .containsEntry("memo_type", "MEMO_TYPE.ETC").containsEntry("status", "MEMO_STATUS.NA")
                .containsEntry("memo_content", "재포장 " + s + ": 상자 파손으로 다시 포장");
        assertThat(oldPhoto).doesNotExist();
        assertThatThrownBy(() -> shipping.photo(wh, s)).hasMessageContaining("포장 사진이 없어요");

        // 단계 3: 다시 찍지 않고 바로 포장(피킹은 남아 있음) → 포장 완료, 새 사진
        shipping.pack(wh, s, "M", JPEG);
        assertThat(shipmentStatus(s)).isEqualTo("SHIPMENT_STATUS.PACKED");
        assertThat(photoKey(s)).isNotNull();
        assertThatThrownBy(() -> shipping.repack(wh, instructOne(order(1, true)), "포장 전")).hasMessageContaining("포장 완료된 출고만");
    }

    @Test
    void 시나리오5_송장을_다시_입력하면_이전_번호를_남기고_배송지가_바뀌면_집하를_막는다() throws Exception {
        String no = order(1, true);
        String s = instructOne(no);
        pickAndPack(s, 1);
        String first = trackingNo();
        String second = trackingNo();

        // 단계 1: 송장 A → B로 다시 입력: 덮어쓰고, 메모에 "이전 A → B" (DL-155). 같은 번호 다시 입력은 그대로
        shipping.registerTracking(wh, s, first);
        shipping.registerTracking(wh, s, second);
        shipping.registerTracking(wh, s, second);
        assertThat(delivery(s)).containsEntry("tracking_no", second);
        List<String> memos = jdbc.queryForList("""
                SELECT m.memo_content FROM order_admin_memo m JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY m.memo_seq""", String.class, no);
        assertThat(memos).hasSize(1);
        assertThat(memos.getFirst()).contains("이전 " + first + " → " + second);

        // 단계 2: 다른 배송이 같은 송장번호 → 거절 (택배사, 송장번호) UK
        String other = instructOne(order(1, true));
        assertThatThrownBy(() -> shipping.registerTracking(wh, other, second)).hasMessageContaining("이미 다른 배송에 등록된");

        // 단계 3: 송장 입력 뒤 배송지가 바뀜(버전 2) → 집하 거절, 목록에 "배송지 변경" 표시
        long orderId = jdbc.queryForObject("SELECT order_id FROM orders WHERE order_no = ?", Long.class, no);
        jdbc.update("UPDATE order_shipping_address SET is_current = 0, updated_by = 'TEST' WHERE order_id = ?", orderId);
        jdbc.update("""
                INSERT INTO order_shipping_address (order_id, address_version, is_current, recipient_name_encrypted, recipient_name_masked,
                       recipient_phone_encrypted, recipient_phone_hash, recipient_phone_masked, zip_code, road_address, detail_address_encrypted,
                       delivery_request_encrypted, surcharge_zone_type, change_request_type, change_reason, changed_by_type, changed_by_id,
                       created_by, updated_by)
                SELECT order_id, 2, 1, recipient_name_encrypted, recipient_name_masked, recipient_phone_encrypted, recipient_phone_hash,
                       recipient_phone_masked, zip_code, '서울특별시 새주소로 2', detail_address_encrypted, delivery_request_encrypted,
                       surcharge_zone_type, 'ADDRESS_CHANGE_REQUEST_TYPE.CS_REQUEST', '고객 요청 주소 변경', 'ACTOR_TYPE.ADMIN', ?, 'TEST', 'TEST'
                  FROM order_shipping_address WHERE order_id = ? AND address_version = 1""", writer, orderId);
        assertThat(adminOrders.waitingList(wh, byNo(no, "ORDER_NO")).items().getFirst().addressChanged()).isTrue();
        assertThat(shipping.pickUp(wh, List.of(s)).failed().getFirst().message()).contains("배송지가 바뀌었어요");
        assertThat(shipmentStatus(s)).isEqualTo("SHIPMENT_STATUS.PACKED");

        // 단계 4: 새 주소로 송장을 다시 출력해 입력 → 배송지 버전 2로 맞춰지고 집하 성공
        String third = trackingNo();
        shipping.registerTracking(wh, s, third);
        assertThat(delivery(s)).containsEntry("address_version", 2L);
        assertThat(shipping.pickUp(wh, List.of(s)).failed()).isEmpty();
        // 배송 중 목록의 받는 사람 주소는 배송의 버전(2)을 따라가요
        assertThat(shipping.shippingList(wh, "SHIPPING", byNo(third, "TRACKING_NO")).total()).isEqualTo(1);

        // 단계 5: 집하 뒤에는 송장을 바꿀 수 없어요
        assertThatThrownBy(() -> shipping.registerTracking(wh, s, trackingNo())).hasMessageContaining("집하 전 출고만");
    }

    @Test
    void 시나리오6_여러_건을_배송중_처리하면_출고마다_따로_처리된다() throws Exception {
        String ok = instructOne(order(1, true));
        pickAndPack(ok, 1);
        shipping.registerTracking(wh, ok, trackingNo());
        String noTracking = instructOne(order(1, true));
        pickAndPack(noTracking, 1);
        String notPacked = instructOne(order(1, true));
        shipping.scan(wh, notPacked, sku);

        BulkResult r = shipping.pickUp(wh, List.of(ok, noTracking, notPacked, "S20990101-00000000", ok));
        assertThat(r.succeeded()).containsExactly(ok);
        assertThat(r.failed()).extracting(Failure::key).containsExactly(noTracking, notPacked, "S20990101-00000000");
        assertThat(r.failed()).extracting(Failure::message).containsExactly("송장번호를 먼저 입력해 주세요 (DL-43)",
                "포장 완료 전이에요. 피킹·포장을 먼저 해 주세요", "출고를 찾을 수 없어요");
        assertThat(shipmentStatus(ok)).isEqualTo("SHIPMENT_STATUS.SHIPPED");
        assertThat(shipmentStatus(noTracking)).isEqualTo("SHIPMENT_STATUS.PACKED");
        assertThat(shipmentStatus(notPacked)).isEqualTo("SHIPMENT_STATUS.PICKING");

        // 집하 뒤에는 출고 취소 불가 → 배송도 그대로
        assertThat(adminOrders.cancelShipments(wh, List.of(ok), "고객 요청").failed().getFirst().message()).contains("이미 출고 완료");
        assertThat(delivery(ok)).containsEntry("status", "DELIVERY_STATUS.PICKED_UP");
        assertThatThrownBy(() -> shipping.pickUp(cs, List.of(ok))).isInstanceOf(BusinessRuleException.class);
    }

    @Test
    void 화면_API로_피킹_포장_송장_집하를_한다() throws Exception {
        String no = order(1, true);
        String s = instructOne(no);
        TestBrowser b = loggedInAdmin("WAREHOUSE");

        var work = b.get("/api/admin/shipments/" + s);
        assertThat(work.statusCode()).as(work.body()).isEqualTo(200);
        assertThat(work.body()).contains("\"status\":\"INSTRUCTED\"").contains("\"skuCode\":\"" + sku + "\"");

        var wrong = b.post("/api/admin/shipments/" + s + "/scan", "{\"barcode\":\"NOPE\"}");
        assertThat(wrong.statusCode()).isEqualTo(400);
        assertThat(wrong.body()).contains("이 상자의 상품이 아니에요");
        assertThat(b.post("/api/admin/shipments/" + s + "/scan", "{\"barcode\":\"" + sku + "\"}").body()).contains("\"picked\":1");

        var pack = b.postFile("/api/admin/shipments/" + s + "/pack", "boxSize", "S", "photo", "box.jpg", JPEG);
        assertThat(pack.statusCode()).as(pack.body()).isEqualTo(200);
        var photo = b.getBytes("/api/admin/shipments/" + s + "/photo");
        assertThat(photo.statusCode()).isEqualTo(200);
        assertThat(photo.headers().firstValue("Content-Type")).hasValue("image/jpeg");
        assertThat(photo.body()).isEqualTo(JPEG);

        String tn = trackingNo();
        assertThat(b.post("/api/admin/shipments/" + s + "/tracking", "{\"trackingNo\":\"" + tn + "\"}").statusCode()).isEqualTo(200);
        assertThat(b.get("/api/admin/orders/waiting?keywordType=TRACKING_NO&keyword=" + tn).body())
                .contains("\"trackingNo\":\"" + tn + "\"").contains("\"pickedCount\":1").contains("\"boxSize\":\"S\"");
        var up = b.post("/api/admin/shipments/pick-up", "{\"shipmentNos\":[\"" + s + "\"]}");
        assertThat(up.body()).contains("\"failed\":[]");
        var list = b.get("/api/admin/orders/shipping?tab=SHIPPING&keywordType=ORDER_NO&keyword=" + no);
        assertThat(list.body()).contains("\"trackingNo\":\"" + tn + "\"").contains("\"total\":1").doesNotContain("홍길동");
        String dno = field(list.body(), "deliveryNo");
        var done = b.post("/api/admin/deliveries/deliver", "{\"deliveryNos\":[\"" + dno + "\"],\"place\":\"SECURITY\",\"reason\":\"경비실 수령 확인\"}");
        assertThat(done.body()).contains("\"failed\":[]");
        assertThat(itemStatuses(no)).containsOnly("ORDER_ITEM_STATUS.DELIVERED");

        // 로그인 안 하면 401, 고객센터는 보기만
        assertThat(new TestBrowser(port).get("/api/admin/shipments/" + s + "/photo").statusCode()).isEqualTo(401);
        TestBrowser c = loggedInAdmin("CS");
        assertThat(c.getBytes("/api/admin/shipments/" + s + "/photo").statusCode()).isEqualTo(200);
        assertThat(c.post("/api/admin/shipments/pick-up", "{\"shipmentNos\":[\"" + s + "\"]}").statusCode()).isEqualTo(400);
    }
}
