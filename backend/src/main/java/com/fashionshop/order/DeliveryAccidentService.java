package com.fashionshop.order;

import static com.fashionshop.order.AdminOrderService.dbMessage;
import static com.fashionshop.order.AdminOrderService.require;
import static com.fashionshop.order.AdminOrderService.requiredReason;
import static com.fashionshop.order.ClaimService.num;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 배송 사고: 분실 · 재발송 · 반송 (2026-12-06 사용자 결정).
 *
 * 분실(DL-154): 관리자가 사유와 함께 "분실 확정" → T10이 출고 상품을 "분실"로. 그 뒤 관리자가 고르는 두 길
 * - 재발송: 같은 옵션 재고가 있으면 재고 예약(목적 "재발송") + 재발송 출고·배송(배송 대기 화면에서 피킹·포장·송장·배송중) → 배송 완료면 T10이 주문 상품 "배송 완료"
 * - 분실 환불: "배송 사고 환불" 클레임(자동 승인, 확정 사유 = 택배 분실) → 환불(상품 + 남는 물건이 없으면 배송비, 차감 없음) → 토스 부분 취소
 *   → 클레임 상품 환불 완료 → T21이 주문 상품 "반품 완료(분실 환불)"
 * 반송(DL-156): 택배가 고객에게 닿지 못하고 돌아옴(수취 거부·주소 불명·장기 부재) → 배송 "반송" + 출고 상품 "반송"
 * + 회수(구분 반송, 원래 송장 그대로 이동 중) + "반송 뒤 환불" 클레임(귀책 확인 전). 이후는 반품 관리 화면과 같아요:
 * 도착 → (검수) → 판정에서 귀책 확정(고객 사유면 편도 배송비 차감, 택배사·판매자 사유면 차감 없음 + 남는 물건이 없으면 배송비 환불) → 환불.
 * 설계(DL-156)는 반송 도착 때 클레임을 만들지만, 반품 관리 화면에서 오는 중인 반송을 보이게 하려고 반송 확정 때 만들어요.
 * 반송된 주문은 다시 보내지 않아요(고객이 다시 주문해요)
 */
@Service
public class DeliveryAccidentService {

    /** 분실·반송 확정, 재발송·환불: 돈·재고를 움직여서 최고 관리자·고객센터 */
    static final Set<String> ROLES = AdminPaymentCancelService.CANCEL_ROLES;
    static final Map<String, String> BOUNCE_REASONS = Map.of(
            "REFUSED", "수취 거부", "UNKNOWN_ADDRESS", "주소 불명", "LONG_ABSENCE", "장기 부재");

    private final JdbcClient jdbc;
    private final DbSession session;
    private final AdminOrderService orders;
    private final AdminPaymentCancelService cancels;
    private final RefundExecutor refunds;
    private final OrderNotifier notifier;
    private final TransactionTemplate tx;

    public DeliveryAccidentService(JdbcClient jdbc, DbSession session, AdminOrderService orders, AdminPaymentCancelService cancels,
                                   RefundExecutor refunds, OrderNotifier notifier, PlatformTransactionManager txm) {
        this.jdbc = jdbc;
        this.session = session;
        this.orders = orders;
        this.cancels = cancels;
        this.refunds = refunds;
        this.notifier = notifier;
        this.tx = new TransactionTemplate(txm);
    }

    // ================================================================ 상태 (화면에서 버튼을 고르려고)

    public record LostItem(int orderItemSeq, String productName, String option, String skuCode, long paymentAmount, int freeStock) {
    }

    public record Accident(String deliveryNo, String deliveryType, String status, String orderNo, List<LostItem> pendingLost,
                           String resendShipmentNo, String refundClaimNo, String bounceClaimNo) {
    }

