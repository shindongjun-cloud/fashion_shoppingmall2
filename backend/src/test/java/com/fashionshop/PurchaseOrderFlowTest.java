package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.inventory.AdminInventoryService;
import com.fashionshop.purchase.PartnerService;
import com.fashionshop.purchase.PartnerService.PartnerForm;
import com.fashionshop.purchase.PurchaseOrderService;
import com.fashionshop.purchase.PurchaseOrderService.ItemForm;
import com.fashionshop.purchase.PurchaseOrderService.OrderForm;
import com.fashionshop.purchase.PurchaseOrderService.ReceiveLine;

/**
 * 발주 시나리오 (축소 설계 06-inventory 발주·입고, IV-51·54·55·61·63, T16, 02-product 거래처 P-20).
 * 시험 SKU는 판매 창고에 정상 재고 10개로 시작해요.
 */
class PurchaseOrderFlowTest extends AdminOrderTestBase {

    @Autowired PartnerService partners;
    @Autowired PurchaseOrderService orders;
    @Autowired AdminInventoryService stock;

    long skuId() {
        return jdbc.queryForObject("SELECT sku_id FROM sku WHERE sku_code = ?", Long.class, sku);
    }

    long warehouse() {
        return jdbc.queryForObject("SELECT stock_location_id FROM stock_balance WHERE sku_id = ? LIMIT 1", Long.class, skuId());
    }

    long onHand(String grade) {
        return jdbc.queryForObject("SELECT IFNULL(SUM(on_hand_quantity), 0) FROM stock_balance WHERE sku_id = ? AND grade_type = ?", Long.class,
                skuId(), "STOCK_GRADE." + grade);
    }

    String status(String no) {
        return jdbc.queryForObject("SELECT status FROM purchase_order WHERE purchase_order_no = ?", String.class, no);
    }

    LocalDate today() {
        return jdbc.queryForObject("SELECT CURDATE()", LocalDate.class);
    }

    /** 검증 숫자가 맞는 사업자등록번호 (앞 9자리 + 맞는 끝자리) */
    static String businessNo(String nine) {
        for (int d = 0; d < 10; d++) if (PartnerService.validBusinessNo(nine + d)) return nine + d;
        throw new IllegalStateException();
    }

    long partner(String name) {
        String nine = String.format("%09d", (System.nanoTime() / 7) % 1_000_000_000L);
        return partners.create(superA, new PartnerForm(name, businessNo(nine), "02-1234-5678", "po@factory.example"));
    }

    OrderForm form(long partnerId, int qty) {
        return new OrderForm(partnerId, warehouse(), "시험 발주", List.of(new ItemForm(skuId(), qty, 11_600, today().plusDays(3))));
    }

    @Test
    void 거래처_사업자번호는_검증_숫자까지_확인하고_중복을_막는다() {
        String good = businessNo("123456789");
        String bad = good.substring(0, 9) + ((good.charAt(9) - '0' + 1) % 10);
        assertThatThrownBy(() -> partners.create(superA, new PartnerForm("공장", bad, null, null)))
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining("P-20");
        assertThatThrownBy(() -> partners.create(superA, new PartnerForm("", null, null, null))).hasMessageContaining("거래처 이름");
        jdbc.update("DELETE FROM partner WHERE business_no = ?", good);   // 다른 시험이 먼저 넣었을 수 있어요
        partners.create(superA, new PartnerForm("공장 A", good.substring(0, 3) + "-" + good.substring(3, 5) + "-" + good.substring(5), null, null));
        assertThatThrownBy(() -> partners.create(superA, new PartnerForm("공장 B", good, null, null))).hasMessageContaining("이미 등록된");
        assertThatThrownBy(() -> partners.create(cs, new PartnerForm("공장 C", null, null, null))).hasMessageContaining("상품 MD");
        assertThat(partners.list(cs)).anySatisfy(p -> assertThat(p.name()).isEqualTo("공장 A"));   // 고객센터는 보기만
    }

