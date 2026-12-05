package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.order.AdminOrderService.Search;
import com.fashionshop.order.OrderJobs;
import com.fashionshop.order.OrderService;

/**
 * 배송 뒤 따라오는 일: 포장 사진 파기(IV-80), 고객 "못 받았어요"(DL-52, O-140), 점검 필요 배송(DL-93 집하 지연, DL-157 정체).
 * 단계마다 실제 값으로 대조해요.
 */
class DeliveryFollowupTest extends AdminOrderTestBase {

    static final Path PHOTOS = Path.of("build/test-packing-photos").toAbsolutePath();

    @Autowired OrderJobs jobs;
    @Autowired OrderService orderService;

    private Map<String, Object> shipmentOf(String orderNo) {
        return jdbc.queryForMap("SELECT s.* FROM shipment s JOIN orders o USING (order_id) WHERE o.order_no = ?", orderNo);
    }

    private Map<String, Object> deliveryOf(String orderNo) {
        return jdbc.queryForMap("SELECT d.* FROM delivery d JOIN orders o USING (order_id) WHERE o.order_no = ?", orderNo);
    }

    private List<Map<String, Object>> memos(String orderNo) {
        return jdbc.queryForList("SELECT m.* FROM order_admin_memo m JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY m.memo_seq", orderNo);
    }

    private static Search noSort(String no) {
        return new Search(null, null, "ORDER_NO", no, "", 1, 20);
    }

    @Test
    void 시나리오1_파기_예정일이_지난_포장_사진을_지우고_분쟁_중이면_미룬다() throws Exception {
        String a = pickedUp(1);
        String b = pickedUp(1);
        String keyA = (String) shipmentOf(a).get("packing_photo_url");
        String keyB = (String) shipmentOf(b).get("packing_photo_url");
        Path fileA = PHOTOS.resolve(keyA.substring("packing-photos/".length()));
        Path fileB = PHOTOS.resolve(keyB.substring("packing-photos/".length()));
        assertThat(fileA).exists();
        // 단계 1: 파기 예정 = 집하일 + 4개월
        assertThat(String.valueOf(shipmentOf(a).get("packing_photo_delete_due_date")))
                .isEqualTo(jdbc.queryForObject("SELECT DATE(shipped_at) + INTERVAL 4 MONTH FROM shipment WHERE packing_photo_url = ?", String.class, keyA));

        // 단계 2: 둘 다 예정일이 지났는데 b는 처리 필요 "불만·분쟁" 메모가 있음
        jdbc.update("UPDATE shipment SET packing_photo_delete_due_date = CURDATE() - INTERVAL 1 DAY, updated_by = 'TEST' WHERE packing_photo_url IN (?, ?)", keyA, keyB);
        jdbc.update("""
                INSERT INTO order_admin_memo (order_id, memo_seq, memo_type, memo_content, written_by_admin_id, status, destroy_scheduled_at, created_by, updated_by)
                VALUES (?, 1, 'MEMO_TYPE.COMPLAINT', '고객: 상품 상태 이의', ?, 'MEMO_STATUS.NEEDED', NOW(3) + INTERVAL 3 YEAR, 'TEST', 'TEST')""",
                orderIdOf(b), writer);
        int purged = shipping.purgePhotos("SYSTEM:JOB");
        assertThat(purged).isGreaterThanOrEqualTo(1);
        assertThat(fileA).doesNotExist();
        assertThat(shipmentOf(a)).containsEntry("packing_photo_url", null);
        assertThat(shipmentOf(a).get("packing_photo_destroyed_at")).isNotNull();
        assertThat(shipmentOf(a)).containsEntry("status", "SHIPMENT_STATUS.SHIPPED");
        assertThat(fileB).exists();
        assertThat(shipmentOf(b).get("packing_photo_url")).isEqualTo(keyB);

        // A4: 배송 중 목록에서 사진 상태가 보여요 (a = 파기됨, b = 있음)
        var rowA = shipping.shippingList(cs, "SHIPPING", noSort(a)).items().getFirst();
        assertThat(rowA.hasPhoto()).isFalse();
        assertThat(rowA.photoDestroyedAt()).isNotNull();
        var rowB = shipping.shippingList(cs, "SHIPPING", noSort(b)).items().getFirst();
        assertThat(rowB.hasPhoto()).isTrue();
        assertThat(rowB.photoDeleteDueDate()).isNotNull();

        // 단계 3: 파기된 사진을 열면 안내
        String shipmentA = (String) shipmentOf(a).get("shipment_no");
        assertThatThrownBy(() -> shipping.photo(wh, shipmentA)).hasMessageContaining("파기된 사진");

        // 단계 4: 분쟁 메모 처리 완료 → 정기 작업에서 지워요
        jdbc.update("UPDATE order_admin_memo SET status = 'MEMO_STATUS.DONE', processed_by_admin_id = ?, processed_at = NOW(3), updated_by = 'TEST' WHERE order_id = ?",
                writer, orderIdOf(b));
        jobs.runOnce();
        assertThat(fileB).doesNotExist();
        assertThat(shipmentOf(b).get("packing_photo_destroyed_at")).isNotNull();
    }