    @Transactional(readOnly = true)
    public Accident accident(ActiveAdmin admin, String deliveryNo) {
        require(admin, AdminOrderService.VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        Map<String, Object> d = jdbc.sql("""
                SELECT d.delivery_id, d.shipment_id, d.delivery_type, d.status, d.order_id, o.order_no FROM delivery d JOIN orders o ON o.order_id = d.order_id
                 WHERE d.delivery_no = ?""").param(deliveryNo).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("배송을 찾을 수 없어요"));
        long shipmentId = num(d, "shipment_id");
        List<LostItem> lost = pendingLost(num(d, "order_id"), shipmentId).stream().map(r -> new LostItem(
                ((Number) r.get("order_item_seq")).intValue(), (String) r.get("product_name"), (String) r.get("opt"), (String) r.get("sku_code"),
                num(r, "payment_amount"), (int) num(r, "free_stock"))).toList();
        String resend = jdbc.sql("""
                SELECT MAX(shipment_no) FROM shipment WHERE original_shipment_id = ? AND shipment_type = 'DELIVERY_TYPE.RESEND'
                   AND status <> 'SHIPMENT_STATUS.CANCELED'""").param(shipmentId).query(String.class).optional().orElse(null);
        String refundClaim = claimFor(shipmentId, "CLAIM_TYPE.DELIVERY_ACCIDENT");
        String bounceClaim = jdbc.sql("""
                SELECT MAX(c.claim_no) FROM claim c JOIN claim_item ci ON ci.claim_id = c.claim_id
                  JOIN return_shipment rs ON rs.return_shipment_id = ci.return_shipment_id
                 WHERE rs.original_delivery_id = ? AND c.claim_type = 'CLAIM_TYPE.BOUNCE_REFUND'""").param(d.get("delivery_id"))
                .query(String.class).optional().orElse(null);
        return new Accident(deliveryNo, AdminOrderService.code((String) d.get("delivery_type")), AdminOrderService.code((String) d.get("status")),
                (String) d.get("order_no"), lost, resend, refundClaim, bounceClaim);
    }

    // ================================================================ 분실

    /** 분실 확정 (DL-154): 집하 완료·이동 중인 일반·재발송 배송만. 사유 필수(T10) */
    public void markLost(ActiveAdmin admin, String deliveryNo, String reason) {
        require(admin, ROLES, "분실 확정은 최고 관리자·고객센터 역할만 할 수 있어요");
        String why = requiredReason(reason, "분실 확정 사유");
        run(admin, "분실 확정을 저장하지 못했어요", by -> {
            Map<String, Object> d = lockDelivery(deliveryNo);
            String type = (String) d.get("delivery_type");
            if (!List.of("DELIVERY_TYPE.NORMAL", "DELIVERY_TYPE.RESEND").contains(type)) throw new BusinessRuleException("일반·재발송 배송만 분실로 처리해요");
            String st = (String) d.get("status");
            if (!List.of("DELIVERY_STATUS.PICKED_UP", "DELIVERY_STATUS.IN_TRANSIT").contains(st)) {
                throw new BusinessRuleException(st.equals("DELIVERY_STATUS.LOST") ? "이미 분실로 처리한 배송이에요"
                        : "집하 완료·이동 중인 배송만 분실로 처리할 수 있어요(배송 출발 뒤면 택배사에 먼저 확인해 주세요)");
            }
            session.set(DbSession.DELIVERY_SOURCE_TYPE, "ADMIN_INPUT");
            session.set(DbSession.DELIVERY_REASON, "분실 확정: " + why);
            // T10: 이력 + 출고 상품 "분실". 주문 상품은 재발송·환불을 정할 때까지 "배송 중" 그대로
            jdbc.sql("UPDATE delivery SET status = 'DELIVERY_STATUS.LOST', updated_by = ? WHERE delivery_id = ?").params(by, d.get("delivery_id")).update();
            memo(num(d, "order_id"), num(d, "delivery_id"), "분실 확정 " + deliveryNo + ": " + why, admin.adminId(), by);
        });
    }

