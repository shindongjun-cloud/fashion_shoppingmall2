package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.review.ReviewService;

/**
 * 리뷰 시나리오 (축소 설계 11-review): 배송 완료 → 사진 리뷰(적립 예정 500P) → 구매 확정(구매 290P + 리뷰 500P 확정) →
 * 상품 화면 공개 → 관리자 답변 → 광고 숨김(적립 회수) → 숨김 해제(다시 주지 않음) → 작성자 삭제.
 */
class ReviewFlowTest extends AdminOrderTestBase {

    @Autowired ReviewService reviews;
    @Autowired com.fashionshop.order.AdminReturnService returns;

    long balance(long memberId) {
        return jdbc.queryForObject("SELECT IFNULL(MAX(balance_point), 0) FROM member_point_balance WHERE member_id = ?", Long.class, memberId);
    }

    String productCode() {
        return jdbc.queryForObject("SELECT p.product_code FROM sku k JOIN product p USING (product_id) WHERE k.sku_code = ?", String.class, sku);
    }

    @Test
    void 사진_리뷰_적립_확정_숨김_회수_해제_삭제() throws Exception {
        String no = pickedUp(1);
        Member m = lastMember;
        String code = productCode();
        String form = "{\"orderNo\":\"" + no + "\",\"productCode\":\"" + code + "\",\"rating\":5,\"sizeFeel\":\"TRUE_TO_SIZE\",\"content\":\"핏이 예쁘고 두께도 적당해요\"}";

        // 배송 중에는 아직 못 써요
        assertThat(m.b().get("/api/me/reviews/writable").body()).isEqualTo("[]");
        assertThat(m.b().postFile("/api/me/reviews", "form", form, "photos", "a.jpg", JPEG).body()).contains("배송 완료된 뒤에");

        assertThat(shipping.deliver(wh, List.of(deliveryNo(no)), "DOOR", "문 앞 배송").failed()).isEmpty();
        assertThat(m.b().get("/api/me/reviews/writable").body()).contains(no);

        // 10자 미만은 거절
        var shortOne = m.b().postFile("/api/me/reviews", "form", form.replace("핏이 예쁘고 두께도 적당해요", "좋아요"), "photos", "a.jpg", JPEG);
        assertThat(shortOne.body()).contains("10자 이상");

        var w = m.b().postFile("/api/me/reviews", "form", form, "photos", "a.jpg", JPEG);
        assertThat(w.statusCode()).as(w.body()).isEqualTo(200);
        long reviewId = Long.parseLong(field(w.body(), "reviewId"));
        assertThat(jdbc.queryForMap("SELECT earn_amount, status FROM point_earning WHERE review_id = ?", reviewId))
                .containsEntry("earn_amount", 500L).containsEntry("status", "POINT_EARNING_STATUS.PENDING");
        // 같은 주문·상품 두 번째 리뷰는 안 돼요
        assertThat(m.b().postFile("/api/me/reviews", "form", form, "photos", "b.jpg", JPEG).body()).contains("이미 리뷰를");

        // 구매 확정 → 구매 290P + 리뷰 500P (T3, V29)
        assertThat(m.b().post("/api/orders/" + no + "/confirm", "{}").statusCode()).isEqualTo(200);
        assertThat(balance(m.id())).isEqualTo(790);

        // 상품 화면 (로그인 없이)
        String pub = new TestBrowser(port).get("/api/products/" + code + "/reviews").body();
        assertThat(pub).contains("\"count\":1").contains("\"average\":5.0").contains("핏이 예쁘고").contains("/api/reviews/images/");
        String img = pub.replaceAll(".*\"(/api/reviews/images/[^\"]+)\".*", "$1");
        assertThat(new TestBrowser(port).get(img).statusCode()).isEqualTo(200);

        // 관리자 답변
        reviews.reply(cs, reviewId, "예쁘게 입어 주셔서 감사해요");
        reviews.reply(cs, reviewId, "예쁘게 입어 주셔서 감사해요!");   // 고쳐도 알림은 한 번만
        assertThat(new TestBrowser(port).get("/api/products/" + code + "/reviews").body()).contains("감사해요");

        // 광고 숨김 → 확정된 500P 회수, 상품 화면에서 사라짐
        reviews.hide(cs, reviewId, "AD");
        assertThat(jdbc.queryForList("""
                SELECT CONCAT(template_code, '|', COALESCE(related_target_text, '')) FROM member_notification
                 WHERE customer_id = ? AND template_code IN ('REVIEW_REPLIED', 'REVIEW_HIDDEN') ORDER BY member_notification_id""", String.class, m.id()))
                .containsExactly("REVIEW_REPLIED|", "REVIEW_HIDDEN|광고");
        assertThat(balance(m.id())).isEqualTo(290);
        assertThat(jdbc.queryForObject("SELECT status FROM point_earning WHERE review_id = ?", String.class, reviewId)).isEqualTo("POINT_EARNING_STATUS.CLAWED_BACK");
        assertThat(new TestBrowser(port).get("/api/products/" + code + "/reviews").body()).contains("\"count\":0");

        // 이의 제기로 숨김 해제 → 다시 보이지만 적립은 다시 주지 않아요
        reviews.unhide(cs, reviewId);
        assertThat(new TestBrowser(port).get("/api/products/" + code + "/reviews").body()).contains("\"count\":1");
        assertThat(balance(m.id())).isEqualTo(290);

        // 권한: 물류센터는 숨김 못 해요
        assertThatThrownBy(() -> reviews.hide(wh, reviewId, "ABUSE")).hasMessageContaining("리뷰 관리는");

        // 작성자 삭제 → 내용·사진 삭제
        assertThat(m.b().post("/api/me/reviews/" + reviewId + "/delete", "{}").statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForMap("SELECT status, review_content FROM review WHERE review_id = ?", reviewId))
                .containsEntry("status", "REVIEW_STATUS.DELETED").containsEntry("review_content", null);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_image WHERE review_id = ?", Long.class, reviewId)).isZero();
        assertThat(new TestBrowser(port).get(img).statusCode()).isNotEqualTo(200);
    }

