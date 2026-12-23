package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.benefit.AdminBenefitService;
import com.fashionshop.benefit.AdminBenefitService.PolicyForm;
import com.fashionshop.benefit.BenefitJobs;

/**
 * 혜택 시나리오 (축소 설계 07-benefit): 관리자 지급 → 쿠폰 발급 → 주문서에서 쿠폰·적립금 사용 → 결제(T2 관문) → 적립 예정 →
 * 일부 취소(포인트 몫 환원, 쿠폰 유지) → 나머지 취소(쿠폰 복원) / 결제 전 취소 환원 / 소멸 작업.
 * 상품 29,000원 × 2 = 58,000원(무료배송).
 */
class BenefitFlowTest extends AdminOrderTestBase {

    @Autowired AdminBenefitService benefits;
    @Autowired BenefitJobs jobs;
    @Autowired com.fashionshop.order.AdminReturnService returns;

    long balance(long memberId) {
        return jdbc.queryForObject("SELECT IFNULL(MAX(balance_point), 0) FROM member_point_balance WHERE member_id = ?", Long.class, memberId);
    }

    String couponStatus(long memberId) {
        return jdbc.queryForObject("SELECT status FROM coupon_issue WHERE member_id = ? ORDER BY coupon_issue_id DESC LIMIT 1", String.class, memberId);
    }

    /** 3,000원 보상 쿠폰 정책(발급 중)을 만들어 회원에게 1장. 돌려준 값 = 회원 쿠폰 번호 */
    long giveCoupon(long memberId) {
        return giveCompensation(memberId, "배송 지연 보상 3,000원", "AMOUNT", 3000, 30000, null);
    }

    /** 보상 쿠폰 정책을 새로 만들어(이전 보상 정책은 종료) 회원에게 1장. 받은 쿠폰은 정책이 끝나도 쓸 수 있어요 */
    long giveCompensation(long memberId, String name, String type, Integer value, long minOrder, String kind) {
        // 보상 쿠폰은 종류(주문·배송비)마다 발급 중 1개라 이전 시험이 남긴 같은 종류를 먼저 종료 (V31)
        for (String c : jdbc.queryForList("""
                SELECT coupon_policy_code FROM coupon_policy WHERE status = 'COUPON_POLICY_STATUS.ISSUING' AND coupon_purpose_type = 'COUPON_PURPOSE_TYPE.COMPENSATION'
                   AND coupon_kind_type = ?""", String.class, "COUPON_KIND_TYPE." + (kind == null ? "ORDER" : kind))) {
            benefits.setPolicyStatus(superA, c, "END");
        }
        String code = benefits.createPolicy(superA, new PolicyForm(name, "COMPENSATION", type, value, null, minOrder, false, 30,
                null, null, List.of(), null, kind));
        benefits.setPolicyStatus(superA, code, "START");
        var r = benefits.issue(cs, code, List.of(memberId), "배송 지연 보상");
        assertThat(r.issued()).isEqualTo(1);
        return jdbc.queryForObject("SELECT coupon_issue_id FROM coupon_issue WHERE member_id = ? ORDER BY coupon_issue_id DESC LIMIT 1", Long.class, memberId);
    }

    String orderWith(Member m, int qty, Long coupon, long point, long expected, boolean pay) throws Exception {
        return orderWith(m, qty, coupon, null, point, expected, pay);
    }