    /** 재발송: 분실된 물건을 같은 옵션으로 다시 보내요. 재고가 하나라도 없으면 거절(분실 환불로) */
    public String resend(ActiveAdmin admin, String deliveryNo, String reason) {
        require(admin, ROLES, "재발송은 최고 관리자·고객센터 역할만 할 수 있어요");
        String why = requiredReason(reason, "재발송 사유");
        String[] out = new String[1];
        run(admin, "재발송을 만들지 못했어요", by -> {
            Map<String, Object> d = lockDelivery(deliveryNo);
            if (!"DELIVERY_STATUS.LOST".equals(d.get("status"))) throw new BusinessRuleException("분실 확정한 배송만 재발송할 수 있어요");
            long orderId = num(d, "order_id");
            long shipmentId = num(d, "shipment_id");
            List<Map<String, Object>> items = pendingLost(orderId, shipmentId);
            if (items.isEmpty()) throw new BusinessRuleException("재발송할 분실 상품이 없어요(이미 재발송·환불했어요)");
            // 출고 위치 1곳: 분실 상품이 모두 재고가 있는 판매 위치
            Long location = null;
            for (var loc : jdbc.sql("SELECT stock_location_id FROM stock_location WHERE is_sellable = 1 AND status = 'USE_STATUS.ACTIVE' ORDER BY stock_location_id")
                    .query(Long.class).list()) {
                boolean all = items.stream().allMatch(it -> jdbc.sql("""
                        SELECT COUNT(*) FROM stock_balance WHERE sku_id = ? AND stock_location_id = ? AND grade_type = 'STOCK_GRADE.NORMAL'
                           AND on_hand_quantity - reserved_quantity >= 1""").params(it.get("sku_id"), loc).query(Long.class).single() > 0);
                if (all) { location = loc; break; }
            }
            if (location == null) throw new BusinessRuleException("재발송할 재고가 없어요. 분실 환불로 처리해 주세요");
            String no = orders.insertShipment(orderId, location, orders.currentRound(), by, "DELIVERY_TYPE.RESEND", shipmentId, null);
            long newShipment = jdbc.sql("SELECT shipment_id FROM shipment WHERE shipment_no = ?").param(no).query(Long.class).single();
            int seq = 0;
            for (var it : items) {
                jdbc.sql("""
                        INSERT INTO stock_reservation (order_id, order_item_seq, reservation_purpose_type, sku_id, stock_location_id, created_by, updated_by)
                        VALUES (?, ?, 'RESERVATION_PURPOSE_TYPE.RESEND', ?, ?, ?, ?)""")
                        .params(orderId, it.get("order_item_seq"), it.get("sku_id"), location, by, by).update();
                long reservationId = jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
                jdbc.sql("""
                        INSERT INTO shipment_item (shipment_id, shipment_item_seq, order_id, order_item_seq, shipped_sku_id, stock_reservation_id,
                                                   pick_location_id, created_by, updated_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                        .params(newShipment, ++seq, orderId, it.get("order_item_seq"), it.get("sku_id"), reservationId, location, by, by).update();
            }
            orders.insertDelivery(orderId, newShipment, by, "DELIVERY_TYPE.RESEND", num(d, "delivery_id"));
            memo(orderId, num(d, "delivery_id"), "분실 재발송 " + no + " (" + deliveryNo + "): " + why, admin.adminId(), by);
            out[0] = no;
        });
        return out[0];
    }

    public record LostRefund(String claimNo, String refundNo, long amount, String result, String message) {
    }

    /** 분실 환불: 배송 사고 환불 클레임(자동 승인, 택배사 책임) → 환불(차감 없음) → 토스 부분 취소(거래 밖) */
    public LostRefund lostRefund(ActiveAdmin admin, String deliveryNo, String reason) {
        require(admin, ROLES, "분실 환불은 최고 관리자·고객센터 역할만 할 수 있어요");
        String why = requiredReason(reason, "분실 환불 사유");
        String by = "ADMIN:" + admin.adminId();
        RefundExecutor.Prepared p;
        try {
            p = tx.execute(st -> {
                session.set(DbSession.ADMIN_ID, admin.adminId());
                String orderNo = jdbc.sql("SELECT o.order_no FROM delivery d JOIN orders o ON o.order_id = d.order_id WHERE d.delivery_no = ?")
                        .param(deliveryNo).query(String.class).optional().orElseThrow(() -> new BusinessRuleException("배송을 찾을 수 없어요"));
                long orderId = cancels.lockPaidOrder(orderNo);   // 주문 잠금 + 진행 중 결제·취소가 없는지
                Map<String, Object> d = lockDelivery(deliveryNo);
                if (!"DELIVERY_STATUS.LOST".equals(d.get("status"))) throw new BusinessRuleException("분실 확정한 배송만 분실 환불할 수 있어요");
                long open = jdbc.sql("""
                        SELECT COUNT(*) FROM refund WHERE order_id = ? AND status IN ('REFUND_STATUS.EXECUTING', 'REFUND_STATUS.FAILED', 'REFUND_STATUS.PARTIAL_FAILED')""")
                        .param(orderId).query(Long.class).single();
                if (open > 0) throw new BusinessRuleException("이 주문에 끝나지 않은 환불이 있어요. 결제 확인 화면에서 먼저 정리해 주세요");
                List<Map<String, Object>> items = pendingLost(orderId, num(d, "shipment_id"));
                if (items.isEmpty()) throw new BusinessRuleException("환불할 분실 상품이 없어요(이미 재발송·환불했어요)");
                List<Integer> seqs = items.stream().map(i -> ((Number) i.get("order_item_seq")).intValue()).toList();
                // 금액: 출고 전 취소와 같은 규칙(상품 + 남는 물건이 없으면 배송비 + 쿠폰 차감 반환), 택배사 책임이라 차감 없음
                AdminPaymentCancelService.CancelCalc calc = cancels.cancelCalc(orderId, seqs, false);
                long reasonId = jdbc.sql("SELECT claim_reason_id FROM claim_reason WHERE claim_reason_code = 'LOST_CARRIER'").query(Long.class).single();
                String due = refunds.refundDueDate("CURDATE()");
                String claimNo = refunds.insertNumbered("C", no -> jdbc.sql("""
                        INSERT INTO claim (claim_no, order_id, claim_type, requester_type, requester_id, channel_type, request_detail, quoted_refund_amount,
                                           requested_at, created_by, updated_by)
                        VALUES (?, ?, 'CLAIM_TYPE.DELIVERY_ACCIDENT', 'CLAIM_REQUESTER_TYPE.ADMIN_PROXY', ?, 'CLAIM_CHANNEL_TYPE.CS', ?, ?, NOW(3), ?, ?)""")
                        .params(no, orderId, admin.adminId(), ClaimService.cut("택배 분실 " + deliveryNo + ": " + why, 2000), calc.total(), by, by).update());
                long claimId = jdbc.sql("SELECT claim_id FROM claim WHERE claim_no = ?").param(claimNo).query(Long.class).single();
                for (var i : items) {
                    long amount = num(i, "payment_amount");
                    jdbc.sql("""
                            INSERT INTO claim_item (claim_id, claim_item_seq, order_id, order_item_seq, item_action_type, request_reason_id, confirmed_reason_id,
                                                    quoted_item_refund_amount, judgment_type, judged_at, judged_by_id, refundable_amount, refund_due_date,
                                                    created_by, updated_by)
                            VALUES (?, 0, ?, ?, 'CLAIM_ITEM_ACTION_TYPE.RETURN', ?, ?, ?, 'JUDGMENT_TYPE.APPROVED', NOW(3), ?, ?, ?, ?, ?)""")
                            .params(claimId, orderId, i.get("order_item_seq"), reasonId, reasonId, amount, admin.adminId(), amount, due, by, by).update();
                }
                session.set(DbSession.CLAIM_REASON, "택배 분실 확정(관리자 승인)");
                jdbc.sql("UPDATE claim_item SET status = 'CLAIM_ITEM_STATUS.APPROVED', updated_by = ? WHERE claim_id = ?").params(by, claimId).update();
                session.set(DbSession.CLAIM_REASON, "분실 환불 실행");
                jdbc.sql("UPDATE claim SET status = 'CLAIM_STATUS.PROCESSING', updated_by = ? WHERE claim_id = ?").params(by, claimId).update();
                String refundNo = refunds.insertNumbered("R", no -> jdbc.sql("""
                        INSERT INTO refund (refund_no, order_id, refund_type, due_base_date, refund_due_date, status, status_changed_at, created_by, updated_by)
                        VALUES (?, ?, 'REFUND_TYPE.CLAIM_REFUND', CURDATE(), ?, 'REFUND_STATUS.CALCULATING', NOW(3), ?, ?)""")
                        .params(no, orderId, due, by, by).update());
                long refundId = jdbc.sql("SELECT refund_id FROM refund WHERE refund_no = ?").param(refundNo).query(Long.class).single();
                for (var ci : jdbc.sql("SELECT claim_item_seq, refundable_amount FROM claim_item WHERE claim_id = ? ORDER BY claim_item_seq")
                        .param(claimId).query().listOfRows()) {
                    jdbc.sql("""
                            INSERT INTO refund_item (refund_id, refund_item_seq, order_id, refund_item_type, item_amount, claim_id, claim_item_seq,
                                                     item_description, created_by, updated_by)
                            VALUES (?, 0, ?, 'REFUND_ITEM_TYPE.PRODUCT', ?, ?, ?, '상품 금액(택배 분실)', ?, ?)""")
                            .params(refundId, orderId, ci.get("refundable_amount"), claimId, ci.get("claim_item_seq"), by, by).update();
                }
                for (AdminPaymentCancelService.CancelLine l : calc.lines()) {
                    if (l.type().equals("PRODUCT")) continue;
                    String label = l.type().equals("SHIPPING_FEE_REFUND") ? "배송비 환불(택배 분실)" : l.label();
                    jdbc.sql("""
                            INSERT INTO refund_item (refund_id, refund_item_seq, order_id, refund_item_type, item_amount, coupon_use_seq, item_description,
                                                     created_by, updated_by)
                            VALUES (?, 0, ?, ?, ?, ?, ?, ?, ?)""")
                            .params(refundId, orderId, "REFUND_ITEM_TYPE." + l.type(), l.amount(), l.couponUseSeq(), label, by, by).update();
                }
                long refundTotal = jdbc.sql("SELECT refund_total_amount FROM refund WHERE refund_id = ?").param(refundId).query(Long.class).single();
                if (refundTotal != calc.total()) throw new IllegalStateException("환불 총액(" + refundTotal + ")이 계산(" + calc.total() + ")과 달라요");
                memo(orderId, num(d, "delivery_id"), "분실 환불 " + claimNo + " (" + deliveryNo + "): " + why, admin.adminId(), by);
                return refunds.requestCancel(orderId, refundId, claimNo, "택배 분실 환불 " + claimNo, "CANCEL_REASON_TYPE.CLAIM_REFUND", "ADMIN",
                        admin.adminId(), by);
            });
        } catch (DataAccessException e) {
            throw new BusinessRuleException(dbMessage(e, "분실 환불을 저장하지 못했어요"));
        }
        AdminPaymentCancelService.CancelResult r = cancels.send(p, by);
        if ("DONE".equals(r.result())) {
            tx.executeWithoutResult(st -> notifier.claim(p.orderId(),
                    jdbc.sql("SELECT claim_id FROM claim WHERE claim_no = ?").param(p.claimNo()).query(Long.class).single(), "REFUND_DONE", by));
            notifier.dispatchPending(by);
        }
        return new LostRefund(p.claimNo(), p.refundNo(), p.amount(), r.result(), r.message());
    }

    // ================================================================ 반송

    /**
     * 반송 확정: 배송 "반송" + 출고 상품 "반송" + 회수(구분 반송, 원래 송장으로 이동 중) + 반송 뒤 환불 클레임(귀책 확인 전).
     * 돌려준 값 = 클레임번호 (반품 관리 화면에서 도착 → 귀책 확정 → 환불)
     */
    public String markBounced(ActiveAdmin admin, String deliveryNo, String bounceReason, String detail) {
        require(admin, ROLES, "반송 확정은 최고 관리자·고객센터 역할만 할 수 있어요");
        if (bounceReason == null || !BOUNCE_REASONS.containsKey(bounceReason)) throw new BusinessRuleException("반송 사유(수취 거부·주소 불명·장기 부재)를 골라 주세요");
        String note = detail == null ? "" : detail.strip();
        if (note.length() > 500) throw new BusinessRuleException("내용은 500자까지 쓸 수 있어요");
        String[] out = new String[1];
        run(admin, "반송 확정을 저장하지 못했어요", by -> {
            Map<String, Object> d = lockDelivery(deliveryNo);
            String type = (String) d.get("delivery_type");
            if (!List.of("DELIVERY_TYPE.NORMAL", "DELIVERY_TYPE.RESEND").contains(type)) throw new BusinessRuleException("일반·재발송 배송만 반송으로 처리해요");
            String st = (String) d.get("status");
            if (!List.of("DELIVERY_STATUS.PICKED_UP", "DELIVERY_STATUS.IN_TRANSIT", "DELIVERY_STATUS.OUT_FOR_DELIVERY").contains(st)) {
                throw new BusinessRuleException(st.equals("DELIVERY_STATUS.BOUNCED") ? "이미 반송으로 처리한 배송이에요" : "배송 중인 배송만 반송으로 처리할 수 있어요");
            }
            long orderId = num(d, "order_id");
            long shipmentId = num(d, "shipment_id");
            List<Map<String, Object>> items = jdbc.sql("""
                    SELECT si.order_item_seq, oi.payment_amount FROM shipment_item si
                      JOIN order_item oi ON oi.order_id = si.order_id AND oi.order_item_seq = si.order_item_seq
                     WHERE si.shipment_id = ? AND si.status = 'SHIPMENT_ITEM_STATUS.SHIPPED' AND oi.status = 'ORDER_ITEM_STATUS.SHIPPED'
                     ORDER BY si.order_item_seq""").param(shipmentId).query().listOfRows();
            if (items.isEmpty()) throw new BusinessRuleException("반송할 상품이 없어요");
            String label = BOUNCE_REASONS.get(bounceReason);
            String text = "반송(" + label + ")" + (note.isEmpty() ? "" : ": " + note);
            session.set(DbSession.DELIVERY_SOURCE_TYPE, "ADMIN_INPUT");
            session.set(DbSession.DELIVERY_REASON, text);
            jdbc.sql("UPDATE delivery SET status = 'DELIVERY_STATUS.BOUNCED', updated_by = ? WHERE delivery_id = ?").params(by, d.get("delivery_id")).update();
            jdbc.sql("UPDATE shipment_item SET status = 'SHIPMENT_ITEM_STATUS.BOUNCED', updated_by = ? WHERE shipment_id = ? AND status = 'SHIPMENT_ITEM_STATUS.SHIPPED'")
                    .params(by, shipmentId).update();
            // 회수: 반송은 원래 송장 그대로 돌아와요(번호 복사). 수거지·장소 없음(CHECK)
            String rsNo = refunds.insertNumbered("RT", no -> jdbc.sql("""
                    INSERT INTO return_shipment (return_shipment_no, order_id, original_delivery_id, return_type, pickup_request_type, bounce_reason_type,
                                                 carrier_code, tracking_no, created_by, updated_by)
                    VALUES (?, ?, ?, 'RETURN_SHIPMENT_TYPE.BOUNCE', 'PICKUP_REQUEST_TYPE.ADMIN_MANUAL', ?, ?, ?, ?, ?)""")
                    .params(no, orderId, d.get("delivery_id"), "BOUNCE_REASON_TYPE." + bounceReason, d.get("carrier_code"), d.get("tracking_no"), by, by)
                    .update());
            long rsId = jdbc.sql("SELECT return_shipment_id FROM return_shipment WHERE return_shipment_no = ?").param(rsNo).query(Long.class).single();
            // 택배사가 이미 들고 돌아오는 중: 수거(T11이 수거 일시를 남겨요) → 이동 중. 반품 관리 화면에서 "수거 완료" 단계로 보여요
            jdbc.sql("UPDATE return_shipment SET status = 'RETURN_SHIPMENT_STATUS.PICKED_UP', updated_by = ? WHERE return_shipment_id = ?")
                    .params(by, rsId).update();
            jdbc.sql("UPDATE return_shipment SET status = 'RETURN_SHIPMENT_STATUS.IN_TRANSIT', updated_by = ? WHERE return_shipment_id = ?")
                    .params(by, rsId).update();
            long quoted = items.stream().mapToLong(i -> num(i, "payment_amount")).sum();
            long pending = jdbc.sql("SELECT claim_reason_id FROM claim_reason WHERE claim_reason_code = 'BOUNCE_PENDING'").query(Long.class).single();
            String claimNo = refunds.insertNumbered("C", no -> jdbc.sql("""
                    INSERT INTO claim (claim_no, order_id, claim_type, requester_type, requester_id, channel_type, request_detail, quoted_refund_amount,
                                       requested_at, created_by, updated_by)
                    VALUES (?, ?, 'CLAIM_TYPE.BOUNCE_REFUND', 'CLAIM_REQUESTER_TYPE.SYSTEM', NULL, 'CLAIM_CHANNEL_TYPE.SYSTEM', ?, ?, NOW(3), ?, ?)""")
                    .params(no, orderId, ClaimService.cut(text + " (" + deliveryNo + ")", 2000), quoted, by, by).update());
            long claimId = jdbc.sql("SELECT claim_id FROM claim WHERE claim_no = ?").param(claimNo).query(Long.class).single();
            for (var i : items) {
                long amount = num(i, "payment_amount");
                jdbc.sql("""
                        INSERT INTO claim_item (claim_id, claim_item_seq, order_id, order_item_seq, item_action_type, request_reason_id, return_shipment_id,
                                                quoted_item_refund_amount, refundable_amount, created_by, updated_by)
                        VALUES (?, 0, ?, ?, 'CLAIM_ITEM_ACTION_TYPE.RETURN', ?, ?, ?, ?, ?, ?)""")
                        .params(claimId, orderId, i.get("order_item_seq"), pending, rsId, amount, amount, by, by).update();
            }
            session.set(DbSession.CLAIM_REASON, "반송 확정: 돌아오는 중");
            jdbc.sql("UPDATE claim_item SET status = 'CLAIM_ITEM_STATUS.PICKUP_WAIT', updated_by = ? WHERE claim_id = ?").params(by, claimId).update();
            session.set(DbSession.CLAIM_REASON, "반송 확정: 돌아오는 중");
            jdbc.sql("UPDATE claim SET status = 'CLAIM_STATUS.COLLECTING', updated_by = ? WHERE claim_id = ?").params(by, claimId).update();
            memo(orderId, num(d, "delivery_id"), text + " " + deliveryNo + " → " + claimNo, admin.adminId(), by);
            out[0] = claimNo;
        });
        return out[0];
    }

    // ================================================================ 도우미

    /** 주문 → 배송 순서로 잠가요 */
    private Map<String, Object> lockDelivery(String deliveryNo) {
        Long orderId = jdbc.sql("SELECT order_id FROM delivery WHERE delivery_no = ?").param(deliveryNo).query(Long.class).optional()
                .orElseThrow(() -> new BusinessRuleException("배송을 찾을 수 없어요"));
        jdbc.sql("SELECT order_id FROM orders WHERE order_id = ? FOR UPDATE").param(orderId).query(Long.class).single();
        return jdbc.sql("""
                SELECT delivery_id, shipment_id, order_id, delivery_type, status, carrier_code, tracking_no FROM delivery WHERE delivery_no = ? FOR UPDATE""")
                .param(deliveryNo).query().singleRow();
    }

    /** 아직 재발송·환불을 정하지 않은 분실 물건 (분실 출고 상품, 주문 상품은 배송 중, 살아 있는 재발송·클레임 없음) */
    private List<Map<String, Object>> pendingLost(long orderId, long shipmentId) {
        return jdbc.sql("""
                SELECT si.order_item_seq, oi.sku_id, oi.product_name, CONCAT(oi.color_name, ' / ', oi.size_name) AS opt, oi.sku_code, oi.payment_amount,
                       (SELECT IFNULL(SUM(b.on_hand_quantity - b.reserved_quantity), 0) FROM stock_balance b JOIN stock_location l ON l.stock_location_id = b.stock_location_id
                         WHERE b.sku_id = oi.sku_id AND b.grade_type = 'STOCK_GRADE.NORMAL' AND l.is_sellable = 1) AS free_stock
                  FROM shipment_item si JOIN order_item oi ON oi.order_id = si.order_id AND oi.order_item_seq = si.order_item_seq
                 WHERE si.shipment_id = ? AND si.order_id = ? AND si.status = 'SHIPMENT_ITEM_STATUS.LOST' AND oi.status = 'ORDER_ITEM_STATUS.SHIPPED'
                   AND NOT EXISTS (SELECT 1 FROM shipment_item r JOIN shipment s ON s.shipment_id = r.shipment_id
                                    WHERE r.order_id = si.order_id AND r.order_item_seq = si.order_item_seq AND s.shipment_type = 'DELIVERY_TYPE.RESEND'
                                      AND s.original_shipment_id = si.shipment_id AND s.status <> 'SHIPMENT_STATUS.CANCELED')
                   AND NOT EXISTS (SELECT 1 FROM claim_item ci WHERE ci.order_id = si.order_id AND ci.order_item_seq = si.order_item_seq
                                      AND ci.status NOT IN ('CLAIM_ITEM_STATUS.WITHDRAWN', 'CLAIM_ITEM_STATUS.SENT_BACK'))
                 ORDER BY si.order_item_seq""").params(shipmentId, orderId).query().listOfRows();
    }

    private String claimFor(long shipmentId, String claimType) {
        return jdbc.sql("""
                SELECT MAX(c.claim_no) FROM claim c JOIN claim_item ci ON ci.claim_id = c.claim_id
                  JOIN shipment_item si ON si.order_id = ci.order_id AND si.order_item_seq = ci.order_item_seq
                 WHERE si.shipment_id = ? AND c.claim_type = ?""").params(shipmentId, claimType).query(String.class).optional().orElse(null);
    }

    /** 배송 문제 메모(처리 완료 기록): 누가 언제 무엇을 정했는지 주문 상세에 남겨요 */
    private void memo(long orderId, long deliveryId, String content, long adminId, String by) {
        jdbc.sql("""
                INSERT INTO order_admin_memo (order_id, memo_seq, target_delivery_id, memo_type, memo_content, written_by_admin_id, status,
                                              destroy_scheduled_at, created_by, updated_by)
                SELECT ?, IFNULL(MAX(memo_seq), 0) + 1, ?, 'MEMO_TYPE.DELIVERY_ISSUE', ?, ?, 'MEMO_STATUS.NA', NOW(3) + INTERVAL 3 YEAR, ?, ?
                  FROM order_admin_memo WHERE order_id = ?""")
                .params(orderId, deliveryId, ClaimService.cut(content, 1000), adminId, by, by, orderId).update();
    }

    private void run(ActiveAdmin admin, String fallback, java.util.function.Consumer<String> work) {
        String by = "ADMIN:" + admin.adminId();
        try {
            tx.executeWithoutResult(st -> {
                session.set(DbSession.ADMIN_ID, admin.adminId());
                work.accept(by);
            });
        } catch (DataAccessException e) {
            throw new BusinessRuleException(dbMessage(e, fallback));
        }
    }

}
