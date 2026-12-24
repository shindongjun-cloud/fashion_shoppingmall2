package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.order.GuestOrderService;

/**
 * 비회원 주문: 주문서(브라우저 장바구니) → 주문(고객·비회원·개인정보·동의) → 결제(익명 고객 키) → 주문 조회(주문번호 + 조회 비밀번호)
 * → 조회 세션으로 상세·취소·반품, 조회 5번 실패 잠금(30분), 결제 없이 끝난 주문 + 1일 / 모든 물건 끝난 뒤 + 90일 개인정보 파기
 */
@org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
class GuestOrderTest extends AdminOrderTestBase {

    static final String LOOKUP_PW = "guestLook12";

    @Autowired GuestOrderService guests;

    /** 비회원 주문 1건: 돌려준 값 = [주문번호, 고객ID] + 결제 세션이 있는 브라우저 */
    record Guest(String orderNo, long guestId, TestBrowser b) {
    }

    String items(int qty) {
        return "[{\"skuCode\":\"" + sku + "\",\"quantity\":" + qty + ",\"selected\":true}]";
    }

    long[] terms(TestBrowser b, int qty) throws Exception {
        String body = b.post("/api/guest/checkout", "{\"items\":" + items(qty) + ",\"zipCode\":\"06236\"}").body();
        Matcher p = Pattern.compile("\"purchaseTerms\":\\{\"termsId\":(\\d+)").matcher(body);
        Matcher g = Pattern.compile("\"privacyTerms\":\\{\"termsId\":(\\d+)").matcher(body);
        assertThat(p.find() && g.find()).as(body).isTrue();
        return new long[] { Long.parseLong(p.group(1)), Long.parseLong(g.group(1)) };
    }

    String form(String key, int qty, long[] t, String pw, boolean adult, long expected) {
        return "{\"requestKey\":\"" + key + "\",\"items\":" + items(qty) + ",\"ordererName\":\"이비회\",\"ordererPhone\":\"010-5555-6666\","
                + "\"ordererEmail\":\"Guest.Buyer@Example.com\",\"lookupPassword\":\"" + pw + "\",\"lookupPasswordConfirm\":\"" + pw + "\","
                + "\"recipientName\":\"박받는\",\"recipientPhone\":\"01077778888\",\"zipCode\":\"06236\",\"roadAddress\":\"서울특별시 시험로 9\","
                + "\"detailAddress\":\"3층\",\"deliveryRequest\":\"경비실\",\"purchaseTermsId\":" + t[0] + ",\"purchaseAgreed\":true,"
                + "\"privacyTermsId\":" + t[1] + ",\"privacyAgreed\":true,\"adultConfirmed\":" + adult + ",\"expectedAmount\":" + expected + "}";
    }

    Guest guestOrder(int qty, boolean paid) throws Exception {
        TestBrowser b = new TestBrowser(port);
        long amount = 29000L * qty + (29000L * qty >= 50000 ? 0 : 3000);
        var r = b.post("/api/guest/orders", form(UUID.randomUUID().toString(), qty, terms(b, qty), LOOKUP_PW, true, amount));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        String orderNo = field(r.body(), "orderNo");
        long guestId = jdbc.queryForObject("SELECT customer_id FROM orders WHERE order_no = ?", Long.class, orderNo);
        if (paid) {
            var p = b.post("/api/orders/" + orderNo + "/payment", "{\"method\":\"CARD\",\"termsAgreed\":true}");
            assertThat(p.statusCode()).as(p.body()).isEqualTo(200);
            assertThat(p.body()).contains("\"customerKey\":null");   // 비회원은 토스 "익명" 결제
            String ok = b.post("/api/payments/confirm", "{\"paymentKey\":\"pk-" + UUID.randomUUID() + "\",\"orderId\":\"" + field(p.body(), "pgOrderNo")
                    + "\",\"amount\":" + amount + "}").body();
            assertThat(ok).contains("\"result\":\"PAID\"");
        }
        return new Guest(orderNo, guestId, b);
    }

