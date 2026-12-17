package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.benefit.AdminBenefitService;
import com.fashionshop.benefit.AdminBenefitService.PolicyForm;
import com.fashionshop.benefit.AdminPromotionService;
import com.fashionshop.benefit.AdminPromotionService.ActionRequest;
import com.fashionshop.benefit.AdminPromotionService.ProductsRequest;
import com.fashionshop.benefit.AdminPromotionService.PromotionForm;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 할인 행사 시나리오 (축소 설계 07-benefit 할인 행사·대상 상품, 03-order 주문 상품 판매가, T20).
 * 시험 상품 정가 29,000원. 20% 행사면 할인 5,800원 → 판매가 23,200원.
 */
class PromotionFlowTest extends AdminOrderTestBase {

    @Autowired AdminPromotionService promotions;
    @Autowired AdminBenefitService benefits;

    String productCode() {
        return jdbc.queryForObject("SELECT p.product_code FROM sku k JOIN product p ON p.product_id = k.product_id WHERE k.sku_code = ?", String.class, sku);
    }

    LocalDateTime now() {
        return jdbc.queryForObject("SELECT NOW(3)", LocalDateTime.class);
    }

    /** 행사를 만들고 이 시험 상품을 대상으로 더해요 (확정은 안 함) */
    String draft(String target, String type, int value, LocalDateTime start, LocalDateTime end) {
        String code = promotions.create(superA, new PromotionForm(null, "시험 행사 " + value, "시험 안내", target, type, value, start, end));
        var r = promotions.addProducts(superA, code, new ProductsRequest(List.of(productCode()), null));
        assertThat(r.added()).isEqualTo(1);
        return code;
    }

    String confirmed(String target, int rate) {
        String code = draft(target, "RATE", rate, now().minusMinutes(1), now().plusDays(1));
        promotions.act(superA, code, new ActionRequest("CONFIRM", null, null));
        return code;
    }

    String orderNo(Member m, int qty, long expected) throws Exception {
        if (qty > 0) m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":" + qty + "}");
        String checkout = m.b().get("/api/checkout").body();
        Matcher t = Pattern.compile("\"purchaseTerms\":\\{\"termsId\":(\\d+)").matcher(checkout);
        assertThat(t.find()).isTrue();
        var r = m.b().post("/api/orders", "{\"requestKey\":\"" + UUID.randomUUID() + "\",\"addressSeq\":1,\"purchaseTermsId\":" + t.group(1)
                + ",\"purchaseAgreed\":true,\"expectedAmount\":" + expected + ",\"pointUse\":0}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return field(r.body(), "orderNo");
    }

