package com.fashionshop.order;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 반품 환불 금액 계산 (신청 때 예상 금액과 승인 때 실제 환불이 같은 규칙을 써요).
 *
 * 규칙 (축소 설계 08-refund, 배송비 정책은 주문이 가리킨 버전):
 * - 상품 금액(+): 물건마다 실결제 금액(쿠폰·적립금 몫을 뺀 값)
 * - 반품 배송비 차감(−): 고객 사유 물건이 있으면 회수 상자당 1번 (반품 편도 금액)
 * - 처음 편도 차감(−): 무료배송 기준으로 배송비가 0원이던 주문에서(배송비 쿠폰으로 0원이 된 주문은 아님), 반품 뒤 남는 물건 금액이 무료배송 기준 미만이 되면 주문당 1번 (고객 사유만)
 * - 배송비 환불(+): 판매자 사유로 남는 물건이 하나도 없으면 낸 배송비를 돌려줘요
 * - 쿠폰 차감(−, BN-61): 고객 사유 반품 뒤 남는 물건으로 주문 쿠폰 조건(대상 금액 이상)이 깨지면 남는 물건의 쿠폰 몫. 쿠폰은 환불 완료 때 복원
 * - 쿠폰 차감 반환(+, BN-60): 앞서 차감한 주문에서 남았던 물건까지 반품하면 그 물건 쿠폰 몫만큼(차감액 한도) 돌려줘요
 * - 반송 배송비 차감(−): 반송(회수 구분 BOUNCE) 고객 사유면 편도 배송비(return_one_way_fee)를 회수 상자당 1번. 이때 반품 배송비·처음 편도는 빼지 않아요(⚠️ 검증 필요: 약관 고지)
 * - 판매자 사유 물건에는 차감이 없어요. 차감 합은 상품 금액 합을 넘지 않아요(시행령 20조, ⚠️ 검증 필요)
 */
@Component
public class ReturnRefundCalculator {

    private final JdbcClient jdbc;
    private final com.fashionshop.benefit.BenefitService benefits;

    public ReturnRefundCalculator(JdbcClient jdbc, com.fashionshop.benefit.BenefitService benefits) {
        this.jdbc = jdbc;
        this.benefits = benefits;
    }

    /** 환불할 물건 1개: 주문 상품 순번, 상품 금액, 고객 사유인지, (환불 때) 클레임 상품 순번 */
    public record Item(int orderItemSeq, long amount, boolean customerFault, Integer claimItemSeq) {
    }

    /** 환불 항목 1줄: 구분(REFUND_ITEM_TYPE 값), 금액(부호 포함), 고객 화면 문구, 클레임 상품 순번(상품 금액만), 쿠폰 사용 순번(쿠폰 차감·반환만) */
    public record Line(String type, long amount, String label, Integer claimItemSeq, Integer couponUseSeq) {
        Line(String type, long amount, String label, Integer claimItemSeq) {
            this(type, amount, label, claimItemSeq, null);
        }
    }

    public record Calc(List<Line> lines, long productTotal, long deductionTotal, long shippingRefund, long total) {
    }