    String orderWith(Member m, int qty, Long coupon, Long shipCoupon, long point, long expected, boolean pay) throws Exception {
        if (qty > 0) m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":" + qty + "}");
        String checkout = m.b().get("/api/checkout").body();
        Matcher t = Pattern.compile("\"purchaseTerms\":\\{\"termsId\":(\\d+)").matcher(checkout);
        assertThat(t.find()).isTrue();
        var r = m.b().post("/api/orders", "{\"requestKey\":\"" + UUID.randomUUID() + "\",\"addressSeq\":1,\"purchaseTermsId\":" + t.group(1)
                + ",\"purchaseAgreed\":true,\"expectedAmount\":" + expected + ",\"couponIssueId\":" + coupon + ",\"shippingCouponIssueId\":" + shipCoupon
                + ",\"pointUse\":" + point + "}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        String orderNo = field(r.body(), "orderNo");
        if (!pay) return orderNo;
        var p = m.b().post("/api/orders/" + orderNo + "/payment", "{\"method\":\"CARD\",\"termsAgreed\":true}");
        assertThat(p.statusCode()).as(p.body()).isEqualTo(200);
        String ok = m.b().post("/api/payments/confirm", "{\"paymentKey\":\"pk-" + UUID.randomUUID() + "\",\"orderId\":\"" + field(p.body(), "pgOrderNo")
                + "\",\"amount\":" + expected + "}").body();
        assertThat(ok).contains("\"result\":\"PAID\"");
        return orderNo;
    }

    @Test
    void 쿠폰_적립금_주문_결제_일부취소_전체취소() throws Exception {
        Member m = member();
        benefits.grant(cs, m.id(), 5000, "COMPENSATION", "배송 지연 보상");
        assertThat(balance(m.id())).isEqualTo(5000);
        long coupon = giveCoupon(m.id());

        // 주문서: 쿠폰 할인 3,000원, 적립금 최대 5,000P
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":2}");
        String checkout = m.b().get("/api/checkout").body();
        assertThat(checkout).contains("\"couponIssueId\":" + coupon).contains("\"discount\":3000").contains("\"pointBalance\":5000");

        // 단위가 틀리면 거절
        var bad = m.b().post("/api/orders", "{\"requestKey\":\"" + UUID.randomUUID() + "\",\"addressSeq\":1,\"purchaseTermsId\":"
                + field(checkout, "termsId") + ",\"purchaseAgreed\":true,\"expectedAmount\":52995,\"pointUse\":5}");
        assertThat(bad.body()).contains("10P 단위");

        // 58,000 − 쿠폰 3,000 − 적립금 2,000 = 53,000원
        String no = orderWith(m, 0, coupon, 2000, 53000, true);
        assertThat(jdbc.queryForMap("SELECT coupon_discount_amount c, point_used_amount p, final_payment_amount f FROM orders WHERE order_no = ?", no))
                .containsEntry("c", 3000L).containsEntry("p", 2000L).containsEntry("f", 53000L);
        // 물건마다 나눈 몫: 쿠폰 1,500 + 1,500, 적립금 1,000 + 1,000 → 실결제 26,500씩
        assertThat(jdbc.queryForList("SELECT payment_amount FROM order_item oi JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY order_item_seq",
                Long.class, no)).containsExactly(26500L, 26500L);
        assertThat(balance(m.id())).isEqualTo(3000);
        assertThat(couponStatus(m.id())).isEqualTo("COUPON_ISSUE_STATUS.USED");
        // 구매 적립 예정: 26,500 × 1% = 265P × 2
        assertThat(jdbc.queryForList("SELECT earn_amount FROM point_earning WHERE order_id = ? AND earn_type = 'POINT_EARN_TYPE.PURCHASE'", Long.class, orderIdOf(no)))
                .containsExactly(265L, 265L);
        assertThat(jdbc.queryForObject("SELECT pending_point FROM member_point_balance WHERE member_id = ?", Long.class, m.id())).isEqualTo(530);