    /** 출고 지시 → 포장 → 송장 → 집하 → 배송 완료 */
    void delivered(String orderNo) {
        assertThat(adminOrders.instruct(wh, List.of(orderNo)).failed()).isEmpty();
        String s = (String) shipments(orderNo).getFirst().get("shipment_no");
        pickAndPack(s, 1);
        shipping.registerTracking(wh, s, trackingNo());
        assertThat(shipping.pickUp(wh, List.of(s)).failed()).isEmpty();
        assertThat(shipping.deliver(wh, List.of(deliveryNo(orderNo)), "DOOR", "택배사 완료 확인").failed()).isEmpty();
    }

    TestBrowser lookup(String orderNo, String pw) throws Exception {
        TestBrowser b = new TestBrowser(port);
        var r = b.post("/api/guest/lookup", "{\"orderNo\":\"" + orderNo + "\",\"password\":\"" + pw + "\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return b;
    }

    @Test
    void 비회원이_주문하고_결제한_뒤_주문번호와_조회_비밀번호로_보고_취소하면_조회_경로로_남는다(org.springframework.boot.test.system.CapturedOutput output) throws Exception {
        // 주문서: 비회원도 지금 가격·재고·배송비, 약관 2개(구매 조건 + 비회원 개인정보)
        TestBrowser fresh = new TestBrowser(port);
        String checkout = fresh.post("/api/guest/checkout", "{\"items\":" + items(1) + ",\"zipCode\":\"06236\"}").body();
        assertThat(checkout).contains("\"itemsTotal\":29000").contains("\"baseFee\":3000").contains("\"problems\":[]").contains("privacyTerms");

        // 확인 실패: 조회 비밀번호 규칙·성인 확인·금액
        long[] t = terms(fresh, 1);
        String bad = fresh.post("/api/guest/orders", form(UUID.randomUUID().toString(), 1, t, "short", false, 32000)).body();
        assertThat(bad).contains("영문과 숫자를 섞어 8~20자").contains("만 19세 이상");
        assertThat(fresh.post("/api/guest/orders", form(UUID.randomUUID().toString(), 1, t, LOOKUP_PW, true, 29000)).body()).contains("결제 금액이 바뀌었어요");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM guest WHERE created_at > NOW(3) - INTERVAL 1 SECOND AND guest_id NOT IN (SELECT customer_id FROM orders)",
                Long.class)).isZero();   // 실패한 신청은 비회원을 남기지 않아요(한 트랜잭션)

        Guest g = guestOrder(2, true);   // 58,000원, 무료 배송
        Map<String, Object> o = jdbc.queryForMap("SELECT * FROM orders WHERE order_no = ?", g.orderNo());
        assertThat(o).containsEntry("orderer_type", "CUSTOMER_TYPE.GUEST").containsEntry("status", "ORDER_STATUS.PAID");
        assertThat(((Number) o.get("final_payment_amount")).longValue()).isEqualTo(58000);
        // 주문 완료 메일: 주문번호 + 비회원 주문조회 안내 (개발용 발송기는 서버 로그)
        assertThat(jdbc.queryForObject("SELECT status FROM member_notification WHERE order_id = ? AND template_code = 'ORDER_PAID'", String.class, o.get("order_id")))
                .isEqualTo("NOTIFICATION_STATUS.SENT");
        assertThat(output.getOut()).contains("[주문 " + g.orderNo() + "] 주문이 완료됐어요").contains("비회원 주문조회");
        assertThat(((Number) o.get("coupon_discount_amount")).longValue() + ((Number) o.get("point_used_amount")).longValue()).isZero();
        assertThat(jdbc.queryForObject("SELECT customer_type FROM customer WHERE customer_id = ?", String.class, g.guestId())).isEqualTo("CUSTOMER_TYPE.GUEST");
        Map<String, Object> gu = jdbc.queryForMap("SELECT * FROM guest WHERE guest_id = ?", g.guestId());
        assertThat((String) gu.get("lookup_password_hash")).startsWith("$2").doesNotContain(LOOKUP_PW);
        Map<String, Object> pv = jdbc.queryForMap("SELECT * FROM customer_privacy WHERE customer_id = ?", g.guestId());
        assertThat(pv).containsEntry("customer_type", "CUSTOMER_TYPE.GUEST").containsEntry("name_masked", "이*회")
                .containsEntry("phone_masked", "010-****-6666").containsEntry("birth_date_encrypted", null);
        assertThat(pv.get("email_encrypted")).isNotNull();
        assertThat((String) pv.get("email_masked")).doesNotContain("guest.buyer");
        assertThat(jdbc.queryForList("SELECT terms_id FROM customer_consent WHERE customer_id = ?", Long.class, g.guestId())).containsExactly(t[1]);
        assertThat(jdbc.queryForObject("SELECT recipient_name_encrypted IS NOT NULL FROM order_shipping_address sa JOIN orders o USING (order_id) WHERE o.order_no = ?",
                Boolean.class, g.orderNo())).isTrue();
        // 결제 세션은 60분짜리 비회원 결제 세션
        assertThat(jdbc.queryForObject("""
                SELECT TIMESTAMPDIFF(MINUTE, created_at, expires_at) FROM session WHERE customer_id = ? AND session_type = 'SESSION_TYPE.GUEST_CHECKOUT'""",
                Long.class, g.guestId())).isEqualTo(60);
        // 비회원은 적립 없음
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM point_earning WHERE member_id = ?", Long.class, g.guestId())).isZero();

