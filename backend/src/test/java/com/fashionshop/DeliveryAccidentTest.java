package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.order.AdminReturnService;
import com.fashionshop.order.DeliveryAccidentService;

/**
 * 분실·재발송·반송 시나리오 (2026-12-06 사용자 결정). 단계마다 DB 값으로 대조해요.
 * 상품 29,000원, 배송비 3,000원(5만원 미만), 반품 편도 3,000원(고객 사유 반송비로 써요).
 */
class DeliveryAccidentTest extends AdminOrderTestBase {

    @Autowired DeliveryAccidentService accidents;
    @Autowired AdminReturnService returns;

    String deliveryStatus(String deliveryNo) {
        return jdbc.queryForObject("SELECT status FROM delivery WHERE delivery_no = ?", String.class, deliveryNo);
    }

    List<String> shipmentItemStatuses(String orderNo) {
        return jdbc.queryForList("""
                SELECT si.status FROM shipment_item si JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY si.shipment_id, si.shipment_item_seq""",
                String.class, orderNo);
    }

    Map<String, Object> payment(String orderNo) {
        return jdbc.queryForMap("SELECT p.* FROM payment p JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY p.payment_id DESC LIMIT 1", orderNo);
    }

    List<String> refundLines(String orderNo) {
        return jdbc.queryForList("""
                SELECT CONCAT(SUBSTRING_INDEX(ri.refund_item_type, '.', -1), ':', ri.item_amount) FROM refund_item ri JOIN refund r USING (refund_id)
                  JOIN orders o ON o.order_id = r.order_id WHERE o.order_no = ? ORDER BY ri.refund_item_seq""", String.class, orderNo);
    }

    String claim(String claimNo, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM claim WHERE claim_no = ?", String.class, claimNo);
    }

    String claimItemStatus(String claimNo) {
        return jdbc.queryForObject("SELECT ci.status FROM claim_item ci JOIN claim c USING (claim_id) WHERE c.claim_no = ? ORDER BY ci.claim_item_seq LIMIT 1",
                String.class, claimNo);
    }

    long balanceOf(String grade) {
        return jdbc.queryForObject("""
                SELECT IFNULL(SUM(b.on_hand_quantity), 0) FROM stock_balance b JOIN sku k ON k.sku_id = b.sku_id WHERE k.sku_code = ? AND b.grade_type = ?""",
                Long.class, sku, grade);
    }