    @Test
    void 확정한_행사_가격이_상품_장바구니_주문에_들어가고_주문_상품에_스냅샷이_남는다() throws Exception {
        String code = confirmed("ALL", 20);
        assertThat(promotions.list(superA)).anySatisfy(r -> {
            assertThat(r.code()).isEqualTo(code);
            assertThat(r.state()).isEqualTo("진행 중");
        });

        // 비회원도 보는 상세: 정가 29,000 · 판매가 23,200 · 행사 20%
        TestBrowser guest = new TestBrowser(port);
        String detail = guest.get("/api/products/" + productCode()).body();
        assertThat(detail).contains("\"price\":23200").contains("\"listPrice\":29000").contains("\"rate\":20").contains("\"name\":\"시험 행사 20\"");

        // 회원 3개 주문: 23,200 × 3 = 69,600원 (5만 원 이상 무료배송)
        Member m = member();
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":3}");
        assertThat(m.b().get("/api/cart").body()).contains("\"price\":23200").contains("\"listPrice\":29000").contains("\"promotionName\":\"시험 행사 20\"");
        String no = orderNo(m, 0, 69600);
        long promotionId = jdbc.queryForObject("SELECT promotion_id FROM promotion WHERE promotion_code = ?", Long.class, code);
        var items = jdbc.queryForList("""
                SELECT list_price, promotion_id, promotion_discount_amount, promotion_name, sale_price FROM order_item oi JOIN orders o USING (order_id)
                 WHERE o.order_no = ? ORDER BY order_item_seq""", no);
        assertThat(items).hasSize(3).allSatisfy(r -> {
            assertThat(r.get("list_price")).isEqualTo(29000L);
            assertThat(((Number) r.get("promotion_id")).longValue()).isEqualTo(promotionId);
            assertThat(r.get("promotion_discount_amount")).isEqualTo(5800L);
            assertThat(r.get("promotion_name")).isEqualTo("시험 행사 20");
            assertThat(r.get("sale_price")).isEqualTo(23200L);
        });
        assertThat(promotions.detail(superA, code).orderItems()).isEqualTo(3);
    }

    @Test
    void 같은_상품_겹치는_기간은_확정_1개_50퍼센트_초과는_다른_관리자_승인() {
        String first = confirmed("ALL", 20);

        // 겹치는 기간의 두 번째 행사: 확정 거절 (T20, 상품당 확정 행사 1개)
        String second = draft("ALL", "RATE", 30, now().plusHours(1), now().plusDays(2));
        assertThatThrownBy(() -> promotions.act(superA, second, new ActionRequest("CONFIRM", null, null)))
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining("같은 기간에 이미 확정된 할인 행사").hasMessageContaining(first);

        // 60%: 바로 확정 불가 → 승인 요청 → 만든 사람은 승인 불가 → 다른 최고 관리자가 승인 (BN-08). 기간은 첫 행사가 끝난 뒤
        String big = draft("ALL", "RATE", 60, now().plusDays(2), now().plusDays(3));
        assertThatThrownBy(() -> promotions.act(superA, big, new ActionRequest("CONFIRM", null, null))).hasMessageContaining("승인이 필요");
        promotions.act(superA, big, new ActionRequest("SUBMIT", null, null));
        assertThatThrownBy(() -> promotions.act(superA, big, new ActionRequest("APPROVE", null, null))).hasMessageContaining("스스로 승인");
        ActiveAdmin other = new ActiveAdmin(approver, 0, "SUPER", true, false, true, true);
        assertThat(promotions.act(other, big, new ActionRequest("APPROVE", null, null)).status()).isEqualTo("CONFIRMED");
        assertThat(jdbc.queryForObject("SELECT approved_by_id FROM promotion WHERE promotion_code = ?", Long.class, big)).isEqualTo(approver);
        assertThat(promotions.list(superA)).anySatisfy(r -> {
            assertThat(r.code()).isEqualTo(big);
            assertThat(r.state()).isEqualTo("예정");
        });

        // 확정 뒤에는 DB가 조건 변경·대상 삭제를 막아요 (T20)
        assertThatThrownBy(() -> jdbc.update("UPDATE promotion SET discount_value = 10, updated_by = 'SYSTEM:TEST' WHERE promotion_code = ?", first))
                .hasMessageContaining("[T20]");
        assertThatThrownBy(() -> jdbc.update("UPDATE promotion SET end_at = end_at + INTERVAL 1 DAY, updated_by = 'SYSTEM:TEST' WHERE promotion_code = ?", first))
                .hasMessageContaining("[T20]");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM promotion_product WHERE promotion_id = (SELECT promotion_id FROM promotion WHERE promotion_code = ?)", first))
                .hasMessageContaining("[T20]");
        // 정률 91%는 DB CHECK에서도 거절 (BN-06)
        assertThatThrownBy(() -> promotions.create(superA, new PromotionForm(null, "너무 큼", null, "ALL", "RATE", 91, now(), now().plusDays(1))))
                .hasMessageContaining("1~90%");

        // 확정 뒤 대상 빼기 = 제외(행은 남음) → 정가로 돌아가요
        promotions.removeProduct(superA, first, productCode());
        assertThat(jdbc.queryForObject("""
                SELECT status FROM promotion_product WHERE promotion_id = (SELECT promotion_id FROM promotion WHERE promotion_code = ?)""", String.class, first))
                .isEqualTo("PROMOTION_PRODUCT_STATUS.EXCLUDED");
    }

    @Test
    void 회원만_행사는_비회원에게_정가_할인상품_제외_쿠폰은_못_씀() throws Exception {
        confirmed("MEMBER", 10);
        TestBrowser guest = new TestBrowser(port);
        assertThat(guest.get("/api/products/" + productCode()).body()).contains("\"price\":29000").contains("\"promotion\":null");

        Member m = member();
        assertThat(m.b().get("/api/products/" + productCode()).body()).contains("\"price\":26100").contains("\"rate\":10");

        // 할인 행사 상품 제외 쿠폰(축소 설계 기본값) → 이 상품에는 못 써요
        for (String c : jdbc.queryForList("""
                SELECT coupon_policy_code FROM coupon_policy WHERE status = 'COUPON_POLICY_STATUS.ISSUING'
                   AND coupon_purpose_type = 'COUPON_PURPOSE_TYPE.COMPENSATION' AND coupon_kind_type = 'COUPON_KIND_TYPE.ORDER'""", String.class)) {
            benefits.setPolicyStatus(superA, c, "END");
        }
        String policy = benefits.createPolicy(superA, new PolicyForm("행사 제외 3,000원", "COMPENSATION", "AMOUNT", 3000, null, 0, false, 30,
                null, null, List.of(), null, null, false));
        benefits.setPolicyStatus(superA, policy, "START");
        benefits.issue(cs, policy, List.of(m.id()), "시험");
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":2}");
        String checkout = m.b().get("/api/checkout").body();
        assertThat(checkout).contains("할인 행사 상품에는 쓸 수 없는 쿠폰이에요").contains("할인 행사 상품 제외");
    }

    @Test
    void 오입력_조기_종료는_그_가격의_결제_대기_주문을_취소하고_정가로_돌아간다() throws Exception {
        String code = confirmed("ALL", 20);
        Member m = member();
        String no = orderNo(m, 3, 69600);
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_no = ?", String.class, no)).isEqualTo("ORDER_STATUS.PENDING");

        assertThatThrownBy(() -> promotions.act(superA, code, new ActionRequest("END", "MISTAKE", " "))).hasMessageContaining("사유를 적어");
        assertThatThrownBy(() -> promotions.act(superA, code, new ActionRequest("CANCEL", null, null))).hasMessageContaining("조기 종료");
        var result = promotions.act(superA, code, new ActionRequest("END", "MISTAKE", "할인율을 2%가 아니라 20%로 잘못 넣음"));
        assertThat(result.status()).isEqualTo("EARLY_ENDED");
        assertThat(result.canceledOrders()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE order_no = ?", String.class, no)).isEqualTo("ORDER_STATUS.CANCELED");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM stock_reservation r JOIN orders o USING (order_id) WHERE o.order_no = ? AND r.status = 'RESERVATION_STATUS.RESERVED'""",
                Long.class, no)).isZero();
        assertThat(promotions.list(superA)).anySatisfy(r -> {
            assertThat(r.code()).isEqualTo(code);
            assertThat(r.state()).isEqualTo("조기 종료");
        });
        assertThat(new TestBrowser(port).get("/api/products/" + productCode()).body()).contains("\"price\":29000");
    }
}