    @Test
    void 시나리오2_고객이_못_받았어요를_누르면_확정을_멈추고_관리자가_처리하면_풀린다() throws Exception {
        // 단계 0: 집하 전에는 신고할 수 없어요
        String early = order(1, true);
        Member earlyOwner = lastMember;
        var r0 = earlyOwner.b().post("/api/orders/" + early + "/not-received", "{\"detail\":\"\"}");
        assertThat(r0.statusCode()).isEqualTo(400);
        assertThat(r0.body()).contains("택배사가 가져간 뒤부터");

        String no = pickedUp(1);
        Member owner = lastMember;
        // 남의 주문은 404
        assertThat(earlyOwner.b().post("/api/orders/" + no + "/not-received", "{}").statusCode()).isEqualTo(404);
        // 단계 1: 집하 뒤 신고 가능 (주문 상세에 버튼)
        assertThat(orderService.detail(owner.id(), no).trackings().getFirst().canReportNotReceived()).isTrue();
        var r1 = owner.b().post("/api/orders/" + no + "/not-received", "{\"detail\":\"3일째 배송 조회가 멈춰 있어요\"}");
        assertThat(r1.statusCode()).as(r1.body()).isEqualTo(200);
        assertThat(deliveryOf(no).get("not_received_reported_at")).isNotNull();
        var memo = memos(no).getLast();
        long systemAdmin = jdbc.queryForObject("SELECT admin_id FROM admin WHERE system_job_code = 'SYSTEM'", Long.class);
        assertThat(memo).containsEntry("memo_type", "MEMO_TYPE.DELIVERY_ISSUE").containsEntry("status", "MEMO_STATUS.NEEDED");
        assertThat(((Number) memo.get("written_by_admin_id")).longValue()).isEqualTo(systemAdmin);
        assertThat(((Number) memo.get("target_delivery_id")).longValue()).isEqualTo(((Number) deliveryOf(no).get("delivery_id")).longValue());
        assertThat((String) memo.get("memo_content")).contains("고객 미수령 신고").contains("3일째 배송 조회가 멈춰 있어요");
        // 다시 누르면 "이미 신고", 상세의 버튼은 꺼져요
        assertThat(owner.b().post("/api/orders/" + no + "/not-received", "{}").body()).contains("이미 신고했어요");
        assertThat(orderService.detail(owner.id(), no).trackings().getFirst().canReportNotReceived()).isFalse();

        // 단계 2: 관리자 "점검 필요" 탭에 미수령 신고로, 대시보드에도 집계
        var row = shipping.shippingList(cs, "ISSUE", noSort(no)).items();
        assertThat(row).hasSize(1);
        assertThat(row.getFirst().issue()).isEqualTo("NOT_RECEIVED");
        assertThat(row.getFirst().issueMemo()).contains("3일째");
        assertThat(adminOrders.dashboard(cs).deliveryIssue()).isGreaterThanOrEqualTo(1);

        // 단계 3: 배송 완료가 되고 예정일이 지나도 확정하지 않아요
        shipping.deliver(wh, List.of(deliveryNo(no)), "DOOR", "택배사 완료 확인");
        jdbc.update("UPDATE order_item SET auto_confirm_at = NOW(3) - INTERVAL 1 MINUTE, updated_by = 'TEST' WHERE order_id = ?", orderIdOf(no));
        jobs.confirmOnce();
        assertThat(itemStatuses(no)).containsOnly("ORDER_ITEM_STATUS.DELIVERED");
        assertThat(orderService.detail(owner.id(), no).canConfirm()).isFalse();

        // 단계 4: 관리자 처리(사유 필수) → 신고 비움, 자동 메모 처리 완료, 처리 내용 메모(배송 상태 포함), 확정은 처리 + 7일로 다시
        assertThatThrownBy(() -> shipping.resolveNotReceived(cs, deliveryNo(no), " ")).hasMessageContaining("처리 내용");
        shipping.resolveNotReceived(cs, deliveryNo(no), "고객 통화: 경비실에서 찾음");
        assertThat(deliveryOf(no).get("not_received_reported_at")).isNull();
        var after = memos(no);
        assertThat(after.get(after.size() - 2)).containsEntry("status", "MEMO_STATUS.DONE");
        assertThat(after.getLast()).containsEntry("status", "MEMO_STATUS.NA").containsEntry("memo_type", "MEMO_TYPE.DELIVERY_ISSUE");
        assertThat((String) after.getLast().get("memo_content")).contains("경비실에서 찾음").contains("확인 결과").contains("배송 완료");
        assertThat(shipping.shippingList(cs, "ISSUE", noSort(no)).items()).isEmpty();
        assertThatThrownBy(() -> shipping.resolveNotReceived(cs, deliveryNo(no), "다시")).hasMessageContaining("미수령 신고가 없는");
        // A5: 예정일이 지났어도 바로 확정하지 않고 처리 시점 + 7일
        jobs.confirmOnce();
        assertThat(itemStatuses(no)).containsOnly("ORDER_ITEM_STATUS.DELIVERED");
        assertThat(jdbc.queryForObject("SELECT MIN(auto_confirm_at) > NOW(3) + INTERVAL 6 DAY FROM order_item WHERE order_id = ?", Boolean.class, orderIdOf(no))).isTrue();
        // A1: 같은 배송은 다시 신고할 수 없어요(고객센터로). 화면에는 "처리됨" 표시
        var t = orderService.detail(owner.id(), no).trackings().getFirst();
        assertThat(t.canReportNotReceived()).isFalse();
        assertThat(t.notReceivedResolved()).isTrue();
        var again = owner.b().post("/api/orders/" + no + "/not-received", "{}");
        assertThat(again.statusCode()).isEqualTo(400);
        assertThat(again.body()).contains("이미 신고하신 배송");
        // 7일이 지나면 확정
        jdbc.update("UPDATE order_item SET auto_confirm_at = NOW(3) - INTERVAL 1 MINUTE, updated_by = 'TEST' WHERE order_id = ?", orderIdOf(no));
        jobs.confirmOnce();
        assertThat(itemStatuses(no)).containsOnly("ORDER_ITEM_STATUS.CONFIRMED");
    }

