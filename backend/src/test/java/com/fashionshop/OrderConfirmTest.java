package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.order.OrderJobs;
import com.fashionshop.order.OrderService;

/**
 * 자동 구매 확정 시나리오: 주문 전 약관 고지 → 배송 완료 알림(확정 예정일) → 하루 전 알림(한 번만) → 자동 확정,
 * 미루는 경우(배송 문제 메모·미수령 신고), 고객 직접 확정, 화면 API. 단계마다 실제 값으로 대조해요.
 */
class OrderConfirmTest extends AdminOrderTestBase {

    @Autowired OrderJobs jobs;
    @Autowired OrderService orderService;
    @Autowired com.fashionshop.order.OrderNotifier notifier;
    @Autowired org.springframework.transaction.PlatformTransactionManager txm;

    /** 결제 → 출고 지시 → 피킹·포장 → 송장 → 집하 → 배송완료 처리 */
    private String deliveredOrder(int qty) throws Exception {
        String no = order(qty, true);
        assertThat(adminOrders.instruct(wh, List.of(no)).failed()).isEmpty();
        String s = (String) shipments(no).getFirst().get("shipment_no");
        pickAndPack(s, qty);
        shipping.registerTracking(wh, s, trackingNo());
        assertThat(shipping.pickUp(wh, List.of(s)).failed()).isEmpty();
        String dno = jdbc.queryForObject("SELECT d.delivery_no FROM delivery d JOIN shipment s USING (shipment_id) WHERE s.shipment_no = ?", String.class, s);
        assertThat(shipping.deliver(wh, List.of(dno), "DOOR", "수령 확인").failed()).isEmpty();
        return no;
    }

    private long orderId(String no) {
        return jdbc.queryForObject("SELECT order_id FROM orders WHERE order_no = ?", Long.class, no);
    }

    /** 확정 예정 일시를 옮겨요 (시간이 흐른 것처럼) */
    private void setConfirmAt(String no, String sqlExpr) {
        jdbc.update("UPDATE order_item SET auto_confirm_at = " + sqlExpr + ", updated_by = 'TEST' WHERE order_id = ?", orderId(no));
    }

    private List<Map<String, Object>> notices(String no, String type) {
        return jdbc.queryForList("""
                SELECT * FROM member_notification WHERE order_id = ? AND notification_type = ? ORDER BY member_notification_id""",
                orderId(no), "NOTIFICATION_TYPE." + type);
    }

    @Test
    void 시나리오1_주문서_약관과_배송_완료_알림으로_확정_예정일을_미리_알린다() throws Exception {
        // 단계 1: 주문서의 구매 조건은 1.2 (자동 구매 확정 안내 + 반송비 안내 포함)
        Member m = member();
        String checkout = m.b().get("/api/checkout").body();
        assertThat(checkout).contains("자동으로 구매 확정").contains("편도 배송비");
        assertThat(jdbc.queryForObject("""
                SELECT terms_version FROM terms WHERE terms_type = 'TERMS_TYPE.PURCHASE' AND status = 'TERMS_STATUS.FINAL' AND start_at <= NOW(3)
                 ORDER BY start_at DESC LIMIT 1""", String.class)).isEqualTo("1.2");

        // 단계 2: 배송 완료 → 알림 1건: 배송 완료, 이메일, 가린 주소, 기준일 = 확정 예정일, 발송 완료
        String no = deliveredOrder(2);
        LocalDateTime confirmAt = jdbc.queryForObject("SELECT MIN(auto_confirm_at) FROM order_item WHERE order_id = ?", LocalDateTime.class, orderId(no));
        LocalDateTime deliveredAt = jdbc.queryForObject("SELECT MIN(delivered_at) FROM order_item WHERE order_id = ?", LocalDateTime.class, orderId(no));
        assertThat(confirmAt).isEqualTo(deliveredAt.plusDays(7));
        var n = notices(no, "DELIVERED");
        assertThat(n).hasSize(1);
        assertThat(n.getFirst()).containsEntry("channel_type", "NOTIFICATION_CHANNEL_TYPE.EMAIL").containsEntry("status", "NOTIFICATION_STATUS.SENT")
                .containsEntry("template_code", "ORDER_DELIVERED");
        assertThat((String) n.getFirst().get("recipient_masked")).contains("***@example.com");
        assertThat(String.valueOf(n.getFirst().get("notice_base_date"))).isEqualTo(confirmAt.toLocalDate().toString());

        // 단계 3: 고객 주문 상세에 확정 예정일, 확정 가능
        var d = orderService.detail(lastMember.id(), no);
        assertThat(d.lines().getFirst().autoConfirmAt()).isEqualTo(confirmAt);
        assertThat(d.lines().getFirst().status()).isEqualTo("DELIVERED");
        assertThat(d.canConfirm()).isTrue();

        // 단계 4: 아직 예정일 전이면 작업이 아무것도 안 해요 (알림 기간도 아님)
        jobs.confirmOnce();
        assertThat(itemStatuses(no)).containsOnly("ORDER_ITEM_STATUS.DELIVERED");
        assertThat(notices(no, "CONFIRM_SOON")).isEmpty();
    }