    @Test
    void 분실_확정_뒤_재고가_있으면_재발송하고_받으면_배송_완료() throws Exception {
        String no = pickedUp(1);
        String dNo = deliveryNo(no);

        // 단계 1: 분실 확정 — 물류센터는 못 하고, 사유가 필요해요
        assertThatThrownBy(() -> accidents.markLost(wh, dNo, "분실")).hasMessageContaining("고객센터");
        assertThatThrownBy(() -> accidents.markLost(cs, dNo, " ")).hasMessageContaining("사유");
        accidents.markLost(cs, dNo, "택배사 분실 확인(사고 접수 2026-12-06)");
        assertThat(deliveryStatus(dNo)).isEqualTo("DELIVERY_STATUS.LOST");
        assertThat(shipmentItemStatuses(no)).containsExactly("SHIPMENT_ITEM_STATUS.LOST");
        assertThat(itemStatuses(no)).containsExactly("ORDER_ITEM_STATUS.SHIPPED");   // 재발송·환불을 정할 때까지 배송 중
        assertThat(jdbc.queryForObject("""
                SELECT change_reason FROM delivery_status_history h JOIN delivery d USING (delivery_id) WHERE d.delivery_no = ?
                 ORDER BY h.status_history_seq DESC LIMIT 1""", String.class, dNo)).contains("분실 확정");
        assertThatThrownBy(() -> accidents.markLost(cs, dNo, "다시")).hasMessageContaining("이미 분실");
        // 분실 배송은 사고 탭에 보여요
        assertThat(shipping.shippingList(cs, "ACCIDENT", byNo(no)).items()).extracting(r -> r.deliveryNo()).containsExactly(dNo);

        // 단계 2: 화면 정보 — 분실 상품 1개, 같은 옵션 재고 9개(10개 중 1개 출고)
        var info = accidents.accident(cs, dNo);
        assertThat(info.pendingLost()).hasSize(1);
        assertThat(info.pendingLost().getFirst().freeStock()).isEqualTo(9);
        assertThat(info.pendingLost().getFirst().paymentAmount()).isEqualTo(29000);

        // 단계 3: 재발송 → 재고 예약(목적 재발송) + 재발송 출고·배송(배송 대기)
        long[] before = balance();
        String resend = accidents.resend(cs, dNo, "같은 상품으로 다시 보내요");
        assertThat(balance()[1]).isEqualTo(before[1] + 1);
        assertThat(jdbc.queryForObject("""
                SELECT reservation_purpose_type FROM stock_reservation r JOIN orders o USING (order_id) WHERE o.order_no = ? AND r.status = 'RESERVATION_STATUS.RESERVED'""",
                String.class, no)).isEqualTo("RESERVATION_PURPOSE_TYPE.RESEND");
        assertThat(shipments(no)).extracting(s -> s.get("shipment_type")).containsExactly("DELIVERY_TYPE.NORMAL", "DELIVERY_TYPE.RESEND");
        assertThatThrownBy(() -> accidents.resend(cs, dNo, "또")).hasMessageContaining("재발송할 분실 상품이 없어요");
        assertThatThrownBy(() -> accidents.lostRefund(cs, dNo, "환불")).hasMessageContaining("환불할 분실 상품이 없어요");

        // 단계 4: 배송 화면 그대로 피킹·포장·송장·집하 → 재고 −1, 예약 확정
        pickAndPack(resend, 1);
        shipping.registerTracking(wh, resend, trackingNo());
        assertThat(shipping.pickUp(wh, List.of(resend)).failed()).isEmpty();
        assertThat(balance()).containsExactly(before[0] - 1, before[1]);
        String resendDelivery = deliveryNo(no);
        assertThat(resendDelivery).isNotEqualTo(dNo);

        // 단계 5: 배송 완료 → T10이 주문 상품 "배송 완료"(자동 확정 +7일)
        assertThat(shipping.deliver(wh, List.of(resendDelivery), "DOOR", "재발송 수령 확인").failed()).isEmpty();
        assertThat(itemStatuses(no)).containsExactly("ORDER_ITEM_STATUS.DELIVERED");
        assertThat(shipmentItemStatuses(no)).containsExactly("SHIPMENT_ITEM_STATUS.LOST", "SHIPMENT_ITEM_STATUS.SHIPPED");
        assertThat(accidents.accident(cs, dNo).resendShipmentNo()).isEqualTo(resend);
        // 결제는 그대로
        assertThat(payment(no)).containsEntry("status", "PAYMENT_STATUS.DONE");
    }