        // 1개 취소: 남는 29,000원이 쿠폰 최소 30,000원 미달 → 남는 물건 쿠폰 몫 1,500원을 빼고 25,000원 환불, 쿠폰은 돌려줘요(반품과 같게)
        var q1 = m.b().post("/api/orders/" + no + "/cancel/quote", "{\"seqs\":[1]}");
        assertThat(q1.body()).as(q1.body()).contains("\"type\":\"COUPON_DEDUCT\"").contains("\"amount\":-1500").contains("\"total\":25000");
        var c1 = m.b().post("/api/orders/" + no + "/cancel", "{\"seqs\":[1],\"reason\":\"하나만 살게요\"}");
        assertThat(c1.statusCode()).as(c1.body()).isEqualTo(200);
        assertThat(c1.body()).contains("\"amount\":25000");
        assertThat(jdbc.queryForObject("SELECT cancelable_amount FROM payment p JOIN orders o USING (order_id) WHERE o.order_no = ?", Long.class, no)).isEqualTo(28000);
        assertThat(balance(m.id())).isEqualTo(4000);
        assertThat(couponStatus(m.id())).isEqualTo("COUPON_ISSUE_STATUS.AVAILABLE");
        assertThat(jdbc.queryForMap("SELECT clawback_amount c, restore_reason_type r FROM order_coupon_use WHERE order_id = ?", orderIdOf(no)))
                .containsEntry("c", 1500L).containsEntry("r", "COUPON_RESTORE_REASON_TYPE.PARTIAL_RETURN_UNMET");
        assertThat(jdbc.queryForObject("SELECT pending_point FROM member_point_balance WHERE member_id = ?", Long.class, m.id())).isEqualTo(265);