    @Test
    void 시나리오2_하루_전에_한_번_알리고_예정일이_지나면_자동_확정한다() throws Exception {
        String no = deliveredOrder(2);
        String other = deliveredOrder(1);   // 예정일이 안 된 주문은 그대로여야 해요

        // 단계 1: 확정 12시간 전 → 하루 전 알림 1건. 두 번 돌려도 1건
        setConfirmAt(no, "NOW(3) + INTERVAL 12 HOUR");
        jobs.confirmOnce();
        jobs.confirmOnce();
        var soon = notices(no, "CONFIRM_SOON");
        assertThat(soon).hasSize(1);
        assertThat(soon.getFirst()).containsEntry("template_code", "ORDER_CONFIRM_SOON").containsEntry("status", "NOTIFICATION_STATUS.SENT");
        assertThat(itemStatuses(no)).containsOnly("ORDER_ITEM_STATUS.DELIVERED");

        // 단계 2: 예정일이 지남 → 2개 모두 구매 확정, 이력 사유 "자동 확정", 처리자 시스템
        setConfirmAt(no, "NOW(3) - INTERVAL 1 MINUTE");
        var r = jobs.confirmOnce();
        assertThat(r.confirmedItems()).isGreaterThanOrEqualTo(2);
        assertThat(itemStatuses(no)).containsOnly("ORDER_ITEM_STATUS.CONFIRMED");
        assertThat(itemReasons(no)).endsWith("ORDER_ITEM_STATUS_REASON_TYPE.DELIVERED", "ORDER_ITEM_STATUS_REASON_TYPE.AUTO_CONFIRM");
        assertThat(jdbc.queryForMap("""
                SELECT h.changed_by_type, h.change_reason FROM order_item_status_history h
                 WHERE h.order_id = ? AND h.order_item_seq = 1 ORDER BY h.status_history_seq DESC LIMIT 1""", orderId(no)))
                .containsEntry("changed_by_type", "ACTOR_TYPE.SYSTEM").containsEntry("change_reason", "배송 완료 7일 경과 자동 확정");
        assertThat(itemStatuses(other)).containsOnly("ORDER_ITEM_STATUS.DELIVERED");

        // 단계 3: 다시 돌려도 이력이 늘지 않아요
        int before = itemReasons(no).size();
        jobs.confirmOnce();
        assertThat(itemReasons(no)).hasSize(before);

        // 단계 4: 관리자 배송 완료 탭: 확정 2개
        String tn = jdbc.queryForObject("SELECT d.tracking_no FROM delivery d WHERE d.order_id = ?", String.class, orderId(no));
        var row = shipping.shippingList(cs, "DELIVERED", new com.fashionshop.order.AdminOrderService.Search(null, null, "TRACKING_NO", tn, "", 1, 20))
                .items().getFirst();
        assertThat(row.confirmedCount()).isEqualTo(2);
        assertThat(row.autoConfirmAt()).isNull();   // 남은 배송 완료 물건이 없어요
    }

