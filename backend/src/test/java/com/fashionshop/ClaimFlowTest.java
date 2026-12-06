package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.order.AdminReturnService;
import com.fashionshop.order.ClaimService;
import com.fashionshop.order.OrderService;

/**
 * 반품·교환·고객 취소 시나리오 (축소 설계 07-claim, 08-refund). 단계마다 DB 값으로 대조해요.
 * 상품 29,000원, 배송비 3,000원(5만원 미만), 반품 편도 3,000원.
 */
class ClaimFlowTest extends AdminOrderTestBase {

    @Autowired AdminReturnService returns;
    @Autowired ClaimService claims;
    @Autowired OrderService orderService;

    /** 배송 완료까지 */
    String delivered(int qty) throws Exception {
        String no = pickedUp(qty);
        assertThat(shipping.deliver(wh, List.of(deliveryNo(no)), "DOOR", "택배사 완료 확인").failed()).isEmpty();
        return no;
    }

    String claimNoOf(String orderNo) {
        return jdbc.queryForObject("SELECT c.claim_no FROM claim c JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY c.claim_id DESC LIMIT 1",
                String.class, orderNo);
    }

    Map<String, Object> claimItem(String claimNo) {
        return jdbc.queryForMap("SELECT ci.* FROM claim_item ci JOIN claim c USING (claim_id) WHERE c.claim_no = ? ORDER BY ci.claim_item_seq LIMIT 1", claimNo);
    }

    String claimStatus(String claimNo) {
        return jdbc.queryForObject("SELECT status FROM claim WHERE claim_no = ?", String.class, claimNo);
    }

    Map<String, Object> payment(String orderNo) {
        return jdbc.queryForMap("SELECT p.* FROM payment p JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY p.payment_id DESC LIMIT 1", orderNo);
    }

    long balanceOf(String skuCode, String grade) {
        return jdbc.queryForObject("""
                SELECT IFNULL(SUM(b.on_hand_quantity), 0) FROM stock_balance b JOIN sku k ON k.sku_id = b.sku_id WHERE k.sku_code = ? AND b.grade_type = ?""",
                Long.class, skuCode, grade);
    }

    /** 고객이 마이페이지에서 신청 (사진 1장 선택) */
    String request(Member m, String orderNo, String type, String reason, Long exchangeSku, boolean photo) throws Exception {
        String form = "{\"type\":\"" + type + "\",\"items\":[{\"seq\":1" + (exchangeSku == null ? "" : ",\"exchangeSkuId\":" + exchangeSku)
                + "}],\"reasonCode\":\"" + reason + "\",\"detail\":\"" + (photo ? "실밥이 풀려 있어요" : "") + "\",\"pickupPlace\":\"DOOR\"}";
        var r = photo ? m.b().postFile("/api/orders/" + orderNo + "/claims", "form", form, "photos", "evidence.jpg", JPEG)
                : m.b().postFile("/api/orders/" + orderNo + "/claims", "form", form, "photos", "", new byte[0]);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return field(r.body(), "claimNo");
    }

    /** 회수 접수 → 수거 → 도착 */
    void collect(String claimNo) {
        returns.registerPickup(cs, claimNo, trackingNo());
        returns.pickedUp(wh, claimNo);
        returns.arrive(wh, claimNo);
    }

