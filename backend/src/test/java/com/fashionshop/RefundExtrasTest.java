package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.order.AdditionalRefundService;
import com.fashionshop.order.AdminReturnService;
import com.fashionshop.order.RefundTransferService;
import com.fashionshop.order.SoldOutCancelService;

/**
 * 묶음 6 환불 시나리오: 직접 송금(계좌 요청·재요청·2인 승인·계좌 파기), 지연배상금, 판정 변경 추가 환불(RF-120),
 * 판매 후 품절 취소(IV-185·O-182), 신청 없는 반품(DL-82)·오배송 회수. 상품 29,000원, 배송비 3,000원(5만원 미만)
 */
class RefundExtrasTest extends AdminOrderTestBase {

    @Autowired RefundTransferService transfers;
    @Autowired AdditionalRefundService additional;
    @Autowired SoldOutCancelService soldOut;
    @Autowired AdminReturnService returns;

    /** 승인자와 다른 두 번째 최고 관리자 */
    ActiveAdmin superB() {
        return new ActiveAdmin(approver, 0, "SUPER", true, false, true, true);
    }

    Map<String, Object> refund(String refundNo) {
        return jdbc.queryForMap("SELECT * FROM refund WHERE refund_no = ?", refundNo);
    }

    String lastRefundNo(String orderNo) {
        return jdbc.queryForObject("SELECT r.refund_no FROM refund r JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY r.refund_id DESC LIMIT 1",
                String.class, orderNo);
    }