        // 같은 요청 키로 다시 보내면 막아요
        String key = jdbc.queryForObject("SELECT order_request_key FROM orders WHERE order_no = ?", String.class, g.orderNo());
        assertThat(fresh.post("/api/guest/orders", form(key, 2, terms(fresh, 2), LOOKUP_PW, true, 58000)).body()).contains("이미 접수한 주문");

        // 다른 브라우저: 틀린 비밀번호 → 같은 안내(주문이 있는지 알려 주지 않아요)
        TestBrowser other = new TestBrowser(port);
        String wrong = other.post("/api/guest/lookup", "{\"orderNo\":\"" + g.orderNo() + "\",\"password\":\"nope12345\"}").body();
        String unknown = other.post("/api/guest/lookup", "{\"orderNo\":\"20990101-00000000\",\"password\":\"nope12345\"}").body();
        assertThat(wrong).contains("주문번호 또는 조회 비밀번호가 맞지 않아요");
        assertThat(unknown).contains("주문번호 또는 조회 비밀번호가 맞지 않아요");
        assertThat(other.get("/api/orders/" + g.orderNo()).statusCode()).isEqualTo(401);

        // 맞으면 조회 세션(30분) → 상세를 볼 수 있어요
        TestBrowser look = lookup(g.orderNo(), LOOKUP_PW);
        assertThat(look.get("/api/guest/me").body()).contains(g.orderNo());
        var detail = look.get("/api/orders/" + g.orderNo());
        assertThat(detail.statusCode()).as(detail.body()).isEqualTo(200);
        assertThat(detail.body()).contains("박받는").contains("58000");
        assertThat(jdbc.queryForObject("SELECT lookup_fail_count FROM guest WHERE guest_id = ?", Integer.class, g.guestId())).isZero();   // 성공하면 0으로
        // 회원 기능은 막혀 있어요
        assertThat(look.get("/api/orders").statusCode()).isEqualTo(401);
        assertThat(look.get("/api/me").statusCode()).isEqualTo(401);
        assertThat(look.get("/api/cart").statusCode()).isEqualTo(401);
        // 다른 비회원 주문은 볼 수 없어요
        Guest g2 = guestOrder(1, false);
        assertThat(look.get("/api/orders/" + g2.orderNo()).statusCode()).isNotEqualTo(200);

        // 부분 취소: 조회 경로(GUEST_LOOKUP)로 남아요
        var c = look.post("/api/orders/" + g.orderNo() + "/cancel", "{\"seqs\":[1],\"reason\":\"하나만 살게요\"}");
        assertThat(c.statusCode()).as(c.body()).isEqualTo(200);
        assertThat(itemStatuses(g.orderNo())).containsExactly("ORDER_ITEM_STATUS.CANCELED", "ORDER_ITEM_STATUS.PAID");
        assertThat(jdbc.queryForObject("""
                SELECT c.channel_type FROM claim c JOIN orders o USING (order_id) WHERE o.order_no = ?""", String.class, g.orderNo()))
                .isEqualTo("CLAIM_CHANNEL_TYPE.GUEST_LOOKUP");