    @Test
    void 시나리오3_배송_문제_메모나_미수령_신고가_있으면_미루고_풀리면_확정한다() throws Exception {
        String memoNo = deliveredOrder(1);
        String reportNo = deliveredOrder(1);
        setConfirmAt(memoNo, "NOW(3) + INTERVAL 6 HOUR");
        setConfirmAt(reportNo, "NOW(3) - INTERVAL 1 MINUTE");

        // 단계 1: 처리 필요 "배송 문제" 메모 → 하루 전 알림도, 확정도 안 해요
        jdbc.update("""
                INSERT INTO order_admin_memo (order_id, memo_seq, memo_type, memo_content, written_by_admin_id, status, destroy_scheduled_at, created_by, updated_by)
                SELECT ?, IFNULL(MAX(memo_seq), 0) + 1, 'MEMO_TYPE.DELIVERY_ISSUE', '고객: 상자 파손 문의', ?, 'MEMO_STATUS.NEEDED', NOW(3) + INTERVAL 3 YEAR, 'TEST', 'TEST'
                  FROM order_admin_memo WHERE order_id = ?""", orderId(memoNo), writer, orderId(memoNo));
        // 미수령 신고 (고객 "못 받았어요"는 다음 단계 기능이라 DB로 직접)
        jdbc.update("UPDATE delivery SET not_received_reported_at = NOW(3), updated_by = 'TEST' WHERE order_id = ?", orderId(reportNo));
        jobs.confirmOnce();
        assertThat(notices(memoNo, "CONFIRM_SOON")).isEmpty();
        assertThat(itemStatuses(reportNo)).containsOnly("ORDER_ITEM_STATUS.DELIVERED");
        setConfirmAt(memoNo, "NOW(3) - INTERVAL 1 MINUTE");
        jobs.confirmOnce();
        assertThat(itemStatuses(memoNo)).containsOnly("ORDER_ITEM_STATUS.DELIVERED");
        // 고객도 확정할 수 없어요
        assertThat(orderService.detail(lastMember.id(), reportNo).canConfirm()).isFalse();

        // 단계 2: 메모 처리 완료 / 신고 정리 → 다음 실행에 확정
        jdbc.update("""
                UPDATE order_admin_memo SET status = 'MEMO_STATUS.DONE', processed_by_admin_id = ?, processed_at = NOW(3), updated_by = 'TEST'
                 WHERE order_id = ? AND memo_type = 'MEMO_TYPE.DELIVERY_ISSUE'""", writer, orderId(memoNo));
        jobs.confirmOnce();
        assertThat(itemStatuses(memoNo)).containsOnly("ORDER_ITEM_STATUS.CONFIRMED");
        assertThat(itemStatuses(reportNo)).containsOnly("ORDER_ITEM_STATUS.DELIVERED");   // 신고는 그대로라 계속 미뤄요
    }