    @Test
    void 분실_환불은_상품과_배송비를_차감_없이_돌려주고_주문_상품은_반품_완료() throws Exception {
        String no = pickedUp(1);
        String dNo = deliveryNo(no);
        // 분실 확정 전에는 환불·재발송 불가
        assertThatThrownBy(() -> accidents.lostRefund(cs, dNo, "환불")).hasMessageContaining("분실 확정한 배송만");
        assertThatThrownBy(() -> accidents.resend(cs, dNo, "재발송")).hasMessageContaining("분실 확정한 배송만");
        accidents.markLost(cs, dNo, "택배사 분실 확인");

        var r = accidents.lostRefund(cs, dNo, "재고 없음, 고객이 환불 원함");
        assertThat(r.result()).as(r.message()).isEqualTo("DONE");
        // 29,000 + 배송비 3,000 (남는 물건 없음) = 32,000 = 결제 전액, 차감 없음
        assertThat(r.amount()).isEqualTo(32000);
        assertThat(refundLines(no)).containsExactly("PRODUCT:29000", "SHIPPING_FEE_REFUND:3000");
        assertThat(payment(no)).containsEntry("status", "PAYMENT_STATUS.CANCELED");
        assertThat(itemStatuses(no)).containsExactly("ORDER_ITEM_STATUS.RETURNED");
        assertThat(itemReasons(no).getLast()).contains("LOST_REFUND");
        assertThat(claim(r.claimNo(), "claim_type")).isEqualTo("CLAIM_TYPE.DELIVERY_ACCIDENT");
        assertThat(claim(r.claimNo(), "status")).isEqualTo("CLAIM_STATUS.COMPLETED");
        assertThat(jdbc.queryForObject("""
                SELECT cr.claim_reason_code FROM claim_item ci JOIN claim c USING (claim_id) JOIN claim_reason cr ON cr.claim_reason_id = ci.confirmed_reason_id
                 WHERE c.claim_no = ?""", String.class, r.claimNo())).isEqualTo("LOST_CARRIER");
        // 환불 완료 알림
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM member_notification n JOIN claim c USING (claim_id) WHERE c.claim_no = ? AND n.notification_type = 'NOTIFICATION_TYPE.REFUND_DONE'""",
                Long.class, r.claimNo())).isEqualTo(1);
        // 환불한 뒤에는 재발송 불가
        assertThatThrownBy(() -> accidents.resend(cs, dNo, "재발송")).hasMessageContaining("재발송할 분실 상품이 없어요");
        assertThat(accidents.accident(cs, dNo).refundClaimNo()).isEqualTo(r.claimNo());
    }

    @Test
    void 고객_사유_반송은_귀책을_확정해야_환불되고_편도_배송비_3000원을_뺀다() throws Exception {
        String no = pickedUp(1);
        String dNo = deliveryNo(no);
        String tracking = jdbc.queryForObject("SELECT tracking_no FROM delivery WHERE delivery_no = ?", String.class, dNo);
        assertThatThrownBy(() -> accidents.markBounced(cs, dNo, "MOVED", null)).hasMessageContaining("반송 사유");

        // 단계 1: 반송 확정 → 배송 반송 + 회수(반송, 같은 송장, 이동 중) + 반송 뒤 환불 클레임(귀책 확인 전)
        String claimNo = accidents.markBounced(cs, dNo, "REFUSED", "고객이 수령 거부");
        assertThat(deliveryStatus(dNo)).isEqualTo("DELIVERY_STATUS.BOUNCED");
        assertThat(shipmentItemStatuses(no)).containsExactly("SHIPMENT_ITEM_STATUS.BOUNCED");
        Map<String, Object> rs = jdbc.queryForMap("""
                SELECT rs.* FROM return_shipment rs JOIN claim_item ci ON ci.return_shipment_id = rs.return_shipment_id JOIN claim c USING (claim_id)
                 WHERE c.claim_no = ?""", claimNo);
        assertThat(rs).containsEntry("return_type", "RETURN_SHIPMENT_TYPE.BOUNCE").containsEntry("status", "RETURN_SHIPMENT_STATUS.IN_TRANSIT")
                .containsEntry("bounce_reason_type", "BOUNCE_REASON_TYPE.REFUSED").containsEntry("tracking_no", tracking);
        assertThat(claim(claimNo, "claim_type")).isEqualTo("CLAIM_TYPE.BOUNCE_REFUND");
        assertThat(claim(claimNo, "requester_type")).isEqualTo("CLAIM_REQUESTER_TYPE.SYSTEM");
        assertThat(claim(claimNo, "status")).isEqualTo("CLAIM_STATUS.COLLECTING");
        // 반품 관리 화면 "수거 완료(이동 중)" 단계에 보여요
        assertThat(returns.list(cs, "RETURN", "COLLECTING", byNo(claimNo)).items()).extracting(AdminReturnService.ReturnRow::reasonName)
                .containsExactly("반송(귀책 확인 전)");
        assertThatThrownBy(() -> returns.withdraw(cs, claimNo, "철회")).hasMessageContaining("반송은 철회할 수 없어요");
        assertThatThrownBy(() -> accidents.markBounced(cs, dNo, "REFUSED", null)).hasMessageContaining("이미 반송");

        // 단계 2: 도착 → 검수(재판매 가능)
        assertThatThrownBy(() -> returns.judge(cs, claimNo, 1, "APPROVE", "BOUNCE_CUSTOMER", "확인")).hasMessageContaining("도착");
        long normal = balanceOf("STOCK_GRADE.NORMAL");
        returns.arrive(wh, claimNo);
        assertThat(claimItemStatus(claimNo)).isEqualTo("CLAIM_ITEM_STATUS.ARRIVED");
        returns.inspect(wh, claimNo, 1, "RESELLABLE", null, null, null);
        assertThat(balanceOf("STOCK_GRADE.NORMAL")).isEqualTo(normal + 1);

        // 단계 3: 판정 — 귀책 확인 전으로는 승인 불가, 거절 없음, 근거 메모 필수
        assertThatThrownBy(() -> returns.judge(cs, claimNo, 1, "APPROVE", null, null)).hasMessageContaining("귀책을 먼저");
        assertThatThrownBy(() -> returns.judge(cs, claimNo, 1, "REJECT", "BOUNCE_CUSTOMER", "x")).hasMessageContaining("거절할 수 없어요");
        assertThatThrownBy(() -> returns.judge(cs, claimNo, 1, "APPROVE", "CHANGE_MIND", "x")).hasMessageContaining("확정 사유를 찾을 수 없어요");
        assertThatThrownBy(() -> returns.judge(cs, claimNo, 1, "APPROVE", "BOUNCE_CUSTOMER", "")).hasMessageContaining("근거");
        returns.judge(cs, claimNo, 1, "APPROVE", "BOUNCE_CUSTOMER", "택배사 반송 사유 '수취 거부' 확인");

        // 단계 4: 예상 = 29,000 − 반송 배송비 3,000 = 26,000 (배송비 환불 없음)
        assertThat(returns.detail(cs, claimNo).preview().total()).isEqualTo(26000);
        var result = returns.process(cs, claimNo);
        assertThat(result.refundResult()).as(result.message()).isEqualTo("DONE");
        assertThat(result.refundAmount()).isEqualTo(26000);
        assertThat(refundLines(no)).containsExactly("PRODUCT:29000", "BOUNCE_FEE_DEDUCT:-3000");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM refund_item ri JOIN refund r USING (refund_id) JOIN orders o ON o.order_id = r.order_id
                 WHERE o.order_no = ? AND ri.refund_item_type = 'REFUND_ITEM_TYPE.BOUNCE_FEE_DEDUCT' AND ri.deduction_return_shipment_id = ?""",
                Long.class, no, rs.get("return_shipment_id"))).isEqualTo(1);
        assertThat(payment(no)).containsEntry("status", "PAYMENT_STATUS.PARTIAL_CANCELED");
        assertThat(itemStatuses(no)).containsExactly("ORDER_ITEM_STATUS.RETURNED");
        assertThat(itemReasons(no).getLast()).contains("BOUNCE_REFUND");
        assertThat(claim(claimNo, "status")).isEqualTo("CLAIM_STATUS.COMPLETED");
    }

    @Test
    void 택배사_판매자_사유_반송은_차감_없이_배송비까지_전액_돌려준다() throws Exception {
        String no = pickedUp(1);
        String dNo = deliveryNo(no);
        String claimNo = accidents.markBounced(cs, dNo, "UNKNOWN_ADDRESS", "택배사 주소 입력 실수");
        returns.arrive(wh, claimNo);
        returns.inspect(wh, claimNo, 1, "RESELLABLE", null, null, null);
        returns.judge(cs, claimNo, 1, "APPROVE", "BOUNCE_COMPANY", "택배사 확인: 기사 주소 오독");
        var result = returns.process(cs, claimNo);
        // 29,000 + 배송비 3,000 = 32,000 = 결제 전액
        assertThat(result.refundAmount()).as(result.message()).isEqualTo(32000);
        assertThat(refundLines(no)).containsExactly("PRODUCT:29000", "SHIPPING_FEE_REFUND:3000");
        assertThat(payment(no)).containsEntry("status", "PAYMENT_STATUS.CANCELED");
        assertThat(itemStatuses(no)).containsExactly("ORDER_ITEM_STATUS.RETURNED");
    }

    @Test
    void 재발송_출고를_취소하면_재발송_예약이_풀리고_다시_재발송이나_분실_환불을_고를_수_있다() throws Exception {
        String no = pickedUp(1);
        String dNo = deliveryNo(no);
        accidents.markLost(cs, dNo, "택배사 분실 확인");
        long[] before = balance();
        String resend = accidents.resend(cs, dNo, "다시 보내요");
        assertThat(balance()[1]).isEqualTo(before[1] + 1);

        // 배송 대기 화면의 출고 취소: 재발송도 취소돼요
        var r = adminOrders.cancelShipments(wh, List.of(resend), "고객이 환불을 원해요");
        assertThat(r.failed()).isEmpty();
        assertThat(shipmentStatus(resend)).isEqualTo("SHIPMENT_STATUS.CANCELED");
        assertThat(balance()).containsExactly(before[0], before[1]);   // 재발송 예약이 풀렸어요
        assertThat(jdbc.queryForObject("""
                SELECT release_reason_type FROM stock_reservation r JOIN orders o USING (order_id) WHERE o.order_no = ? AND r.reservation_purpose_type = 'RESERVATION_PURPOSE_TYPE.RESEND'""",
                String.class, no)).isEqualTo("RESERVATION_RELEASE_REASON_TYPE.ADMIN");
        assertThat(itemStatuses(no)).containsExactly("ORDER_ITEM_STATUS.SHIPPED");   // 주문 상품은 그대로(분실 처리 대기)

        // 다시 분실 상품으로 보이고, 이번엔 분실 환불(29,000 + 배송비 3,000)
        var info = accidents.accident(cs, dNo);
        assertThat(info.pendingLost()).hasSize(1);
        assertThat(info.resendShipmentNo()).isNull();
        accidents.lostRefund(cs, dNo, "고객 요청으로 환불");
        assertThat(itemStatuses(no)).containsExactly("ORDER_ITEM_STATUS.RETURNED");
        assertThat(((Number) payment(no).get("cancelable_amount")).longValue()).isZero();
    }
}