    @Test
    void 대표_줄을_반품하면_같은_상품의_남은_줄로_리뷰와_적립이_옮겨가요() throws Exception {
        String no = pickedUp(2);
        Member m = lastMember;
        String code = productCode();
        assertThat(shipping.deliver(wh, List.of(deliveryNo(no)), "DOOR", "문 앞 배송").failed()).isEmpty();
        String form = "{\"orderNo\":\"" + no + "\",\"productCode\":\"" + code + "\",\"rating\":4,\"sizeFeel\":\"SMALL\",\"content\":\"생각보다 작게 나와서 한 치수 크게\"}";
        var w = m.b().postFile("/api/me/reviews", "form", form, "photos", "", new byte[0]);
        assertThat(w.statusCode()).as(w.body()).isEqualTo(200);
        long reviewId = Long.parseLong(field(w.body(), "reviewId"));
        assertThat(jdbc.queryForObject("SELECT order_item_seq FROM review WHERE review_id = ?", Integer.class, reviewId)).isEqualTo(1);

        // 1번 줄(대표 줄) 반품 → 리뷰·적립 예정이 2번 줄로
        String claimForm = "{\"type\":\"RETURN\",\"items\":[{\"seq\":1}],\"reasonCode\":\"CHANGE_MIND\",\"detail\":\"\",\"pickupPlace\":\"DOOR\"}";
        var c = m.b().postFile("/api/orders/" + no + "/claims", "form", claimForm, "photos", "", new byte[0]);
        assertThat(c.statusCode()).as(c.body()).isEqualTo(200);
        String claimNo = field(c.body(), "claimNo");
        returns.registerPickup(cs, claimNo, trackingNo());
        returns.pickedUp(wh, claimNo);
        returns.arrive(wh, claimNo);
        returns.inspect(wh, claimNo, 1, "RESELLABLE", null, null, null);
        returns.judge(cs, claimNo, 1, "APPROVE", null, null);
        assertThat(returns.process(cs, claimNo).refundResult()).isEqualTo("DONE");

        assertThat(jdbc.queryForMap("SELECT order_item_seq, status FROM review WHERE review_id = ?", reviewId))
                .containsEntry("order_item_seq", 2L).containsEntry("status", "REVIEW_STATUS.POSTED");
        assertThat(jdbc.queryForMap("SELECT order_item_seq, status FROM point_earning WHERE review_id = ?", reviewId))
                .containsEntry("order_item_seq", 2L).containsEntry("status", "POINT_EARNING_STATUS.PENDING");

        // 남은 줄 구매 확정 → 구매 290P + 리뷰 100P
        assertThat(m.b().post("/api/orders/" + no + "/confirm", "{}").statusCode()).isEqualTo(200);
        assertThat(balance(m.id())).isEqualTo(390);
    }