        // 나머지 취소: 26,500 + 앞서 뺀 1,500원 반환 = 28,000원(남은 결제 전부), 적립금 전부 돌아오고 쿠폰은 그대로 사용 가능
        var c2 = m.b().post("/api/orders/" + no + "/cancel", "{\"seqs\":[2],\"reason\":\"다 취소\"}");
        assertThat(c2.statusCode()).as(c2.body()).isEqualTo(200);
        assertThat(c2.body()).contains("\"amount\":28000");
        assertThat(jdbc.queryForObject("SELECT clawback_returned_amount FROM order_coupon_use WHERE order_id = ?", Long.class, orderIdOf(no))).isEqualTo(1500);
        assertThat(balance(m.id())).isEqualTo(5000);
        assertThat(couponStatus(m.id())).isEqualTo("COUPON_ISSUE_STATUS.AVAILABLE");
        // 원장 합 = 잔고
        assertThat(jdbc.queryForObject("SELECT SUM(change_point) FROM point_ledger WHERE member_id = ?", Long.class, m.id())).isEqualTo(5000);
    }

    @Autowired com.fashionshop.master.MasterDataService master;

    @Test
    void 적립금은_한_주문에_쿠폰_뺀_상품_금액의_30퍼센트까지() throws Exception {
        Member m = member();
        benefits.grant(cs, m.id(), 20000, "COMPENSATION", "보상");
        long coupon = giveCoupon(m.id());

        // 58,000원: 주문서 상한 = 58,000 × 30% = 17,400P (보유 20,000P보다 작아요)
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":2}");
        String checkout = m.b().get("/api/checkout").body();
        assertThat(checkout).contains("\"pointMax\":17400").contains("\"pointRate\":30");

        // 쿠폰 3,000원을 쓰면 (58,000 − 3,000) × 30% = 16,500P까지. 10P만 넘어도 거절
        var over = m.b().post("/api/orders", "{\"requestKey\":\"" + UUID.randomUUID() + "\",\"addressSeq\":1,\"purchaseTermsId\":"
                + field(checkout, "termsId") + ",\"purchaseAgreed\":true,\"expectedAmount\":38490,\"couponIssueId\":" + coupon + ",\"pointUse\":16510}");
        assertThat(over.statusCode()).isNotEqualTo(200);
        assertThat(over.body()).contains("30%").contains("16,500P");
        // 딱 상한이면 통과: 58,000 − 3,000 − 16,500 = 38,500원
        String no = orderWith(m, 0, coupon, 16500, 38500, false);
        assertThat(jdbc.queryForObject("SELECT point_used_amount FROM orders WHERE order_no = ?", Long.class, no)).isEqualTo(16500L);
        assertThat(m.b().post("/api/orders/" + no + "/abandon", "{}").statusCode()).isEqualTo(200);

        // 기준 정보 화면: 1~100만 받아요
        var form = (java.util.function.Function<String, com.fashionshop.master.MasterDataService.CodeForm>) v ->
                new com.fashionshop.master.MasterDataService.CodeForm("USE_MAX_RATE", "주문당 사용 비율 상한(%)", null, null, 10, v, "시험");
        assertThatThrownBy(() -> master.saveCode(superA, "POINT_SETTING", form.apply("101"))).hasMessageContaining("1~100");
        assertThatThrownBy(() -> master.saveCode(superA, "POINT_SETTING", form.apply("0"))).hasMessageContaining("1~100");
        try {
            // 100%로 바꾸면 예전 규칙(상품 − 100원)만 남아요 → 보유 20,000P 전부
            master.saveCode(superA, "POINT_SETTING", form.apply("100"));
            assertThat(m.b().get("/api/checkout").body()).contains("\"pointMax\":20000").contains("\"pointRate\":100");
        } finally {
            master.saveCode(superA, "POINT_SETTING", form.apply("30"));
        }
    }

    @Test
    void 결제_전_취소_환원과_소멸() throws Exception {
        Member m = member();
        benefits.grant(cs, m.id(), 2000, "ADMIN", "이벤트 당첨");
        // 29,000 + 배송비 3,000 − 적립금 1,500 = 30,500
        String no = orderWith(m, 1, null, 1500, 30500, false);
        assertThat(balance(m.id())).isEqualTo(500);
        assertThat(m.b().post("/api/orders/" + no + "/abandon", "{}").statusCode()).isEqualTo(200);
        assertThat(balance(m.id())).isEqualTo(2000);

        // 관리자 차감 → 잔고 1,000. 1,000P 미만이면 주문서에서 못 써요
        benefits.deduct(cs, m.id(), 1500, "잘못 지급");
        assertThat(balance(m.id())).isEqualTo(500);
        assertThatThrownBy(() -> benefits.deduct(cs, m.id(), 1000, "또")).hasMessageContaining("500P");

        // 유효기간이 지나면 정기 작업이 소멸
        jdbc.update("UPDATE point_earning SET expires_at = TIMESTAMP(CURDATE() - INTERVAL 1 DAY, '23:59:59') WHERE member_id = ?", m.id());
        jobs.runOnce();
        assertThat(balance(m.id())).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM point_earning WHERE member_id = ?", String.class, m.id())).isEqualTo("POINT_EARNING_STATUS.EXPIRED");

        // 권한: 물류센터는 지급 못 해요
        assertThatThrownBy(() -> benefits.grant(wh, m.id(), 100, "ADMIN", "x")).hasMessageContaining("고객센터");
    }

    @Test
    void 결제창을_닫고_다시_주문해도_같은_쿠폰과_적립금을_써요() throws Exception {
        Member m = member();
        benefits.grant(cs, m.id(), 3000, "ADMIN", "시험");
        long coupon = giveCoupon(m.id());
        // 2개 58,000 − 3,000 − 1,000 = 54,000 (결제하지 않음)
        String first = orderWith(m, 2, coupon, 1000, 54000, false);
        assertThat(couponStatus(m.id())).isEqualTo("COUPON_ISSUE_STATUS.RESERVED");
        // 주문서에는 잡혀 있는 쿠폰·적립금도 보여요
        String checkout = m.b().get("/api/checkout").body();
        assertThat(checkout).contains("\"couponIssueId\":" + coupon).contains("\"pointBalance\":3000");
        // 같은 쿠폰·적립금으로 다시 주문 → 이전 주문은 "새 주문으로 대체"
        String second = orderWith(m, 0, coupon, 1000, 54000, true);
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_no = ?", String.class, first)).isEqualTo("ORDER_STATUS.CANCELED");
        assertThat(jdbc.queryForObject("SELECT replaced_by_order_id FROM orders WHERE order_no = ?", Long.class, first)).isEqualTo(orderIdOf(second));
        assertThat(couponStatus(m.id())).isEqualTo("COUPON_ISSUE_STATUS.USED");
        assertThat(balance(m.id())).isEqualTo(2000);
    }

    /** 쿠폰 주문을 결제 → 출고 → 배송 완료까지 */
    String deliveredWithCoupon(Member m, Long coupon, long expected) throws Exception {
        return delivered(m, coupon, 0, expected);
    }

    String delivered(Member m, Long coupon, long point, long expected) throws Exception {
        String no = orderWith(m, 2, coupon, point, expected, true);
        assertThat(adminOrders.instruct(wh, List.of(no)).failed()).isEmpty();
        String s = (String) shipments(no).getFirst().get("shipment_no");
        pickAndPack(s, 2);
        shipping.registerTracking(wh, s, trackingNo());
        assertThat(shipping.pickUp(wh, List.of(s)).failed()).isEmpty();
        assertThat(shipping.deliver(wh, List.of(deliveryNo(no)), "DOOR", "택배사 완료 확인").failed()).isEmpty();
        return no;
    }

    /** 고객 반품 신청(사진 없음) → 회수 → 검수 → 승인 → 환불. 돌려준 값 = 환불 금액 */
    long returnItem(Member m, String no, int seq, String reason) throws Exception {
        var q = m.b().post("/api/orders/" + no + "/claims/quote", "{\"type\":\"RETURN\",\"items\":[{\"seq\":" + seq + "}],\"reasonCode\":\"" + reason + "\"}");
        assertThat(q.statusCode()).as(q.body()).isEqualTo(200);
        String form = "{\"type\":\"RETURN\",\"items\":[{\"seq\":" + seq + "}],\"reasonCode\":\"" + reason + "\",\"detail\":\"" + (reason.equals("DEFECT") ? "실밥이 풀려 있어요" : "") + "\",\"pickupPlace\":\"DOOR\"}";
        boolean seller = reason.equals("DEFECT");
        var r = seller ? m.b().postFile("/api/orders/" + no + "/claims", "form", form, "photos", "evidence.jpg", JPEG)
                : m.b().postFile("/api/orders/" + no + "/claims", "form", form, "photos", "", new byte[0]);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        String claimNo = field(r.body(), "claimNo");
        assertThat(field(r.body(), "quotedRefund")).isEqualTo(field(q.body(), "total"));
        returns.registerPickup(cs, claimNo, trackingNo());
        returns.pickedUp(wh, claimNo);
        returns.arrive(wh, claimNo);
        if (seller) returns.inspect(wh, claimNo, 1, "SELLER_DEFECT", "앞면 실밥 풀림", JPEG, "inspect.jpg");
        else returns.inspect(wh, claimNo, 1, "RESELLABLE", null, null, null);
        returns.judge(cs, claimNo, 1, "APPROVE", null, null);
        var result = returns.process(cs, claimNo);
        assertThat(result.refundResult()).as(result.message()).isEqualTo("DONE");
        return result.refundAmount();
    }

    Map<String, Object> couponUse(String no) {
        return jdbc.queryForMap("SELECT u.* FROM order_coupon_use u JOIN orders o USING (order_id) WHERE o.order_no = ?", no);
    }

    List<String> refundTypes(String no) {
        return jdbc.queryForList("""
                SELECT ri.refund_item_type FROM refund_item ri JOIN refund r USING (refund_id) JOIN orders o ON o.order_id = r.order_id
                 WHERE o.order_no = ? ORDER BY ri.refund_id, ri.refund_item_seq""", String.class, no);
    }

    @Test
    void 고객_사유_부분_반품으로_쿠폰_조건이_깨지면_남은_몫을_빼고_쿠폰을_돌려줘요() throws Exception {
        Member m = member();
        long coupon = giveCoupon(m.id());   // 3,000원, 30,000원 이상
        // 58,000 − 3,000 = 55,000원 (물건마다 27,500)
        String no = deliveredWithCoupon(m, coupon, 55000);

        // 1번 반품(단순 변심): 남는 29,000원 < 30,000원 → 남은 물건 쿠폰 몫 1,500원 차감 + 쿠폰 복원
        // 27,500 − 쿠폰 1,500 − 반품 배송비 3,000 − 처음 배송비 3,000(무료배송 조건 미달) = 20,000
        assertThat(returnItem(m, no, 1, "CHANGE_MIND")).isEqualTo(20000);
        assertThat(refundTypes(no)).contains("REFUND_ITEM_TYPE.COUPON_DEDUCT");
        assertThat(couponUse(no)).containsEntry("status", "COUPON_USE_STATUS.RESTORED")
                .containsEntry("restore_reason_type", "COUPON_RESTORE_REASON_TYPE.PARTIAL_RETURN_UNMET")
                .containsEntry("clawback_amount", 1500L).containsEntry("clawback_returned_amount", 0L);
        assertThat(couponStatus(m.id())).isEqualTo("COUPON_ISSUE_STATUS.AVAILABLE");

        // 2번도 반품: 차감했던 1,500원을 돌려줘요 (BN-60). 27,500 + 1,500 − 반품 배송비 3,000 = 26,000
        assertThat(returnItem(m, no, 2, "CHANGE_MIND")).isEqualTo(26000);
        assertThat(couponUse(no)).containsEntry("clawback_returned_amount", 1500L);
        // 돌려준 합 = 결제 55,000 − 배송비 차감 9,000 (쿠폰 몫은 결국 다 돌려줬어요)
        assertThat(jdbc.queryForObject("SELECT cancelable_amount FROM payment p JOIN orders o USING (order_id) WHERE o.order_no = ?", Long.class, no))
                .isEqualTo(55000 - 20000 - 26000);
    }

    @Test
    void 판매자_사유_부분_반품은_쿠폰을_빼지도_돌려주지도_않아요() throws Exception {
        Member m = member();
        long coupon = giveCoupon(m.id());
        String no = deliveredWithCoupon(m, coupon, 55000);
        var q = m.b().post("/api/orders/" + no + "/claims/quote", "{\"type\":\"RETURN\",\"items\":[{\"seq\":1}],\"reasonCode\":\"DEFECT\"}");
        assertThat(q.statusCode()).as(q.body()).isEqualTo(200);
        assertThat(q.body()).doesNotContain("COUPON_DEDUCT");
        assertThat(field(q.body(), "total")).isEqualTo("27500");
        assertThat(couponUse(no)).containsEntry("status", "COUPON_USE_STATUS.USED");
    }

    @Test
    void 판매자_사유_반품의_적립금은_30일_늘린_사용_환원_건으로_돌려줘요() throws Exception {
        Member m = member();
        benefits.grant(cs, m.id(), 5000, "COMPENSATION", "배송 지연 보상");
        java.time.LocalDate grantExp = jdbc.queryForObject("SELECT DATE(expires_at) FROM point_earning WHERE member_id = ?", java.time.LocalDate.class, m.id());
        // 58,000 − 적립금 2,000 = 56,000 (물건마다 1,000P)
        String no = delivered(m, null, 2000, 56000);
        assertThat(balance(m.id())).isEqualTo(3000);

        // 불량 반품: 28,000원 전액, 적립금 1,000P는 새 "사용 환원" 건으로 (만료 = 원래 만료 + 30일)
        assertThat(returnItem(m, no, 1, "DEFECT")).isEqualTo(28000);
        assertThat(balance(m.id())).isEqualTo(4000);
        var restored = jdbc.queryForMap("""
                SELECT earn_amount, remaining_amount, status, DATE(expires_at) AS exp, TIME(expires_at) AS t, source_ledger_id
                  FROM point_earning WHERE member_id = ? AND earn_type = 'POINT_EARN_TYPE.USAGE_RESTORE'""", m.id());
        assertThat(restored).containsEntry("earn_amount", 1000L).containsEntry("remaining_amount", 1000L)
                .containsEntry("status", "POINT_EARNING_STATUS.CONFIRMED");
        assertThat(restored.get("exp").toString()).isEqualTo(grantExp.plusDays(30).toString());
        assertThat(restored.get("t").toString()).isEqualTo("23:59:59");
        assertThat(restored.get("source_ledger_id")).isNotNull();
        // 원래 지급 건은 그대로 (남은 3,000P), 원장 합 = 잔고
        assertThat(jdbc.queryForObject("SELECT remaining_amount FROM point_earning WHERE member_id = ? AND earn_type = 'POINT_EARN_TYPE.COMPENSATION'",
                Long.class, m.id())).isEqualTo(3000);
        assertThat(jdbc.queryForObject("SELECT SUM(change_point) FROM point_ledger WHERE member_id = ?", Long.class, m.id())).isEqualTo(4000);

        // 고객 사유 반품은 원래 건으로 (연장 없음)
        returnItem(m, no, 2, "CHANGE_MIND");
        assertThat(balance(m.id())).isEqualTo(5000);
        assertThat(jdbc.queryForObject("SELECT remaining_amount FROM point_earning WHERE member_id = ? AND earn_type = 'POINT_EARN_TYPE.COMPENSATION'",
                Long.class, m.id())).isEqualTo(4000);
    }

    @Test
    void 관리자_지급은_1회_50000P까지() throws Exception {
        Member m = member();
        benefits.grant(cs, m.id(), 50000, "ADMIN", "한도 시험");
        assertThat(balance(m.id())).isEqualTo(50000);
        assertThatThrownBy(() -> benefits.grant(cs, m.id(), 50001, "ADMIN", "한도 시험")).hasMessageContaining("1~50,000P");
    }

    @Test
    void 보상_쿠폰은_주문_배송비_종류마다_하나씩_함께_발급_중일_수_있어요() throws Exception {
        Member m = member();
        giveCompensation(m.id(), "보상 2,000원", "AMOUNT", 2000, 0, null);
        giveCompensation(m.id(), "무료배송 보상", "FREE_SHIPPING", null, 0, "SHIPPING");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(DISTINCT coupon_kind_type) FROM coupon_policy WHERE status = 'COUPON_POLICY_STATUS.ISSUING'
                   AND coupon_purpose_type = 'COUPON_PURPOSE_TYPE.COMPENSATION'""", Long.class)).isEqualTo(2);
        // 같은 종류(주문) 보상을 하나 더 발급 시작하면 거절
        String code = benefits.createPolicy(superA, new PolicyForm("보상 1,000원", "COMPENSATION", "AMOUNT", 1000, null, 0, false, 30,
                null, null, List.of(), null, null));
        assertThatThrownBy(() -> benefits.setPolicyStatus(superA, code, "START")).hasMessageContaining("보상은 주문·배송비 종류마다 1개");
    }

    @Test
    void 배송비_쿠폰은_주문_쿠폰과_함께_쓰고_전체_취소하면_둘_다_돌아와요() throws Exception {
        Member m = member();
        long orderCoupon = giveCompensation(m.id(), "보상 3,000원", "AMOUNT", 3000, 0, null);
        long shipCoupon = giveCompensation(m.id(), "무료배송 보상", "FREE_SHIPPING", null, 0, "SHIPPING");

        // 2개(58,000원)면 이미 무료배송이라 배송비 쿠폰을 못 써요
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":2}");
        String two = m.b().get("/api/checkout").body();
        assertThat(two).contains("\"shippingCoupons\":[{\"couponIssueId\":" + shipCoupon).contains("이미 무료배송이에요");
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":-1}");
        String cartQty = jdbc.queryForObject("SELECT CAST(SUM(cart_quantity) AS CHAR) FROM cart_item WHERE member_id = ?", String.class, m.id());
        if (!"1".equals(cartQty)) {
            jdbc.update("UPDATE cart_item SET cart_quantity = 1 WHERE member_id = ?", m.id());
        }

        // 1개: 29,000 − 주문 쿠폰 3,000 + 배송비 3,000 − 배송비 쿠폰 3,000 = 26,000
        String one = m.b().get("/api/checkout").body();
        assertThat(one).contains("\"discount\":3000");
        // 자리를 바꿔 넣으면 거절
        var swapped = m.b().post("/api/orders", "{\"requestKey\":\"" + UUID.randomUUID() + "\",\"addressSeq\":1,\"purchaseTermsId\":" + field(one, "termsId")
                + ",\"purchaseAgreed\":true,\"expectedAmount\":26000,\"couponIssueId\":" + shipCoupon + ",\"pointUse\":0}");
        assertThat(swapped.body()).contains("배송비 쿠폰을 골랐어요");

        String no = orderWith(m, 0, orderCoupon, shipCoupon, 0, 26000, true);
        assertThat(jdbc.queryForMap("SELECT coupon_discount_amount c, shipping_discount_amount s, final_payment_amount f FROM orders WHERE order_no = ?", no))
                .containsEntry("c", 3000L).containsEntry("s", 3000L).containsEntry("f", 26000L);
        assertThat(jdbc.queryForList("SELECT CONCAT(u.coupon_kind_type, ':', u.status) FROM order_coupon_use u JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY u.coupon_use_seq",
                String.class, no)).containsExactly("COUPON_KIND_TYPE.ORDER:COUPON_USE_STATUS.USED", "COUPON_KIND_TYPE.SHIPPING:COUPON_USE_STATUS.USED");
        assertThat(m.b().get("/api/orders/" + no).body()).contains("\"shippingDiscount\":3000");

        // 전체 취소 → 26,000원 환불, 쿠폰 둘 다 사용 가능
        var c = m.b().post("/api/orders/" + no + "/cancel", "{\"seqs\":[1],\"reason\":\"마음이 바뀌었어요\"}");
        assertThat(c.statusCode()).as(c.body()).isEqualTo(200);
        assertThat(jdbc.queryForList("SELECT status FROM coupon_issue WHERE coupon_issue_id IN (?, ?)", String.class, orderCoupon, shipCoupon))
                .containsOnly("COUPON_ISSUE_STATUS.AVAILABLE");
        assertThat(jdbc.queryForObject("SELECT p.status FROM payment p JOIN orders o USING (order_id) WHERE o.order_no = ?", String.class, no))
                .isEqualTo("PAYMENT_STATUS.CANCELED");
    }

    /** 가입 쿠폰 (2026-12-17 사용자 결정: 조건 없이 5,000원, 30일): 발급 중이면 가입하자마자 1장, 조건 없이 사용 가능 */
    @Test
    void 가입하면_가입_쿠폰을_바로_받아요() throws Exception {
        for (String c : jdbc.queryForList("""
                SELECT coupon_policy_code FROM coupon_policy WHERE status = 'COUPON_POLICY_STATUS.ISSUING' AND coupon_purpose_type = 'COUPON_PURPOSE_TYPE.SIGNUP'""", String.class)) {
            benefits.setPolicyStatus(superA, c, "END");
        }
        // 발급 중인 가입 쿠폰이 없으면 아무것도 안 줘요
        Member before = member();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM coupon_issue WHERE member_id = ?", Long.class, before.id())).isZero();

        String code = benefits.createPolicy(superA, new PolicyForm("가입 축하 5,000원 쿠폰", "SIGNUP", "AMOUNT", 5000, null, 0, false, 30,
                null, null, List.of(), null, "ORDER", true));
        benefits.setPolicyStatus(superA, code, "START");
        try {
            Member m = member();
            var row = jdbc.queryForMap("""
                    SELECT ci.coupon_purpose_type, ci.issue_channel_type, ci.status, DATEDIFF(ci.expires_at, ci.valid_from) AS days
                      FROM coupon_issue ci WHERE ci.member_id = ?""", m.id());
            assertThat(row.get("coupon_purpose_type")).isEqualTo("COUPON_PURPOSE_TYPE.SIGNUP");
            assertThat(row.get("issue_channel_type")).isEqualTo("ISSUE_CHANNEL_TYPE.AUTO");
            assertThat(row.get("status")).isEqualTo("COUPON_ISSUE_STATUS.AVAILABLE");
            assertThat(((Number) row.get("days")).intValue()).isEqualTo(30);
            var mine = m.b().get("/api/me/benefits").body();
            assertThat(mine).contains("가입 축하 5,000원 쿠폰").contains("\"status\":\"AVAILABLE\"");
            // 같은 회원에게 다시 주려고 해도 평생 1장 (관리자 발급도 "이미 받음")
            assertThat(benefits.issue(cs, code, List.of(m.id()), "다시").skipped()).singleElement().asString().contains("이미 받음");
        } finally {
            benefits.setPolicyStatus(superA, code, "END");   // 다른 시험의 가입에 영향 없게
        }
    }
}