    @Test
    void 시나리오3_송장_뒤_집하가_늦거나_배송이_멈추면_점검_필요에_보인다() throws Exception {
        // 집하 지연: 송장을 넣고 포장 완료인 채로 2영업일이 지남
        String late = order(1, true);
        assertThat(adminOrders.instruct(wh, List.of(late)).failed()).isEmpty();
        String s = (String) shipments(late).getFirst().get("shipment_no");
        pickAndPack(s, 1);
        shipping.registerTracking(wh, s, trackingNo());
        assertThat(deliveryOf(late).get("tracking_registered_at")).isNotNull();
        assertThat(shipping.shippingList(cs, "ISSUE", noSort(late)).items()).isEmpty();   // 방금 넣었으면 정상
        jdbc.update("UPDATE delivery SET tracking_registered_at = NOW(3) - INTERVAL 7 DAY, updated_by = 'TEST' WHERE order_id = ?", orderIdOf(late));
        var r1 = shipping.shippingList(cs, "ISSUE", noSort(late)).items();
        assertThat(r1).hasSize(1);
        assertThat(r1.getFirst().issue()).isEqualTo("PICKUP_OVERDUE");
        assertThat(r1.getFirst().trackingRegisteredAt()).isNotNull();   // 행에 송장 입력 시각
        assertThat(r1.getFirst().deliveryStatus()).isEqualTo("WAITING");

        // 배송 정체: 집하 뒤 4일(설정값)이 지나도 배송 완료가 아님
        String stuck = pickedUp(1);
        assertThat(shipping.shippingList(cs, "ISSUE", noSort(stuck)).items()).isEmpty();
        jdbc.update("UPDATE delivery SET picked_up_at = NOW(3) - INTERVAL 5 DAY, updated_by = 'TEST' WHERE order_id = ?", orderIdOf(stuck));
        var r2 = shipping.shippingList(cs, "ISSUE", noSort(stuck)).items();
        assertThat(r2).hasSize(1);
        assertThat(r2.getFirst().issue()).isEqualTo("STALLED");
        long issues = adminOrders.dashboard(cs).deliveryIssue();
        assertThat(issues).isGreaterThanOrEqualTo(2);
        // 배송 완료하면 빠져요
        shipping.deliver(wh, List.of(deliveryNo(stuck)), "DOOR", "택배사 완료 확인");
        assertThat(shipping.shippingList(cs, "ISSUE", noSort(stuck)).items()).isEmpty();
        assertThat(adminOrders.dashboard(cs).deliveryIssue()).isEqualTo(issues - 1);
    }

    @Test
    void HTTP_점검_필요_목록과_미수령_처리_주소() throws Exception {
        String no = pickedUp(1);
        lastMember.b().post("/api/orders/" + no + "/not-received", "{}");
        TestBrowser admin = loggedInAdmin("CS");
        var list = admin.get("/api/admin/orders/shipping?tab=ISSUE&keywordType=ORDER_NO&keyword=" + no);
        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(list.body()).contains("\"issue\":\"NOT_RECEIVED\"");
        var ok = admin.post("/api/admin/deliveries/" + deliveryNo(no) + "/not-received/resolve", "{\"reason\":\"재배송 없이 수령 확인\"}");
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(new TestBrowser(port).post("/api/admin/deliveries/" + deliveryNo(no) + "/not-received/resolve", "{}").statusCode()).isEqualTo(401);
        assertThat(new TestBrowser(port).post("/api/orders/" + no + "/not-received", "{}").statusCode()).isEqualTo(401);
    }
}