    /**
     * @param items            이번에 환불할 물건
     * @param returnShipmentId 회수 상자 (반품 배송비 차감 근거, 신청 전 예상이면 null = 새 상자)
     * @param otherActiveSeqs  다른 진행 중 반품에 걸린 주문 상품 순번(남는 물건 계산에서 빼요)
     */
    public Calc calc(long orderId, List<Item> items, Long returnShipmentId, List<Integer> otherActiveSeqs) {
        Map<String, Object> o = jdbc.sql("""
                SELECT o.base_shipping_fee, o.surcharge_shipping_fee, o.shipping_discount_amount,
                       p.base_shipping_fee AS policy_base, p.free_shipping_threshold_amount, p.return_one_way_fee
                  FROM orders o JOIN shipping_fee_policy p ON p.start_at = o.shipping_fee_policy_start_at
                 WHERE o.order_id = ?""").param(orderId).query().singleRow();
        long paidShipping = num(o, "base_shipping_fee") + num(o, "surcharge_shipping_fee") - num(o, "shipping_discount_amount");
        long threshold = num(o, "free_shipping_threshold_amount");
        long returnFee = num(o, "return_one_way_fee");
        long policyBase = num(o, "policy_base");

        List<Line> lines = new ArrayList<>();
        long product = 0;
        for (Item it : items) {
            lines.add(new Line("PRODUCT", it.amount(), "상품 금액", it.claimItemSeq()));
            product += it.amount();
        }
        boolean customerFault = items.stream().anyMatch(Item::customerFault);
        List<Integer> leaving = new ArrayList<>(items.stream().map(Item::orderItemSeq).toList());
        if (otherActiveSeqs != null) leaving.addAll(otherActiveSeqs);
        // 반품 뒤 남는 물건 (취소·반품 완료 빼고, 이번·다른 진행 중 반품 빼고)
        List<Map<String, Object>> all = jdbc.sql("SELECT order_item_seq, sale_price, status FROM order_item WHERE order_id = ?")
                .param(orderId).query().listOfRows();
        long keptAmount = 0;
        int keptCount = 0;
        for (var r : all) {
            String st = (String) r.get("status");
            if (st.equals("ORDER_ITEM_STATUS.CANCELED") || st.equals("ORDER_ITEM_STATUS.RETURNED")) continue;
            if (leaving.contains(((Number) r.get("order_item_seq")).intValue())) continue;
            keptAmount += num(r, "sale_price");
            keptCount++;
        }

        long deductions = 0;
        // 쿠폰 차감 (고객 사유만, 판매자 사유가 섞이면 하지 않아요)
        if (!items.isEmpty() && items.stream().allMatch(Item::customerFault)) {
            // 이번 환불의 물건만 빼고 봐요. 진행 중인 다른 반품까지 빼면 그 물건 몫을 차감하지 않은 채 나중에 "차감 반환"으로 더 돌려주게 돼요
            var unmet = benefits.couponUnmet(orderId, items.stream().map(Item::orderItemSeq).toList());
            if (unmet != null && unmet.deduct() > 0) {
                lines.add(new Line("COUPON_DEDUCT", -unmet.deduct(), "쿠폰 차감(남은 상품이 쿠폰 조건 미달)", null, unmet.couponUseSeq()));
                deductions += unmet.deduct();
            }
        }
        // 반송(택배가 고객에게 닿지 못하고 돌아옴): 고객 사유면 편도 배송비 1번만 빼요(반품 배송비·처음 편도 대신, 2026-12-06 사용자 결정)
        String returnType = returnShipmentId == null ? null
                : jdbc.sql("SELECT return_type FROM return_shipment WHERE return_shipment_id = ?").param(returnShipmentId).query(String.class).single();
        boolean bounce = "RETURN_SHIPMENT_TYPE.BOUNCE".equals(returnType);
        // 신청 없는 반품은 고객이 직접 보내며 배송비를 이미 냈어요 → 반품 배송비는 빼지 않아요(처음 편도 조건은 그대로)
        boolean selfSent = "RETURN_SHIPMENT_TYPE.UNREQUESTED_RETURN".equals(returnType);
        if (bounce && customerFault) {
            boolean feeTaken = jdbc.sql("""
                    SELECT COUNT(*) FROM refund_item ri JOIN refund r ON r.refund_id = ri.refund_id
                     WHERE ri.deduction_return_shipment_id = ? AND ri.refund_item_type = 'REFUND_ITEM_TYPE.BOUNCE_FEE_DEDUCT' AND r.status <> 'REFUND_STATUS.CANCELED'""")
                    .param(returnShipmentId).query(Long.class).single() > 0;
            if (!feeTaken && returnFee > 0) {
                lines.add(new Line("BOUNCE_FEE_DEDUCT", -returnFee, "반송 배송비(고객 사유)", null));
                deductions += returnFee;
            }
        } else if (customerFault) {
            boolean feeTaken = returnShipmentId != null && jdbc.sql("""
                    SELECT COUNT(*) FROM refund_item ri JOIN refund r ON r.refund_id = ri.refund_id
                     WHERE ri.deduction_return_shipment_id = ? AND ri.refund_item_type = 'REFUND_ITEM_TYPE.RETURN_FEE_DEDUCT'""")
                    .param(returnShipmentId).query(Long.class).single() > 0;
            if (!feeTaken && returnFee > 0 && !selfSent) {
                lines.add(new Line("RETURN_FEE_DEDUCT", -returnFee, "반품 배송비(고객 사유)", null));
                deductions += returnFee;
            }
            boolean firstLegTaken = jdbc.sql("""
                    SELECT COUNT(*) FROM refund_item WHERE order_id = ? AND refund_item_type = 'REFUND_ITEM_TYPE.FIRST_LEG_DEDUCT'""")
                    .param(orderId).query(Long.class).single() > 0;
            // 무료배송으로 받은 주문인데 남는 물건이 무료배송 기준 미만 → 처음 보낼 때 배송비
            if (!firstLegTaken && num(o, "base_shipping_fee") == 0 && policyBase > 0 && keptAmount < threshold) {
                lines.add(new Line("FIRST_LEG_DEDUCT", -policyBase, "처음 배송비(무료배송 조건 미달)", null));
                deductions += policyBase;
            }
        }
        // 차감 합 ≤ 상품 금액 합: 넘으면 마지막 차감부터 줄여요
        if (deductions > product) {
            long over = deductions - product;
            for (int i = lines.size() - 1; i >= 0 && over > 0; i--) {
                Line l = lines.get(i);
                if (l.amount() >= 0) continue;
                long cut = Math.min(over, -l.amount());
                long next = l.amount() + cut;
                if (next == 0) lines.remove(i);
                else lines.set(i, new Line(l.type(), next, l.label(), l.claimItemSeq(), l.couponUseSeq()));
                over -= cut;
            }
            deductions = product;
        }
        long shippingRefund = 0;
        if (!customerFault && keptCount == 0 && paidShipping > 0) {
            // 판매자·택배사 사유로 남는 물건이 없으면 낸 배송비를 돌려줘요(반송 회사 사유 포함)
            long refunded = jdbc.sql("""
                    SELECT IFNULL(SUM(ri.item_amount), 0) FROM refund_item ri JOIN refund r ON r.refund_id = ri.refund_id
                     WHERE ri.order_id = ? AND ri.refund_item_type = 'REFUND_ITEM_TYPE.SHIPPING_FEE_REFUND' AND r.status <> 'REFUND_STATUS.CANCELED'""")
                    .param(orderId).query(Long.class).single();
            shippingRefund = paidShipping - refunded;
            if (shippingRefund > 0) lines.add(new Line("SHIPPING_FEE_REFUND", shippingRefund, "배송비 환불(판매자 사유)", null));
        }
        // 쿠폰 차감 반환: 앞서 차감했던 남은 물건이 이번에 나가면 그 물건 쿠폰 몫만큼
        long couponReturn = 0;
        var claw = benefits.clawbackLeft(orderId);
        if (claw != null) {
            long share = 0;
            for (var r : all) {
                if (items.stream().anyMatch(it -> it.orderItemSeq() == ((Number) r.get("order_item_seq")).intValue())) {
                    share += num(jdbc.sql("SELECT coupon_allocated_amount AS c FROM order_item WHERE order_id = ? AND order_item_seq = ?")
                            .params(orderId, r.get("order_item_seq")).query().singleRow(), "c");
                }
            }
            couponReturn = Math.min(share, claw.left());
            if (couponReturn > 0) lines.add(new Line("COUPON_DEDUCT_RETURN", couponReturn, "쿠폰 차감 반환", null, claw.couponUseSeq()));
        }
        return new Calc(lines, product, deductions, shippingRefund, product - deductions + shippingRefund + couponReturn);
    }

    private static long num(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v == null ? 0 : ((Number) v).longValue();
    }
}
