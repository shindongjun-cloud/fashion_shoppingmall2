package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.customer.WithdrawalJobs;

/**
 * 탈퇴 보류 (C-51, 2026-12-06 사용자 결정 "보류로 시작"): 배송 중인 주문이 있으면 보류 → 정기 작업이 사유만 고침 →
 * 배송 완료·구매 확정 뒤 정기 작업이 유예(그때부터 7일)로 → 철회하면 정상 회원
 */
class WithdrawalHoldTest extends AdminOrderTestBase {

    @Autowired WithdrawalJobs jobs;

    String withdrawalStatus(long memberId) {
        return jdbc.queryForObject("SELECT status FROM member_withdrawal WHERE member_id = ? ORDER BY withdrawal_id DESC LIMIT 1", String.class, memberId);
    }

    @Test
    void 배송_중이면_보류로_시작하고_끝나면_유예로_넘어가요() throws Exception {
        String no = pickedUp(1);
        Member m = lastMember;

        var r = m.b().post("/api/me/withdrawal", "{\"reasonType\":\"LOW_USE\",\"reason\":\"\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        assertThat(r.body()).contains("\"status\":\"HOLD\"").contains("배송 중이거나 구매 확정 전인 주문 1건").contains("\"graceEndAt\":null");
        assertThat(m.b().get("/api/me/withdrawal").body()).contains("\"status\":\"HOLD\"");
        assertThat(jdbc.queryForObject("SELECT status FROM member WHERE member_id = ?", String.class, m.id())).isEqualTo("MEMBER_STATUS.WITHDRAW_REQUESTED");

        // 탈퇴 신청 중에는 새 주문 불가 (주문서에도 안내), 이미 한 주문은 그대로 진행
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":1}");
        assertThat(m.b().get("/api/checkout").body()).contains("탈퇴 신청 중에는 새 주문을 할 수 없어요");
        var blocked = m.b().post("/api/orders", "{\"requestKey\":\"" + java.util.UUID.randomUUID() + "\",\"addressSeq\":1,\"purchaseAgreed\":true,\"expectedAmount\":1}");
        assertThat(blocked.body()).contains("탈퇴 신청 중에는 새 주문을 할 수 없어요");

        // 아직 배송 중: 정기 작업이 넘기지 않아요
        jobs.runOnce();
        assertThat(withdrawalStatus(m.id())).isEqualTo("WITHDRAWAL_STATUS.HOLD");

        // 배송 완료만으로는 아직(반품할 수 있어요) → 구매 확정 뒤 유예
        assertThat(shipping.deliver(wh, List.of(deliveryNo(no)), "DOOR", "문 앞 배송").failed()).isEmpty();
        jobs.runOnce();
        assertThat(withdrawalStatus(m.id())).isEqualTo("WITHDRAWAL_STATUS.HOLD");
        assertThat(m.b().post("/api/orders/" + no + "/confirm", "{}").statusCode()).isEqualTo(200);
        jobs.runOnce();
        assertThat(withdrawalStatus(m.id())).isEqualTo("WITHDRAWAL_STATUS.GRACE");
        assertThat(jdbc.queryForObject("""
                SELECT grace_end_at BETWEEN NOW(3) + INTERVAL 7 DAY - INTERVAL 5 MINUTE AND NOW(3) + INTERVAL 7 DAY FROM member_withdrawal
                 WHERE member_id = ? AND status = 'WITHDRAWAL_STATUS.GRACE'""", Boolean.class, m.id())).isTrue();

        // 철회 → 정상 회원, 진행 중인 탈퇴 없음
        assertThat(m.b().post("/api/me/withdrawal/cancel", "{}").statusCode()).isEqualTo(204);
        assertThat(m.b().get("/api/me/withdrawal").statusCode()).isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT status FROM member WHERE member_id = ?", String.class, m.id())).isEqualTo("MEMBER_STATUS.ACTIVE");
    }

    @Test
    void 진행_중인_일이_없으면_바로_유예() throws Exception {
        Member m = member();
        var r = m.b().post("/api/me/withdrawal", "{\"reasonType\":\"ETC\",\"reason\":\"그냥요\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        assertThat(r.body()).contains("\"status\":\"GRACE\"").contains("\"holdReason\":null");
    }
}