    @Test
    void 탈퇴하면_리뷰는_삭제되고_적립금은_회수_없이_탈퇴_소멸() throws Exception {
        String no = pickedUp(1);
        Member m = lastMember;
        String code = productCode();
        assertThat(shipping.deliver(wh, List.of(deliveryNo(no)), "DOOR", "문 앞 배송").failed()).isEmpty();
        String form = "{\"orderNo\":\"" + no + "\",\"productCode\":\"" + code + "\",\"rating\":5,\"sizeFeel\":\"TRUE_TO_SIZE\",\"content\":\"두께감 좋고 세탁해도 멀쩡해요\"}";
        long reviewId = Long.parseLong(field(m.b().postFile("/api/me/reviews", "form", form, "photos", "a.jpg", JPEG).body(), "reviewId"));
        assertThat(m.b().post("/api/orders/" + no + "/confirm", "{}").statusCode()).isEqualTo(200);
        assertThat(balance(m.id())).isEqualTo(790);
        String img = jdbc.queryForObject("SELECT image_url FROM review_image WHERE review_id = ?", String.class, reviewId);
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":1}");

        long w = accounts.requestWithdrawal(m.id(), "LOW_USE", null);
        jdbc.update("UPDATE member_withdrawal SET grace_end_at = NOW(3) - INTERVAL 1 MINUTE WHERE withdrawal_id = ?", w);
        accounts.completeWithdrawal(w);

        assertThat(jdbc.queryForMap("SELECT status, private_reason_type, review_content FROM review WHERE review_id = ?", reviewId))
                .containsEntry("status", "REVIEW_STATUS.DELETED").containsEntry("private_reason_type", "REVIEW_PRIVATE_REASON_TYPE.WITHDRAW")
                .containsEntry("review_content", null);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_image WHERE review_id = ?", Long.class, reviewId)).isZero();
        assertThat(new TestBrowser(port).get(img).statusCode()).isNotEqualTo(200);
        // 리뷰 적립은 "회수"가 아니라 다른 적립과 함께 "탈퇴 소멸"
        assertThat(jdbc.queryForList("SELECT DISTINCT status FROM point_earning WHERE member_id = ?", String.class, m.id()))
                .containsExactly("POINT_EARNING_STATUS.VOIDED_WITHDRAW");
        assertThat(jdbc.queryForObject("SELECT -SUM(change_point) FROM point_ledger WHERE member_id = ? AND tx_type = 'POINT_TX_TYPE.WITHDRAW_VOID'", Long.class, m.id()))
                .isEqualTo(790);
        assertThat(jdbc.queryForMap("SELECT balance_point, status FROM member_point_balance WHERE member_id = ?", m.id()))
                .containsEntry("balance_point", 0L).containsEntry("status", "POINT_BALANCE_STATUS.WITHDRAWN");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cart_item WHERE member_id = ?", Long.class, m.id())).isZero();
    }
}
