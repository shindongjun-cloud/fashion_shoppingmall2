package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.order.CarrierSync;
import com.fashionshop.order.OrderNotifier;

/**
 * 가짜 택배사(데모) + 주문 완료 메일
 * - 결제가 끝나면 "주문 완료" 알림이 남고 바로 보내져요(비회원은 주문번호·조회 방법 포함)
 * - 가짜 택배사: 집하 뒤 단계마다 이동 중 → 배송 출발 → 배송 완료(업체 조회), 고객 주문 상세에 단계가 보이고 배송 완료 알림이 나가요
 * - 미수령 신고 중인 배송은 건드리지 않아요
 */
class CarrierAndMailTest extends AdminOrderTestBase {

    @Autowired TransactionTemplate tx;
    @Autowired OrderNotifier notifier;

    CarrierSync fake() {
        return new CarrierSync(jdbcClient, tx, shipping, notifier, "fake", 2);
    }

    @Test
    void 결제가_끝나면_주문_완료_메일이_나간다() throws Exception {
        String no = order(1, true);
        var n = jdbc.queryForMap("""
                SELECT template_code, status, channel_type FROM member_notification
                 WHERE order_id = ? AND notification_type = 'NOTIFICATION_TYPE.PAYMENT_DONE'""", orderIdOf(no));
        assertThat(n.get("template_code")).isEqualTo("ORDER_PAID");
        assertThat(n.get("status")).isEqualTo("NOTIFICATION_STATUS.SENT");
    }

    @Test
    void 가짜_택배사가_이동_중_배송_출발_배송_완료로_바꾸고_주문_상세에_단계가_보인다() throws Exception {
        assertThat(CarrierSync.fakeTrack(LocalDateTime.of(2026, 12, 6, 10, 0), 2, LocalDateTime.of(2026, 12, 6, 10, 5)))
                .extracting(CarrierSync.Step::status).containsExactly("DELIVERY_STATUS.IN_TRANSIT", "DELIVERY_STATUS.OUT_FOR_DELIVERY");

        String no = pickedUp(1);
        String dno = deliveryNo(no);
        assertThat(new CarrierSync(jdbcClient, tx, shipping, notifier, "off", 2).syncOnce()).isZero();   // 꺼져 있으면 그대로

        // 3분 뒤: 이동 중까지만
        fake().syncOnce(LocalDateTime.now().plusMinutes(3));
        assertThat(jdbc.queryForObject("SELECT status FROM delivery WHERE delivery_no = ?", String.class, dno)).isEqualTo("DELIVERY_STATUS.IN_TRANSIT");
        // 10분 뒤: 배송 출발 → 배송 완료 (근거 = 업체 조회, 수령 장소 = 문 앞)
        fake().syncOnce(LocalDateTime.now().plusMinutes(10));
        var d = jdbc.queryForMap("SELECT status, delivered_evidence_type, delivered_place_type FROM delivery WHERE delivery_no = ?", dno);
        assertThat(d.get("status")).isEqualTo("DELIVERY_STATUS.DELIVERED");
        assertThat(d.get("delivered_evidence_type")).isEqualTo("DELIVERY_SOURCE_TYPE.CARRIER_QUERY");
        assertThat(d.get("delivered_place_type")).isEqualTo("DELIVERED_PLACE_TYPE.DOOR");
        List<String> sources = jdbc.queryForList("""
                SELECT h.change_source_type FROM delivery_status_history h JOIN delivery d USING (delivery_id)
                 WHERE d.delivery_no = ? AND h.after_status IN ('DELIVERY_STATUS.IN_TRANSIT', 'DELIVERY_STATUS.OUT_FOR_DELIVERY', 'DELIVERY_STATUS.DELIVERED')
                 ORDER BY h.status_history_seq""", String.class, dno);
        assertThat(sources).containsOnly("DELIVERY_SOURCE_TYPE.CARRIER_QUERY").hasSize(3);
        assertThat(itemStatuses(no)).containsOnly("ORDER_ITEM_STATUS.DELIVERED");
        assertThat(jdbc.queryForObject("""
                SELECT status FROM member_notification WHERE order_id = ? AND notification_type = 'NOTIFICATION_TYPE.DELIVERED'""", String.class, orderIdOf(no)))
                .isEqualTo("NOTIFICATION_STATUS.SENT");

        // 고객 주문 상세: 집하 완료 → 이동 중 → 배송 출발 → 배송 완료
        String detail = lastMember.b().get("/api/orders/" + no).body();
        assertThat(detail).contains("\"steps\":[{\"status\":\"PICKED_UP\"").contains("\"status\":\"IN_TRANSIT\"")
                .contains("\"status\":\"OUT_FOR_DELIVERY\"").contains("\"status\":\"DELIVERED\"");

        // 다시 돌려도 바뀌는 것 없음
        assertThat(fake().syncOnce(LocalDateTime.now().plusMinutes(20))).isZero();
    }

    @Test
    void 미수령_신고_중인_배송은_가짜_택배사가_건드리지_않는다() throws Exception {
        String no = pickedUp(1);
        jdbc.update("UPDATE delivery SET not_received_reported_at = NOW(3), updated_by = 'SYSTEM' WHERE delivery_no = ?", deliveryNo(no));
        fake().syncOnce(LocalDateTime.now().plusMinutes(10));
        assertThat(jdbc.queryForObject("SELECT status FROM delivery WHERE delivery_no = ?", String.class, deliveryNo(no))).isEqualTo("DELIVERY_STATUS.PICKED_UP");
    }
}