    @Test
    void 시나리오4_고객이_직접_구매_확정한다() throws Exception {
        String no = deliveredOrder(2);
        Member owner = lastMember;
        String notDelivered = order(1, true);
        Member other = lastMember;

        // 단계 1: 남의 주문 → 404, 배송 전 주문 → 거절
        assertThat(other.b().post("/api/orders/" + no + "/confirm", "{}").statusCode()).isEqualTo(404);
        var early = other.b().post("/api/orders/" + notDelivered + "/confirm", "{}");
        assertThat(early.statusCode()).isEqualTo(400);
        assertThat(early.body()).contains("배송 완료된 상품이 없어요");

        // 단계 2: 본인 → 2개 확정, 이력 "고객 확정", 처리자 고객
        var ok = owner.b().post("/api/orders/" + no + "/confirm", "{}");
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(ok.body()).contains("\"confirmed\":2");
        assertThat(itemStatuses(no)).containsOnly("ORDER_ITEM_STATUS.CONFIRMED");
        assertThat(itemReasons(no)).endsWith("ORDER_ITEM_STATUS_REASON_TYPE.CUSTOMER_CONFIRM");
        assertThat(jdbc.queryForObject("""
                SELECT changed_by_type FROM order_item_status_history WHERE order_id = ? AND order_item_seq = 2
                 ORDER BY status_history_seq DESC LIMIT 1""", String.class, orderId(no))).isEqualTo("ACTOR_TYPE.CUSTOMER");

        // 단계 3: 다시 → "이미 구매 확정", 상세 화면에는 버튼이 꺼져요
        assertThat(owner.b().post("/api/orders/" + no + "/confirm", "{}").body()).contains("이미 구매 확정된 주문");
        String detail = owner.b().get("/api/orders/" + no).body();
        assertThat(detail).contains("\"canConfirm\":false").contains("\"status\":\"CONFIRMED\"");
        assertThatThrownBy(() -> orderService.confirm(owner.id(), "20990101-00000000")).hasMessageContaining("주문을 찾을 수 없어요");
        // 로그인 안 하면 401
        assertThat(new TestBrowser(port).post("/api/orders/" + no + "/confirm", "{}").statusCode()).isEqualTo(401);
    }

    @Test
    void 시나리오5_알림은_거래가_끝난_뒤에_보내고_롤백되면_남지_않고_확정_예정_알림은_DB가_한_번만_받는다() throws Exception {
        String no = deliveredOrder(1);
        long id = orderId(no);
        var tx = new org.springframework.transaction.support.TransactionTemplate(txm);
        LocalDateTime at = LocalDateTime.now().plusDays(1);

        // B1: 업무 거래 안에서는 "대기"로만 남고, 거래가 끝난 뒤 발송하면 "발송 완료"
        tx.executeWithoutResult(s -> assertThat(notifier.confirmSoon(id, at, "TEST")).isTrue());
        assertThat(notices(no, "CONFIRM_SOON").getFirst()).containsEntry("status", "NOTIFICATION_STATUS.PENDING");
        assertThat(notifier.dispatchPending("TEST")).isGreaterThanOrEqualTo(1);
        assertThat(notifier.dispatchPending("TEST")).isZero();   // 다시 불러도 두 번 보내지 않아요
        var n = notices(no, "CONFIRM_SOON");
        assertThat(n).hasSize(1);
        assertThat(n.getFirst()).containsEntry("status", "NOTIFICATION_STATUS.SENT");
        assertThat(n.getFirst().get("sent_at")).isNotNull();

        // 롤백되면 기록도 메일도 없음 (다른 날짜로)
        tx.executeWithoutResult(s -> {
            assertThat(notifier.confirmSoon(id, at.plusDays(3), "TEST")).isTrue();
            s.setRollbackOnly();
        });
        assertThat(notices(no, "CONFIRM_SOON")).hasSize(1);

        // B2: 같은 주문·같은 확정일은 DB 고유키가 막아요 (코드 확인을 건너뛰어도)
        var first = n.getFirst();
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO member_notification (customer_id, notification_type, channel_type, recipient_masked, template_code, order_id,
                                                 notice_base_date, status, created_by, updated_by)
                VALUES (?, 'NOTIFICATION_TYPE.CONFIRM_SOON', 'NOTIFICATION_CHANNEL_TYPE.EMAIL', 'x', 'ORDER_CONFIRM_SOON', ?, ?, 'NOTIFICATION_STATUS.PENDING', 'TEST', 'TEST')""",
                first.get("customer_id"), id, first.get("notice_base_date")))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        // 같은 날 두 번 불러도 한 번
        tx.executeWithoutResult(s -> assertThat(notifier.confirmSoon(id, at, "TEST")).isFalse());
        assertThat(notices(no, "CONFIRM_SOON")).hasSize(1);
    }
}