        // 로그아웃하면 세션이 끝나요
        look.post("/api/guest/logout", "{}");
        assertThat(look.get("/api/orders/" + g.orderNo()).statusCode()).isEqualTo(401);
    }

    @Test
    void 조회_비밀번호를_5번_틀리면_30분_잠기고_잠금이_끝나면_0부터_다시_센다() throws Exception {
        Guest g = guestOrder(1, true);
        TestBrowser b = new TestBrowser(port);
        // 없는 주문번호·틀림·잠김은 모두 같은 말, 횟수도 안 보여요 (보안 점검 V3)
        String nobody = b.post("/api/guest/lookup", "{\"orderNo\":\"G00000000-NOPE\",\"password\":\"wrong0abc\"}").body();
        assertThat(nobody).contains("맞지 않아요");
        for (int i = 1; i <= 5; i++) {
            assertThat(b.post("/api/guest/lookup", "{\"orderNo\":\"" + g.orderNo() + "\",\"password\":\"wrong" + i + "abc\"}").body()).isEqualTo(nobody);
        }
        // 잠긴 동안은 맞는 비밀번호도 안 되고, 맞았다는 것도 알려 주지 않아요
        assertThat(b.post("/api/guest/lookup", "{\"orderNo\":\"" + g.orderNo() + "\",\"password\":\"" + LOOKUP_PW + "\"}").body()).isEqualTo(nobody);
        Map<String, Object> locked = jdbc.queryForMap("SELECT lookup_fail_count, lookup_locked_at FROM guest WHERE guest_id = ?", g.guestId());
        assertThat(((Number) locked.get("lookup_fail_count")).intValue()).isEqualTo(5);
        assertThat(locked.get("lookup_locked_at")).isNotNull();

        // 31분 지난 것으로: 첫 시도에서 0부터 → 한 번 틀리면 1
        jdbc.update("UPDATE guest SET lookup_locked_at = NOW(3) - INTERVAL 31 MINUTE WHERE guest_id = ?", g.guestId());
        assertThat(b.post("/api/guest/lookup", "{\"orderNo\":\"" + g.orderNo() + "\",\"password\":\"again1abc\"}").body()).isEqualTo(nobody);
        assertThat(jdbc.queryForObject("SELECT lookup_fail_count FROM guest WHERE guest_id = ?", Integer.class, g.guestId())).isEqualTo(1);
        lookup(g.orderNo(), LOOKUP_PW);
        Map<String, Object> after = jdbc.queryForMap("SELECT lookup_fail_count, lookup_locked_at FROM guest WHERE guest_id = ?", g.guestId());
        assertThat(((Number) after.get("lookup_fail_count")).intValue()).isZero();
        assertThat(after.get("lookup_locked_at")).isNull();
    }

    @Test
    void 배송_완료된_비회원_주문을_조회_세션으로_반품_신청하면_조회_경로_클레임이_된다() throws Exception {
        Guest g = guestOrder(1, true);
        delivered(g.orderNo());

        TestBrowser look = lookup(g.orderNo(), LOOKUP_PW);
        assertThat(look.get("/api/orders/" + g.orderNo() + "/claim-form").statusCode()).isEqualTo(200);
        var q = look.post("/api/orders/" + g.orderNo() + "/claims/quote", "{\"type\":\"RETURN\",\"items\":[{\"seq\":1}],\"reasonCode\":\"CHANGE_MIND\"}");
        assertThat(q.statusCode()).as(q.body()).isEqualTo(200);
        String form = "{\"type\":\"RETURN\",\"items\":[{\"seq\":1}],\"reasonCode\":\"CHANGE_MIND\",\"detail\":\"\",\"pickupPlace\":\"DOOR\"}";
        var r = look.postFile("/api/orders/" + g.orderNo() + "/claims", "form", form, "photos", "", new byte[0]);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        assertThat(jdbc.queryForMap("SELECT c.channel_type, c.requester_id FROM claim c JOIN orders o USING (order_id) WHERE o.order_no = ?", g.orderNo()))
                .containsEntry("channel_type", "CLAIM_CHANNEL_TYPE.GUEST_LOOKUP");
        assertThat(look.get("/api/orders/" + g.orderNo() + "/claims").body()).contains(field(r.body(), "claimNo"));

        // 구매 확정 → 모든 물건이 끝나면(열린 클레임 없음) 파기 예정 + 90일
        jdbc.update("UPDATE guest SET destroy_scheduled_at = NULL WHERE guest_id = ?", g.guestId());
        guests.purge("SYSTEM:JOB");
        assertThat(jdbc.queryForObject("SELECT destroy_scheduled_at FROM guest WHERE guest_id = ?", Object.class, g.guestId())).isNull();   // 반품 진행 중
    }

    @Test
    void 결제_없이_닫힌_비회원_주문은_1일_뒤_끝난_주문은_90일_뒤_개인정보를_파기한다() throws Exception {
        // 결제 전 포기 → + 1일
        Guest pending = guestOrder(1, false);
        assertThat(pending.b().post("/api/orders/" + pending.orderNo() + "/abandon", "{}").statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT TIMESTAMPDIFF(HOUR, NOW(3), destroy_scheduled_at) FROM guest WHERE guest_id = ?", Long.class, pending.guestId()))
                .isBetween(23L, 24L);

        // 결제 → 확정까지 끝난 주문 → + 90일
        Guest done = guestOrder(1, true);
        delivered(done.orderNo());
        var confirmed = lookup(done.orderNo(), LOOKUP_PW).post("/api/orders/" + done.orderNo() + "/confirm", "{}");   // 비회원도 직접 구매 확정
        assertThat(confirmed.body()).contains("\"confirmed\":1");
        guests.purge("SYSTEM:JOB");
        assertThat(jdbc.queryForObject("SELECT TIMESTAMPDIFF(DAY, NOW(3), destroy_scheduled_at) FROM guest WHERE guest_id = ?", Long.class, done.guestId()))
                .isBetween(89L, 90L);

        // 파기 예정이 지나면: 개인정보 비우고 비회원 "파기", 세션 종료, 조회 안 됨
        TestBrowser look = lookup(pending.orderNo(), LOOKUP_PW);
        jdbc.update("UPDATE guest SET destroy_scheduled_at = NOW(3) - INTERVAL 1 MINUTE WHERE guest_id = ?", pending.guestId());
        assertThat(guests.purge("SYSTEM:JOB")).isGreaterThanOrEqualTo(1);
        Map<String, Object> pv = jdbc.queryForMap("SELECT * FROM customer_privacy WHERE customer_id = ?", pending.guestId());
        assertThat(pv).containsEntry("status", "PRIVACY_STATUS.DESTROYED").containsEntry("name_encrypted", null).containsEntry("email_hash", null);
        assertThat(jdbc.queryForObject("SELECT status FROM guest WHERE guest_id = ?", String.class, pending.guestId())).isEqualTo("GUEST_STATUS.DESTROYED");
        assertThat(look.get("/api/orders/" + pending.orderNo()).statusCode()).isEqualTo(401);
        assertThat(new TestBrowser(port).post("/api/guest/lookup", "{\"orderNo\":\"" + pending.orderNo() + "\",\"password\":\"" + LOOKUP_PW + "\"}").body())
                .contains("보관 기간이 지나");
    }

    @Test
    void 회원이_주문번호와_조회_비밀번호로_비회원_주문을_가져오면_내_주문이_되고_비회원_조회는_끝난다() throws Exception {
        Guest g = guestOrder(1, true);   // 32,000원
        TestBrowser guestLook = lookup(g.orderNo(), LOOKUP_PW);
        Member m = member();
        Member other = member();

        // 결제 전 주문은 못 가져와요
        Guest pending = guestOrder(1, false);
        assertThat(m.b().post("/api/me/guest-orders/claim", "{\"orderNo\":\"" + pending.orderNo() + "\",\"password\":\"" + LOOKUP_PW + "\"}").body())
                .contains("결제한 주문만");
        // 틀린 비밀번호는 조회와 같은 실패 횟수를 써요
        assertThat(m.b().post("/api/me/guest-orders/claim", "{\"orderNo\":\"" + g.orderNo() + "\",\"password\":\"wrong1abc\"}").body()).contains("맞지 않아요");
        assertThat(jdbc.queryForObject("SELECT lookup_fail_count FROM guest WHERE guest_id = ?", Integer.class, g.guestId())).isEqualTo(1);
        // 비회원 세션으로는 가져오기를 부를 수 없어요(회원만)
        assertThat(guestLook.post("/api/me/guest-orders/claim", "{\"orderNo\":\"" + g.orderNo() + "\",\"password\":\"" + LOOKUP_PW + "\"}").statusCode())
                .isEqualTo(401);

        var r = m.b().post("/api/me/guest-orders/claim", "{\"orderNo\":\"" + g.orderNo() + "\",\"password\":\"" + LOOKUP_PW + "\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        Map<String, Object> gu = jdbc.queryForMap("SELECT * FROM guest WHERE guest_id = ?", g.guestId());
        assertThat(gu).containsEntry("status", "GUEST_STATUS.CLAIMED");
        assertThat(((Number) gu.get("claimed_member_id")).longValue()).isEqualTo(m.id());
        assertThat(gu.get("claimed_at")).isNotNull();
        assertThat(((Number) gu.get("lookup_fail_count")).intValue()).isZero();
        // 주문 주인은 그대로(비회원), 비회원 개인정보는 파기, 주문자 스냅샷은 그대로
        assertThat(jdbc.queryForObject("SELECT orderer_type FROM orders WHERE order_no = ?", String.class, g.orderNo())).isEqualTo("CUSTOMER_TYPE.GUEST");
        assertThat(jdbc.queryForObject("SELECT status FROM customer_privacy WHERE customer_id = ?", String.class, g.guestId())).isEqualTo("PRIVACY_STATUS.DESTROYED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_orderer oo JOIN orders o USING (order_id) WHERE o.order_no = ? AND oo.orderer_name_encrypted IS NOT NULL",
                Long.class, g.orderNo())).isEqualTo(1);

        // 회원 주문 목록·상세에 보여요. 다른 회원에게는 안 보여요
        assertThat(m.b().get("/api/orders").body()).contains(g.orderNo());
        assertThat(m.b().get("/api/orders/" + g.orderNo()).statusCode()).isEqualTo(200);
        assertThat(other.b().get("/api/orders/" + g.orderNo()).statusCode()).isNotEqualTo(200);
        assertThat(other.b().get("/api/orders").body()).doesNotContain(g.orderNo());
        // 비회원 세션은 끊기고, 다시 조회하면 "회원 계정으로 옮긴 주문"
        assertThat(guestLook.get("/api/orders/" + g.orderNo()).statusCode()).isEqualTo(401);
        assertThat(new TestBrowser(port).post("/api/guest/lookup", "{\"orderNo\":\"" + g.orderNo() + "\",\"password\":\"" + LOOKUP_PW + "\"}").body())
                .contains("회원 계정으로 옮긴 주문");
        // 두 번 가져올 수 없어요
        assertThat(other.b().post("/api/me/guest-orders/claim", "{\"orderNo\":\"" + g.orderNo() + "\",\"password\":\"" + LOOKUP_PW + "\"}").body())
                .contains("회원 계정으로 옮긴 주문");

        // 회원이 마이페이지에서 취소하면 경로는 마이페이지
        var c = m.b().post("/api/orders/" + g.orderNo() + "/cancel", "{\"seqs\":[1],\"reason\":\"마음이 바뀌었어요\"}");
        assertThat(c.statusCode()).as(c.body()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT c.channel_type FROM claim c JOIN orders o USING (order_id) WHERE o.order_no = ?", String.class, g.orderNo()))
                .isEqualTo("CLAIM_CHANNEL_TYPE.MYPAGE");
        assertThat(m.b().get("/api/orders/" + g.orderNo() + "/claims").statusCode()).isEqualTo(200);
    }
}