    @Test
    void 작성_확정_부분_입고_불량_마감까지_재고와_발주_상태가_맞게_바뀐다() {
        long p = partner("니트 공장");
        long normalBefore = onHand("NORMAL");

        // 고객센터는 발주서를 못 만들어요. 같은 SKU 두 번·0개·지난 날짜는 거절
        assertThatThrownBy(() -> orders.create(cs, form(p, 10))).hasMessageContaining("상품 MD");
        assertThatThrownBy(() -> orders.create(superA, new OrderForm(p, warehouse(), null, List.of(
                new ItemForm(skuId(), 1, 100, today().plusDays(1)), new ItemForm(skuId(), 2, 100, today().plusDays(1))))))
                .hasMessageContaining("IV-54");
        assertThatThrownBy(() -> orders.create(superA, new OrderForm(p, warehouse(), null, List.of(new ItemForm(skuId(), 0, 100, today())))))
                .hasMessageContaining("IV-54");
        assertThatThrownBy(() -> orders.create(superA, new OrderForm(p, warehouse(), null, List.of(new ItemForm(skuId(), 1, 100, today().minusDays(1))))))
                .hasMessageContaining("입고 예정일");

        String no = orders.create(superA, form(p, 10));
        assertThat(no).matches("PO-\\d{4}-\\d{4}");
        assertThat(status(no)).isEqualTo("PURCHASE_ORDER_STATUS.DRAFT");
        // 작성 중이면 입고 못 함, 고칠 수 있음
        assertThatThrownBy(() -> orders.receive(wh, no, null, null, List.of(new ReceiveLine(1, 1, 0)))).hasMessageContaining("확정");
        orders.update(superA, no, form(p, 10));

        orders.confirm(superA, no);
        assertThat(status(no)).isEqualTo("PURCHASE_ORDER_STATUS.CONFIRMED");
        assertThat(jdbc.queryForObject("SELECT confirmed_at IS NOT NULL FROM purchase_order WHERE purchase_order_no = ?", Boolean.class, no)).isTrue();
        assertThatThrownBy(() -> orders.update(superA, no, form(p, 5))).hasMessageContaining("작성 중인");
        // 재고 목록: 입고 예정 10개
        assertThat(stock.list(superA, "ALL", sku, "", 1, 10).items().get(0).incoming()).isEqualTo(10);

        // 물류센터가 7개 입고: 정상 6 + 불량 1 → 정상 재고 +6, 불량 +1, 발주 "부분 입고"(T16)
        assertThatThrownBy(() -> orders.receive(cs, no, null, null, List.of(new ReceiveLine(1, 1, 0)))).hasMessageContaining("물류센터");
        String rc = orders.receive(wh, no, "INV-001", "상자 1개 찌그러짐", List.of(new ReceiveLine(1, 6, 1)));
        assertThat(onHand("NORMAL")).isEqualTo(normalBefore + 6);
        assertThat(onHand("DEFECT")).isEqualTo(1);
        assertThat(status(no)).isEqualTo("PURCHASE_ORDER_STATUS.PARTIAL_RECEIVED");
        assertThat(jdbc.queryForMap("SELECT received_quantity, status FROM purchase_order_item WHERE purchase_order_id = (SELECT purchase_order_id FROM purchase_order WHERE purchase_order_no = ?)", no))
                .containsEntry("received_quantity", 7).containsEntry("status", "PURCHASE_ORDER_ITEM_STATUS.PARTIAL_RECEIVED");
        assertThat(jdbc.queryForMap("SELECT receipt_type, supplier_partner_id, supplier_invoice_no, status FROM receipt WHERE receipt_no = ?", rc))
                .containsEntry("receipt_type", "RECEIPT_TYPE.PURCHASE").containsEntry("supplier_invoice_no", "INV-001")
                .containsEntry("status", "RECEIPT_STATUS.CONFIRMED");
        assertThat(stock.list(superA, "ALL", sku, "", 1, 10).items().get(0).incoming()).isEqualTo(3);

        // 남은 3개보다 많이는 못 받아요 (IV-55). 일부 들어왔으면 취소 대신 마감
        assertThatThrownBy(() -> orders.receive(wh, no, null, null, List.of(new ReceiveLine(1, 4, 0)))).hasMessageContaining("IV-55");
        assertThatThrownBy(() -> orders.cancel(superA, no)).hasMessageContaining("마감");
        assertThatThrownBy(() -> orders.close(superA, no, " ")).hasMessageContaining("IV-51");
        // 입고 예정일 변경은 사유 필수
        assertThatThrownBy(() -> orders.changeExpectedDate(superA, no, 1, today().plusDays(7), "")).hasMessageContaining("사유");
        orders.changeExpectedDate(superA, no, 1, today().plusDays(7), "원단 입고 지연");

        orders.close(superA, no, "잔량 생산 불가");
        assertThat(status(no)).isEqualTo("PURCHASE_ORDER_STATUS.CLOSED");
        assertThat(stock.list(superA, "ALL", sku, "", 1, 10).items().get(0).incoming()).isZero();
        assertThatThrownBy(() -> orders.receive(wh, no, null, null, List.of(new ReceiveLine(1, 1, 0)))).hasMessageContaining("확정");

        var d = orders.detail(cs, no);   // 고객센터도 볼 수는 있어요
        assertThat(d.status()).isEqualTo("CLOSED");
        assertThat(d.closeReason()).isEqualTo("잔량 생산 불가");
        assertThat(d.items()).singleElement().satisfies(i -> {
            assertThat(i.receivedQty()).isEqualTo(7);
            assertThat(i.status()).isEqualTo("CLOSED");
            assertThat(i.dateChangeReason()).isEqualTo("원단 입고 지연");
        });
        assertThat(d.receipts()).singleElement().satisfies(r -> {
            assertThat(r.normal()).isEqualTo(6);
            assertThat(r.defect()).isEqualTo(1);
        });
        assertThat(orders.list(superA, "CLOSED", null, null, no)).singleElement().satisfies(r -> assertThat(r.receivedQty()).isEqualTo(7));
    }

    @Test
    void 거래_중지_거래처는_발주를_만들거나_확정할_수_없고_전부_들어오면_입고_완료() {
        long p = partner("셔츠 공급사");
        String no = orders.create(superA, form(p, 2));
        partners.setActive(superA, p, false);
        assertThatThrownBy(() -> orders.create(superA, form(p, 1))).hasMessageContaining("거래 중지");
        assertThatThrownBy(() -> orders.confirm(superA, no)).hasMessageContaining("거래 중지");

        partners.setActive(superA, p, true);
        orders.confirm(superA, no);
        orders.receive(superA, no, null, null, List.of(new ReceiveLine(1, 2, 0)));
        assertThat(status(no)).isEqualTo("PURCHASE_ORDER_STATUS.RECEIVED");

        // 확정했지만 하나도 안 들어온 발주는 취소
        String other = orders.create(superA, form(p, 3));
        orders.confirm(superA, other);
        orders.cancel(superA, other);
        assertThat(status(other)).isEqualTo("PURCHASE_ORDER_STATUS.CANCELED");

        // 발주서 추천: 정가 29,000원의 40% = 11,600원, 최소 10개
        var s = orders.suggest(superA, List.of(skuId()));
        assertThat(s).singleElement().satisfies(x -> {
            assertThat(x.suggestedUnitPrice()).isEqualTo(11_600);
            assertThat(x.suggestedQty()).isGreaterThanOrEqualTo(10);
        });
    }
}