    @Test
    void 시나리오1_고객_사유_반품은_반품_배송비를_빼고_부분_취소하고_재고가_정상으로_돌아온다() throws Exception {
        String no = delivered(1);
        Member m = lastMember;
        long onHand = balanceOf(sku, "STOCK_GRADE.NORMAL");

        // 단계 1: 신청 화면 — 반품 가능, 사유 7개 중 고객 선택 6개
        String form = m.b().get("/api/orders/" + no + "/claim-form").body();
        assertThat(form).contains("\"returnable\":true").contains("SIZE_MISFIT").doesNotContain("CUSTOMER_DAMAGE");
        // 예상 환불: 29,000 − 반품 배송비 3,000 = 26,000
        var q = m.b().post("/api/orders/" + no + "/claims/quote", "{\"type\":\"RETURN\",\"items\":[{\"seq\":1}],\"reasonCode\":\"CHANGE_MIND\"}");
        assertThat(q.statusCode()).as(q.body()).isEqualTo(200);
        assertThat(field(q.body(), "total")).isEqualTo("26000");

        // 단계 2: 신청 → 클레임 접수 + 회수 대기, 접수 알림
        String claimNo = request(m, no, "RETURN", "CHANGE_MIND", null, false);
        assertThat(claimItem(claimNo)).containsEntry("status", "CLAIM_ITEM_STATUS.PICKUP_WAIT");
        assertThat(((Number) claimItem(claimNo).get("quoted_item_refund_amount")).longValue()).isEqualTo(26000);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM member_notification n JOIN claim c USING (claim_id) WHERE c.claim_no = ? AND n.notification_type = 'NOTIFICATION_TYPE.CLAIM_RECEIVED'",
                Long.class, claimNo)).isEqualTo(1);
        // 같은 상품 다시 신청은 막혀요
        var again = m.b().post("/api/orders/" + no + "/claims/quote", "{\"type\":\"RETURN\",\"items\":[{\"seq\":1}],\"reasonCode\":\"CHANGE_MIND\"}");
        assertThat(again.statusCode()).isEqualTo(400);

        // 단계 3: 관리자 목록 — 회수 대기 탭
        assertThat(returns.list(cs, "RETURN", "PICKUP", byNo(claimNo)).items()).extracting(AdminReturnService.ReturnRow::claimNo).containsExactly(claimNo);
        // 송장 전에는 수거 완료 불가
        assertThatThrownBy(() -> returns.pickedUp(wh, claimNo)).hasMessageContaining("송장");
        returns.registerPickup(cs, claimNo, trackingNo());
        assertThat(claimStatus(claimNo)).isEqualTo("CLAIM_STATUS.COLLECTING");
        returns.pickedUp(wh, claimNo);
        // 수거 뒤에는 고객 철회 불가 (T21)
        assertThat(m.b().post("/api/claims/" + claimNo + "/withdraw", "{}").statusCode()).isEqualTo(400);

        // 단계 4: 도착 → 반품 입고 + 원장 "반품 입고" 검수 대기 +1
        returns.arrive(wh, claimNo);
        assertThat(claimItem(claimNo)).containsEntry("status", "CLAIM_ITEM_STATUS.ARRIVED");
        assertThat(claimItem(claimNo).get("refund_due_date")).isNotNull();
        assertThat(balanceOf(sku, "STOCK_GRADE.INSPECTION")).isEqualTo(1);

        // 단계 5: 검수 재판매 가능 → 검수 대기 −1, 정상 +1
        returns.inspect(wh, claimNo, 1, "RESELLABLE", null, null, null);
        assertThat(balanceOf(sku, "STOCK_GRADE.INSPECTION")).isZero();
        assertThat(balanceOf(sku, "STOCK_GRADE.NORMAL")).isEqualTo(onHand + 1);
        // 판정은 물류센터 불가
        assertThatThrownBy(() -> returns.judge(wh, claimNo, 1, "APPROVE", null, null)).hasMessageContaining("고객센터");

        // 단계 6: 승인 → 처리 = 26,000원 부분 취소
        returns.judge(cs, claimNo, 1, "APPROVE", null, null);
        var detail = returns.detail(cs, claimNo);
        assertThat(detail.preview().total()).isEqualTo(26000);
        var result = returns.process(cs, claimNo);
        assertThat(result.refundResult()).as(result.message()).isEqualTo("DONE");
        assertThat(result.refundAmount()).isEqualTo(26000);
        assertThat(payment(no)).containsEntry("status", "PAYMENT_STATUS.PARTIAL_CANCELED");
        assertThat(itemStatuses(no)).containsExactly("ORDER_ITEM_STATUS.RETURNED");
        assertThat(claimItem(claimNo)).containsEntry("status", "CLAIM_ITEM_STATUS.REFUNDED");
        assertThat(((Number) claimItem(claimNo).get("refunded_amount")).longValue()).isEqualTo(29000);
        assertThat(claimStatus(claimNo)).isEqualTo("CLAIM_STATUS.COMPLETED");
        assertThat(jdbc.queryForList("""
                SELECT ri.refund_item_type FROM refund_item ri JOIN refund r USING (refund_id) JOIN orders o ON o.order_id = r.order_id
                 WHERE o.order_no = ? ORDER BY ri.refund_item_seq""", String.class, no))
                .containsExactly("REFUND_ITEM_TYPE.PRODUCT", "REFUND_ITEM_TYPE.RETURN_FEE_DEDUCT");
        // 고객 화면에도 보여요
        assertThat(m.b().get("/api/orders/" + no + "/claims").body()).contains(claimNo).contains("COMPLETED");
    }

    @Test
    void 시나리오2_판매자_사유는_사진이_필수이고_배송비까지_전액_돌려준다_불량은_불량_재고로() throws Exception {
        String no = delivered(1);
        Member m = lastMember;
        // 사진 없으면 거절
        String bad = "{\"type\":\"RETURN\",\"items\":[{\"seq\":1}],\"reasonCode\":\"DEFECT\",\"detail\":\"불량\",\"pickupPlace\":\"DOOR\"}";
        var r = m.b().postFile("/api/orders/" + no + "/claims", "form", bad, "photos", "", new byte[0]);
        assertThat(r.statusCode()).isEqualTo(400);
        assertThat(r.body()).contains("사진");

        String claimNo = request(m, no, "RETURN", "DEFECT", null, true);
        assertThat(returns.detail(cs, claimNo).attachments()).hasSize(1);
        assertThat(returns.attachment(cs, claimNo, 1)).isEqualTo(JPEG);
        collect(claimNo);
        // 판매자 하자는 메모 필수
        assertThatThrownBy(() -> returns.inspect(wh, claimNo, 1, "SELLER_DEFECT", " ", null, null)).hasMessageContaining("메모");
        returns.inspect(wh, claimNo, 1, "SELLER_DEFECT", "앞면 실밥 풀림", JPEG, "inspect.jpg");
        assertThat(balanceOf(sku, "STOCK_GRADE.DEFECT")).isGreaterThanOrEqualTo(1);
        returns.judge(cs, claimNo, 1, "APPROVE", null, null);
        var result = returns.process(cs, claimNo);
        // 29,000 + 배송비 3,000 = 32,000 = 결제 전액
        assertThat(result.refundAmount()).as(result.message()).isEqualTo(32000);
        assertThat(payment(no)).containsEntry("status", "PAYMENT_STATUS.CANCELED");
        assertThat(itemStatuses(no)).containsExactly("ORDER_ITEM_STATUS.RETURNED");
    }

    @Test
    void 시나리오3_거절하면_7일_이의_기간_뒤_반송하고_받으면_반송_완료() throws Exception {
        String no = delivered(1);
        Member m = lastMember;
        String claimNo = request(m, no, "RETURN", "CHANGE_MIND", null, false);
        collect(claimNo);
        returns.inspect(wh, claimNo, 1, "CUSTOMER_DAMAGE", "착용 흔적, 택 제거", null, null);
        assertThat(balanceOf(sku, "STOCK_GRADE.HOLD")).isGreaterThanOrEqualTo(1);
        // 고객 훼손으로 확정하면서 거절 → 사유 필수
        assertThatThrownBy(() -> returns.judge(cs, claimNo, 1, "REJECT", "CUSTOMER_DAMAGE", "")).hasMessageContaining("이유");
        returns.judge(cs, claimNo, 1, "REJECT", "CUSTOMER_DAMAGE", "검수 결과 착용 흔적");
        assertThat(claimItem(claimNo)).containsEntry("status", "CLAIM_ITEM_STATUS.REJECTED");
        assertThat(returns.list(cs, "RETURN", "REJECTED", byNo(claimNo)).items()).hasSize(1);

        // 이의 기간 안에는 반송 불가
        assertThatThrownBy(() -> returns.sendBack(cs, claimNo)).hasMessageContaining("이의 기한");
        jdbc.update("""
                UPDATE member_notification n JOIN claim c USING (claim_id) SET n.created_at = n.created_at - INTERVAL 8 DAY WHERE c.claim_no = ?""", claimNo);
        String bounce = returns.sendBack(cs, claimNo);
        assertThat(shipmentStatus(bounce)).isEqualTo("SHIPMENT_STATUS.INSTRUCTED");
        long hold = balanceOf(sku, "STOCK_GRADE.HOLD");

        // 배송 화면에서 그대로: 피킹(반품 받은 SKU) → 포장 → 송장 → 집하(T17 원장 "반송" −1 보류) → 배송 완료
        pickAndPack(bounce, 1);
        shipping.registerTracking(wh, bounce, trackingNo());
        assertThat(shipping.pickUp(wh, List.of(bounce)).failed()).isEmpty();
        assertThat(balanceOf(sku, "STOCK_GRADE.HOLD")).isEqualTo(hold - 1);
        assertThat(shipping.deliver(wh, List.of(deliveryNo(no)), "DOOR", "반송 수령 확인").failed()).isEmpty();
        assertThat(claimItem(claimNo)).containsEntry("status", "CLAIM_ITEM_STATUS.SENT_BACK");
        assertThat(claimStatus(claimNo)).isEqualTo("CLAIM_STATUS.COMPLETED");
        assertThat(itemStatuses(no)).containsExactly("ORDER_ITEM_STATUS.DELIVERED");
    }

    @Test
    void 시나리오4_사이즈_교환은_무료로_한_번_교환품을_보내고_받으면_교환_완료() throws Exception {
        // L 사이즈 추가 (재고 5)
        Map<String, Object> k = jdbc.queryForMap("SELECT product_id, product_color_id, size_group_id FROM sku WHERE sku_code = ?", sku);
        jdbc.update("INSERT INTO size (size_group_id, size_code, size_name, display_order, created_by, updated_by) VALUES (?, 'L', 'L', 2, 'TEST', 'TEST')",
                k.get("size_group_id"));
        long sizeL = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        long skuL = products.addSku(writer, ((Number) k.get("product_id")).longValue(), ((Number) k.get("product_color_id")).longValue(), sizeL);
        jdbc.update("UPDATE sku SET status = (SELECT status FROM (SELECT status FROM sku WHERE sku_code = ?) t), updated_by = 'TEST' WHERE sku_id = ?", sku, skuL);
        long warehouse = jdbc.queryForObject("""
                SELECT b.stock_location_id FROM stock_balance b JOIN sku s ON s.sku_id = b.sku_id WHERE s.sku_code = ? LIMIT 1""", Long.class, sku);
        inventory.receiveOpeningStock(writer, warehouse, Map.of(skuL, 5));
        String skuCodeL = jdbc.queryForObject("SELECT sku_code FROM sku WHERE sku_id = ?", String.class, skuL);

        String no = delivered(1);
        Member m = lastMember;
        // 교환 신청 → L 예약
        String claimNo = request(m, no, "EXCHANGE", "SIZE_MISFIT", skuL, false);
        assertThat(claimItem(claimNo)).containsEntry("is_free_exchange", true);
        assertThat(jdbc.queryForObject("SELECT reserved_quantity FROM stock_balance WHERE sku_id = ? AND grade_type = 'STOCK_GRADE.NORMAL'", Long.class, skuL))
                .isEqualTo(1);
        // 수거 전에는 교환품을 못 보내요 (승인도 도착 뒤)
        returns.registerPickup(cs, claimNo, trackingNo());
        returns.pickedUp(wh, claimNo);
        returns.arrive(wh, claimNo);
        returns.inspect(wh, claimNo, 1, "RESELLABLE", null, null, null);
        returns.judge(cs, claimNo, 1, "APPROVE", null, null);
        var result = returns.process(cs, claimNo);
        assertThat(result.exchangeShipmentNo()).as(result.message()).isNotNull();
        assertThat(result.refundNo()).isNull();
        String ex = result.exchangeShipmentNo();
        assertThat(adminOrders.waitingList(wh, all()).items()).anyMatch(w -> w.shipmentNo().equals(ex) && "EXCHANGE".equals(w.shipmentType()));

        // 배송 화면: L 바코드로 피킹 (M을 찍으면 다른 상품)
        assertThatThrownBy(() -> shipping.scan(wh, ex, sku)).isInstanceOf(RuntimeException.class);
        shipping.scan(wh, ex, skuCodeL);
        shipping.pack(wh, ex, "S", JPEG);
        shipping.registerTracking(wh, ex, trackingNo());
        assertThat(shipping.pickUp(wh, List.of(ex)).failed()).isEmpty();
        assertThat(claimItem(claimNo)).containsEntry("status", "CLAIM_ITEM_STATUS.EXCHANGE_SHIPPED");
        assertThat(shipping.deliver(wh, List.of(deliveryNo(no)), "DOOR", "교환품 수령 확인").failed()).isEmpty();
        assertThat(claimItem(claimNo)).containsEntry("status", "CLAIM_ITEM_STATUS.EXCHANGED");
        assertThat(claimStatus(claimNo)).isEqualTo("CLAIM_STATUS.COMPLETED");
        assertThat(itemStatuses(no)).containsExactly("ORDER_ITEM_STATUS.EXCHANGED");
        // 교환 완료 상품도 구매 확정할 수 있어요
        assertThat(m.b().post("/api/orders/" + no + "/confirm", "{\"seqs\":[1]}").statusCode()).isEqualTo(200);
        assertThat(itemStatuses(no)).containsExactly("ORDER_ITEM_STATUS.CONFIRMED");
        // 구매 확정 → 구매 적립 확정 (29,000 × 1% = 290P, T3 → 원장 → 잔고)
        assertThat(jdbc.queryForMap("SELECT balance_point, pending_point FROM member_point_balance WHERE member_id = ?", m.id()))
                .containsEntry("balance_point", 290L).containsEntry("pending_point", 0L);
        // 두 번째 무료 교환은 없어요 (이미 확정이라 신청 자체가 막혀요)
    }

    @Test
    void 시나리오5_수거_전_철회와_출고_전_일부_취소() throws Exception {
        // 철회: 수거 전이면 고객이 직접
        String no = delivered(1);
        Member m = lastMember;
        String claimNo = request(m, no, "RETURN", "SIZE_MISFIT", null, false);
        var w = m.b().post("/api/claims/" + claimNo + "/withdraw", "{}");
        assertThat(w.statusCode()).as(w.body()).isEqualTo(200);
        assertThat(claimStatus(claimNo)).isEqualTo("CLAIM_STATUS.WITHDRAWN");
        assertThat(jdbc.queryForObject("""
                SELECT rs.status FROM return_shipment rs JOIN claim_item ci USING (return_shipment_id) JOIN claim c USING (claim_id) WHERE c.claim_no = ?""",
                String.class, claimNo)).isEqualTo("RETURN_SHIPMENT_STATUS.CANCELED");

        // 일부 취소: 2개 주문(58,000 무료배송) 중 1개 → 29,000원 부분 취소
        String two = order(2, true);
        Member m2 = lastMember;
        var c = m2.b().post("/api/orders/" + two + "/cancel", "{\"seqs\":[1],\"reason\":\"하나만 살게요\"}");
        assertThat(c.statusCode()).as(c.body()).isEqualTo(200);
        assertThat(itemStatuses(two)).containsExactly("ORDER_ITEM_STATUS.CANCELED", "ORDER_ITEM_STATUS.PAID");
        assertThat(payment(two)).containsEntry("status", "PAYMENT_STATUS.PARTIAL_CANCELED");
        assertThat(((Number) payment(two).get("cancelable_amount")).longValue()).isEqualTo(29000);
    }
}