    long notices(String orderNo, String type) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM member_notification n JOIN orders o ON o.order_id = n.order_id WHERE o.order_no = ? AND n.notification_type = ?""",
                Long.class, orderNo, "NOTIFICATION_TYPE." + type);
    }

    /** 고객 취소인데 토스가 거절 → 실패한 환불 → 그 환불 그대로 직접 송금으로 전환(계좌 요청). 돌려준 값 = 환불 번호 */
    String failedThenConverted(Member m, String orderNo, int seq) throws Exception {
        toss.cancelScript.add(FakeToss.Next.REJECT);
        var c = m.b().post("/api/orders/" + orderNo + "/cancel", "{\"seqs\":[" + seq + "],\"reason\":\"마음이 바뀌었어요\"}");
        assertThat(c.statusCode()).as(c.body()).isEqualTo(200);
        assertThat(field(c.body(), "result")).isEqualTo("FAILED");
        String failed = lastRefundNo(orderNo);
        assertThat(refund(failed)).containsEntry("status", "REFUND_STATUS.FAILED");
        // 사유 없으면 안 돼요
        assertThatThrownBy(() -> transfers.convertFailed(cs, failed, " ")).hasMessageContaining("사유");
        String converted = transfers.convertFailed(cs, failed, "카드사 취소 불가 안내");
        assertThat(converted).isEqualTo(failed);
        assertThat(refund(failed)).containsEntry("status", "REFUND_STATUS.FAILED").containsEntry("account_request_count", 1);
        assertThat(refund(failed).get("account_requested_at")).isNotNull();
        assertThatThrownBy(() -> transfers.convertFailed(cs, failed, "또")).hasMessageContaining("이미");
        // 결제 확인 목록에서는 빠지고, 다시 보내기도 막혀요
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_cancel c JOIN refund r USING (refund_id) WHERE r.refund_no = ?", Long.class, failed)).isEqualTo(1);
        return converted;
    }

    @Test
    void 직접_송금은_계좌_입력_예금주_확인_2인_승인_뒤_완료되고_그_결제는_계속_직접_송금이다() throws Exception {
        String no = order(2, true);   // 58,000원(무료 배송)
        Member m = lastMember;
        String r = failedThenConverted(m, no, 1);
        assertThat(((Number) refund(r).get("refund_total_amount")).longValue()).isEqualTo(29000);
        assertThat(notices(no, "REFUND_ACCOUNT_REQUEST")).isEqualTo(1);

        // 고객 화면: 넣어야 할 계좌 1건
        var pending = m.b().get("/api/me/refund-accounts");
        assertThat(pending.body()).contains(r);
        // 예금주가 회원 이름(홍길동)과 다르면 불일치 → 계좌를 못 받은 상태 그대로
        var bad = m.b().post("/api/me/refund-accounts/" + r, "{\"bankCode\":\"KB\",\"accountNo\":\"123-456-789012\",\"holder\":\"김철수\"}");
        assertThat(bad.body()).contains("MISMATCHED");
        assertThat(refund(r)).containsEntry("status", "REFUND_STATUS.FAILED").containsEntry("holder_check_result_type", "HOLDER_CHECK_RESULT_TYPE.MISMATCHED");
        assertThat(refund(r).get("account_received_at")).isNull();
        var ok = m.b().post("/api/me/refund-accounts/" + r, "{\"bankCode\":\"KB\",\"accountNo\":\"123-456-789012\",\"holder\":\"홍길동\"}");
        assertThat(ok.body()).contains("MATCHED");
        assertThat(refund(r)).containsEntry("status", "REFUND_STATUS.FAILED").containsEntry("account_no_masked", "123******012");
        assertThat(refund(r).get("account_received_at")).isNotNull();

        // 승인 전 송금 불가, 승인한 사람은 송금 기록 불가(RF-115)
        assertThatThrownBy(() -> transfers.execute(superB(), r, "TR-1")).hasMessageContaining("승인");
        transfers.approve(superA, r);
        assertThatThrownBy(() -> transfers.execute(superA, r, "TR-1")).hasMessageContaining("RF-115");
        // 물류센터는 송금 권한이 없어요
        assertThatThrownBy(() -> transfers.execute(wh, r, "TR-1")).hasMessageContaining("권한");
        long tossCalls = toss.cancelCalls.get();
        transfers.execute(superB(), r, "TR-20261223-001");
        assertThat(toss.cancelCalls.get()).isEqualTo(tossCalls);   // 토스는 부르지 않아요
        assertThat(refund(r)).containsEntry("status", "REFUND_STATUS.COMPLETED").containsEntry("transfer_reference_no", "TR-20261223-001");
        assertThat(jdbc.queryForObject("""
                SELECT c.status FROM payment_cancel c JOIN refund r USING (refund_id) WHERE r.refund_no = ? AND c.refund_method_type = 'REFUND_METHOD_TYPE.DIRECT_TRANSFER'""",
                String.class, r)).isEqualTo("CANCEL_STATUS.DONE");
        assertThat(itemStatuses(no)).containsExactly("ORDER_ITEM_STATUS.CANCELED", "ORDER_ITEM_STATUS.PAID");
        assertThat(notices(no, "REFUND_DONE")).isEqualTo(1);

        // PM-142: 직접 송금한 결제는 다음 환불도 직접 송금(토스 취소 없음)
        var c2 = m.b().post("/api/orders/" + no + "/cancel", "{\"seqs\":[2],\"reason\":\"다 취소\"}");
        assertThat(field(c2.body(), "result")).as(c2.body()).isEqualTo("ACCOUNT_WAIT");
        assertThat(toss.cancelCalls.get()).isEqualTo(tossCalls);
        String r2 = lastRefundNo(no);
        assertThat(refund(r2)).containsEntry("status", "REFUND_STATUS.ACCOUNT_WAIT");
        // 계좌 대기 → 실행 대기 → 승인 → 송금 → 완료 (일반 흐름)
        m.b().post("/api/me/refund-accounts/" + r2, "{\"bankCode\":\"KB\",\"accountNo\":\"123456789012\",\"holder\":\"홍 길동\"}");
        assertThat(refund(r2)).containsEntry("status", "REFUND_STATUS.EXECUTE_WAIT");
        transfers.approve(superA, r2);
        transfers.execute(superB(), r2, "TR-20261223-002");
        assertThat(refund(r2)).containsEntry("status", "REFUND_STATUS.COMPLETED");
        assertThat(itemStatuses(no)).containsExactly("ORDER_ITEM_STATUS.CANCELED", "ORDER_ITEM_STATUS.CANCELED");
        assertThat(jdbc.queryForObject("SELECT p.status FROM payment p JOIN orders o USING (order_id) WHERE o.order_no = ?", String.class, no))
                .isEqualTo("PAYMENT_STATUS.CANCELED");

        // 송금 + 30일 지나면 계좌 원문만 지워요(표시값은 남김)
        jdbc.update("UPDATE refund SET account_delete_due_date = CURDATE() - INTERVAL 1 DAY WHERE refund_no = ?", r);
        assertThat(transfers.destroyDue("TEST")).isGreaterThanOrEqualTo(1);
        assertThat(refund(r).get("account_no_encrypted")).isNull();
        assertThat(refund(r)).containsEntry("account_no_masked", "123******012");
    }

    @Test
    void 환급_기한보다_늦게_끝나면_지연배상금_환불이_생기고_같은_계좌로_송금한다() throws Exception {
        String no = order(1, true);   // 32,000원
        Member m = lastMember;
        String r = failedThenConverted(m, no, 1);
        m.b().post("/api/me/refund-accounts/" + r, "{\"bankCode\":\"SHINHAN\",\"accountNo\":\"110123456789\",\"holder\":\"홍길동\"}");
        // 환급 기한을 10일 전으로 (계좌 요청 → 받기는 같은 날이라 빼는 기간 0일)
        jdbc.update("UPDATE refund SET refund_due_date = CURDATE() - INTERVAL 10 DAY WHERE refund_no = ?", r);
        transfers.approve(superA, r);
        transfers.execute(superB(), r, "TR-LATE-1");
        assertThat(refund(r)).containsEntry("delay_days", 10);
        long total = ((Number) refund(r).get("refund_total_amount")).longValue();
        String comp = jdbc.queryForObject("SELECT refund_no FROM refund WHERE original_refund_id = ? AND refund_type = 'REFUND_TYPE.DELAY_COMPENSATION'",
                String.class, refund(r).get("refund_id"));
        long expected = total * 15 * 10 / 100 / 365;   // 연 15% × 10일, 1원 미만 버림
        assertThat(((Number) refund(comp).get("refund_total_amount")).longValue()).isEqualTo(expected);
        assertThat(refund(comp)).containsEntry("status", "REFUND_STATUS.EXECUTE_WAIT").containsEntry("holder_check_result_type", "HOLDER_CHECK_RESULT_TYPE.MATCHED");
        transfers.approve(superA, comp);
        transfers.execute(superB(), comp, "TR-COMP-1");
        assertThat(refund(comp)).containsEntry("status", "REFUND_STATUS.COMPLETED");
        assertThat(refund(comp).get("completed_at")).isNotNull();
        // 배상금에는 또 배상금이 붙지 않아요
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refund WHERE original_refund_id = ?", Long.class, refund(comp).get("refund_id"))).isZero();
    }

    @Test
    void 계좌를_안_주면_7일마다_3번까지_다시_요청하고_그_뒤엔_관리자_메모를_한_번_남긴다() throws Exception {
        String no = order(1, true);
        String r = failedThenConverted(lastMember, no, 1);
        jdbc.update("UPDATE refund SET account_requested_at = account_requested_at - INTERVAL 8 DAY WHERE refund_no = ?", r);
        transfers.rerequestDue("TEST");
        assertThat(refund(r)).containsEntry("account_request_count", 2);
        jdbc.update("UPDATE refund SET account_requested_at = account_requested_at - INTERVAL 7 DAY WHERE refund_no = ?", r);
        transfers.rerequestDue("TEST");
        assertThat(refund(r)).containsEntry("account_request_count", 3);
        assertThat(notices(no, "REFUND_ACCOUNT_REQUEST")).isEqualTo(3);
        jdbc.update("UPDATE refund SET account_requested_at = account_requested_at - INTERVAL 7 DAY WHERE refund_no = ?", r);
        transfers.rerequestDue("TEST");
        transfers.rerequestDue("TEST");
        assertThat(refund(r)).containsEntry("account_request_count", 3);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM order_admin_memo m JOIN orders o USING (order_id) WHERE o.order_no = ? AND m.memo_content LIKE '%3번 요청%'""",
                Long.class, no)).isEqualTo(1);
    }

    @Test
    void 고객_사유로_환불한_반품을_판매자_사유로_바꾸면_뺀_반품_배송비를_추가_환불한다() throws Exception {
        String no = pickedUp(1);
        assertThat(shipping.deliver(wh, List.of(deliveryNo(no)), "DOOR", "완료").failed()).isEmpty();
        Member m = lastMember;
        String form = "{\"type\":\"RETURN\",\"items\":[{\"seq\":1}],\"reasonCode\":\"CHANGE_MIND\",\"detail\":\"\",\"pickupPlace\":\"DOOR\"}";
        var req = m.b().postFile("/api/orders/" + no + "/claims", "form", form, "photos", "", new byte[0]);
        String claimNo = field(req.body(), "claimNo");
        returns.registerPickup(cs, claimNo, trackingNo());
        returns.pickedUp(wh, claimNo);
        returns.arrive(wh, claimNo);
        returns.inspect(wh, claimNo, 1, "RESELLABLE", null, null, null);
        returns.judge(cs, claimNo, 1, "APPROVE", null, null);
        assertThat(returns.process(cs, claimNo).refundAmount()).isEqualTo(26000);   // 반품 배송비 3,000 차감

        // 고객 이의 인용: 판매자 사유(불량)로 변경 → 추가 환불 3,000원 제안
        assertThatThrownBy(() -> additional.propose(cs, claimNo, 1, "CHANGE_MIND", null, "이의")).hasMessageContaining("판매자 사유");
        assertThatThrownBy(() -> additional.propose(cs, claimNo, 1, "DEFECT", 5000L, "이의")).hasMessageContaining("3,000");
        String add = additional.propose(cs, claimNo, 1, "DEFECT", null, "사진 재확인 결과 봉제 불량");
        assertThat(refund(add)).containsEntry("refund_type", "REFUND_TYPE.ADDITIONAL").containsEntry("status", "REFUND_STATUS.CALCULATING");
        assertThat(additional.pending(cs)).extracting(AdditionalRefundService.Pending::refundNo).contains(add);
        // 같은 사람은 승인 불가(RF-79). superA = cs와 같은 관리자 번호
        assertThatThrownBy(() -> additional.approve(superA, add)).hasMessageContaining("RF-79");
        var res = additional.approve(superB(), add);
        assertThat(res.result()).as(res.message()).isEqualTo("DONE");
        assertThat(refund(add)).containsEntry("status", "REFUND_STATUS.COMPLETED");
        assertThat(jdbc.queryForObject("SELECT refund_item_type FROM refund_item ri JOIN refund r USING (refund_id) WHERE r.refund_no = ?", String.class, add))
                .isEqualTo("REFUND_ITEM_TYPE.ADMIN_ADJUST");
        Map<String, Object> pay = jdbc.queryForMap("SELECT p.* FROM payment p JOIN orders o USING (order_id) WHERE o.order_no = ?", no);
        assertThat(((Number) pay.get("canceled_total_amount")).longValue()).isEqualTo(29000);
        assertThat(jdbc.queryForObject("""
                SELECT cr.claim_reason_code FROM claim_item ci JOIN claim c USING (claim_id) JOIN claim_reason cr ON cr.claim_reason_id = ci.confirmed_reason_id
                 WHERE c.claim_no = ?""", String.class, claimNo)).isEqualTo("DEFECT");
        // 더 돌려줄 배송비가 없으면 다시 제안 불가
        assertThatThrownBy(() -> additional.propose(cs, claimNo, 1, "DEFECT", null, "또")).hasMessageContaining("판매자 사유");
    }

    @Test
    void 판매_후_품절이면_결제가_늦은_주문부터_취소하고_품절_알림을_보낸다() throws Exception {
        String early = order(1, true);
        String late = order(1, true);
        var preview = soldOut.preview(cs, sku);
        assertThat(preview.getFirst().orderNo()).isEqualTo(late);
        assertThatThrownBy(() -> soldOut.cancel(wh, sku, 1, "파손")).hasMessageContaining("권한");
        var r = soldOut.cancel(cs, sku, 1, "검수 중 파손 1개");
        assertThat(r.skipped()).isEmpty();
        assertThat(r.canceled()).hasSize(1);
        assertThat(r.canceled().getFirst().orderNo()).isEqualTo(late);
        assertThat(r.canceled().getFirst().result()).isEqualTo("DONE");
        assertThat(itemStatuses(late)).containsExactly("ORDER_ITEM_STATUS.CANCELED");
        assertThat(itemStatuses(early)).containsExactly("ORDER_ITEM_STATUS.PAID");
        assertThat(reservedCount(late)).isZero();
        assertThat(jdbc.queryForMap("SELECT c.claim_type, c.requester_type, c.channel_type FROM claim c JOIN orders o USING (order_id) WHERE o.order_no = ?", late))
                .containsEntry("claim_type", "CLAIM_TYPE.SOLD_OUT").containsEntry("requester_type", "CLAIM_REQUESTER_TYPE.SYSTEM")
                .containsEntry("channel_type", "CLAIM_CHANNEL_TYPE.SYSTEM");
        assertThat(notices(late, "SOLD_OUT_CANCEL")).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM order_admin_memo m JOIN orders o USING (order_id) WHERE o.order_no = ? AND m.memo_type = 'MEMO_TYPE.SOLD_OUT_AFTER_SALE'""",
                Long.class, late)).isEqualTo(1);
        // 판매자 사유라 배송비까지 전액
        assertThat(jdbc.queryForObject("SELECT p.status FROM payment p JOIN orders o USING (order_id) WHERE o.order_no = ?", String.class, late))
                .isEqualTo("PAYMENT_STATUS.CANCELED");
    }

    @Test
    void 신청_없는_반품은_주문을_연결한_뒤_클레임을_만들고_반품_배송비를_빼지_않는다_오배송은_오배송_회수() throws Exception {
        String no = pickedUp(1);
        assertThat(shipping.deliver(wh, List.of(deliveryNo(no)), "DOOR", "완료").failed()).isEmpty();
        String rs = returns.registerUnrequested(wh, null, null);
        assertThat(returns.unrequested(wh)).extracting(AdminReturnService.Unrequested::returnShipmentNo).contains(rs);
        assertThatThrownBy(() -> returns.linkUnrequested(wh, rs, no, List.of(1), " ")).hasMessageContaining("근거");
        String claimNo = returns.linkUnrequested(wh, rs, no, List.of(1), "상자 안 메모에 주문번호");
        assertThat(jdbc.queryForObject("SELECT order_linked_at IS NOT NULL FROM return_shipment WHERE return_shipment_no = ?", Boolean.class, rs)).isTrue();
        assertThatThrownBy(() -> returns.linkUnrequested(wh, rs, no, List.of(1), "다시")).hasMessageContaining("DL-76");
        assertThat(jdbc.queryForMap("SELECT claim_type, requester_type FROM claim WHERE claim_no = ?", claimNo))
                .containsEntry("claim_type", "CLAIM_TYPE.UNREQUESTED_RETURN").containsEntry("requester_type", "CLAIM_REQUESTER_TYPE.SYSTEM");
        assertThat(jdbc.queryForObject("SELECT ci.status FROM claim_item ci JOIN claim c USING (claim_id) WHERE c.claim_no = ?", String.class, claimNo))
                .isEqualTo("CLAIM_ITEM_STATUS.ARRIVED");
        returns.inspect(wh, claimNo, 1, "RESELLABLE", null, null, null);
        returns.judge(cs, claimNo, 1, "APPROVE", null, null);
        var result = returns.process(cs, claimNo);
        assertThat(result.refundResult()).as(result.message()).isEqualTo("DONE");
        assertThat(result.refundAmount()).isEqualTo(29000);   // 반품 배송비 차감 없음
        assertThat(itemStatuses(no)).containsExactly("ORDER_ITEM_STATUS.RETURNED");

        // 오배송 신청은 회수 구분 = 오배송 회수
        String no2 = pickedUp(1);
        assertThat(shipping.deliver(wh, List.of(deliveryNo(no2)), "DOOR", "완료").failed()).isEmpty();
        String form = "{\"type\":\"RETURN\",\"items\":[{\"seq\":1}],\"reasonCode\":\"WRONG_DELIVERY\",\"detail\":\"다른 색이 왔어요\",\"pickupPlace\":\"DOOR\"}";
        var req = lastMember.b().postFile("/api/orders/" + no2 + "/claims", "form", form, "photos", "evidence.jpg", JPEG);
        assertThat(req.statusCode()).as(req.body()).isEqualTo(200);
        assertThat(jdbc.queryForObject("""
                SELECT r.return_type FROM return_shipment r JOIN orders o USING (order_id) WHERE o.order_no = ?""", String.class, no2))
                .isEqualTo("RETURN_SHIPMENT_TYPE.MISDELIVERY_PICKUP");
    }
}
