package com.fashionshop.order;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.admin.AdminPermissions;
import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 판매 후 품절 취소 (IV-185, O-182, BN-108, RF-05).
 * 결제 뒤에 재고가 모자란 게 드러나면(파손·분실·전산 오차) 그 SKU를 예약한 주문 중 <b>결제가 늦은 주문부터</b> 모자란 수량만큼 취소해요.
 * 주문마다: 관리자 메모(판매 후 품절) → 출고 취소 → 품절 클레임(신청자·채널 = 시스템, 자동 승인) → 환불·결제 취소 → 환불 완료 때 예약 해제·쿠폰 복원(판매자 사유)
 * → 고객에게 품절 취소 알림.
 * 재고 수량 맞추기(등급 변경·폐기)는 기존 재고 조정(승인) 화면에서 해요 — 조정은 2인 승인이라 여기서 자동으로 하지 않아요
 */
@Service
public class SoldOutCancelService {

    private final JdbcClient jdbc;
    private final DbSession session;
    private final AdminOrderService orders;
    private final AdminPaymentCancelService cancels;
    private final OrderNotifier notifier;
    private final TransactionTemplate tx;

    public SoldOutCancelService(JdbcClient jdbc, DbSession session, AdminOrderService orders, AdminPaymentCancelService cancels,
                                OrderNotifier notifier, PlatformTransactionManager txm) {
        this.jdbc = jdbc;
        this.session = session;
        this.orders = orders;
        this.cancels = cancels;
        this.notifier = notifier;
        this.tx = new TransactionTemplate(txm);
    }

    public record Candidate(String orderNo, int orderItemSeq, java.time.LocalDateTime paidAt, String itemStatus) {
    }

    public record SoldOutResult(String skuCode, int requested, List<AdminPaymentCancelService.CancelResult> canceled, List<String> skipped) {
    }

    /** 미리 보기: 이 SKU를 예약한 출고 전 주문 상품(결제 늦은 순) */
    public List<Candidate> preview(ActiveAdmin admin, String skuCode) {
        require(admin);
        return candidates(skuId(skuCode), 50);
    }

    /** 실행: 결제가 늦은 주문 상품부터 count개 취소 */
    public SoldOutResult cancel(ActiveAdmin admin, String skuCode, int count, String reason) {
        require(admin);
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) throw new BusinessRuleException("품절 사유를 적어 주세요(예: 검수 중 파손 2개)");
        if (count < 1 || count > 50) throw new BusinessRuleException("취소할 수량은 1~50개예요");
        long skuId = skuId(skuCode);
        List<Candidate> picked = candidates(skuId, count);
        if (picked.isEmpty()) throw new BusinessRuleException("이 SKU를 예약한 출고 전 주문이 없어요");
        Map<String, List<Integer>> byOrder = new LinkedHashMap<>();
        for (Candidate c : picked) byOrder.computeIfAbsent(c.orderNo(), k -> new ArrayList<>()).add(c.orderItemSeq());
        String by = "ADMIN:" + admin.adminId();
        List<AdminPaymentCancelService.CancelResult> done = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (var e : byOrder.entrySet()) {
            RefundExecutor.Prepared p;
            try {
                p = tx.execute(st -> {
                    session.set(DbSession.ADMIN_ID, admin.adminId());
                    long orderId = cancels.lockPaidOrder(e.getKey());
                    String seqText = AdminPaymentCancelService.in(e.getValue());
                    memo(orderId, "[판매 후 품절] " + skuCode + " 재고 부족으로 상품 " + seqText + "번 취소: " + why, admin.adminId(), by);
                    // 그 물건이 담긴 출고(포장 완료까지)는 먼저 출고 취소
                    for (String s : jdbc.sql("""
                            SELECT DISTINCT s.shipment_no FROM shipment s JOIN shipment_item si ON si.shipment_id = s.shipment_id
                             WHERE s.order_id = ? AND si.order_item_seq IN (%s) AND si.status = 'SHIPMENT_ITEM_STATUS.WAITING'
                               AND s.status IN ('SHIPMENT_STATUS.INSTRUCTED', 'SHIPMENT_STATUS.PICKING', 'SHIPMENT_STATUS.PACKED')""".formatted(seqText))
                            .param(orderId).query(String.class).list()) {
                        orders.cancelOne(admin, s, "판매 후 품절: " + why);
                    }
                    RefundExecutor.Prepared prepared = cancels.cancelItems(orderId, e.getValue(), "SOLD_OUT", why, "판매 후 품절: " + why, "ADMIN",
                            admin.adminId(), by, "CLAIM_REQUESTER_TYPE.SYSTEM", "CLAIM_CHANNEL_TYPE.SYSTEM", "CANCEL_REASON_TYPE.ADMIN", "CLAIM_TYPE.SOLD_OUT");
                    long claimId = jdbc.sql("SELECT claim_id FROM claim WHERE claim_no = ?").param(prepared.claimNo()).query(Long.class).single();
                    notifier.claim(orderId, claimId, "SOLD_OUT_CANCEL", by);
                    return prepared;
                });
            } catch (BusinessRuleException | DataAccessException ex) {
                skipped.add(e.getKey() + ": " + (ex instanceof DataAccessException d ? AdminOrderService.dbMessage(d, "저장 실패") : ex.getMessage()));
                continue;
            }
            done.add(cancels.send(p, by));
        }
        notifier.dispatchPending(by);
        return new SoldOutResult(skuCode, count, done, skipped);
    }

    private List<Candidate> candidates(long skuId, int limit) {
        return jdbc.sql("""
                SELECT o.order_no, r.order_item_seq, o.paid_at, SUBSTRING_INDEX(oi.status, '.', -1)
                  FROM stock_reservation r JOIN orders o ON o.order_id = r.order_id
                  JOIN order_item oi ON oi.order_id = r.order_id AND oi.order_item_seq = r.order_item_seq
                 WHERE r.sku_id = ? AND r.status = 'RESERVATION_STATUS.RESERVED' AND r.reservation_purpose_type = 'RESERVATION_PURPOSE_TYPE.ORDER'
                   AND o.status = 'ORDER_STATUS.PAID' AND oi.status IN ('ORDER_ITEM_STATUS.PAID', 'ORDER_ITEM_STATUS.PREPARING')
                 ORDER BY o.paid_at DESC, o.order_id DESC, r.order_item_seq DESC
                 LIMIT ?""")
                .params(skuId, limit).query((rs, i) -> new Candidate(rs.getString(1), rs.getInt(2),
                        rs.getTimestamp(3) == null ? null : rs.getTimestamp(3).toLocalDateTime(), rs.getString(4)))
                .list();
    }

    private long skuId(String skuCode) {
        return jdbc.sql("SELECT sku_id FROM sku WHERE sku_code = ?").param(skuCode == null ? "" : skuCode.strip()).query(Long.class).optional()
                .orElseThrow(() -> new BusinessRuleException("SKU 코드를 찾을 수 없어요"));
    }

    private void memo(long orderId, String text, long adminId, String by) {
        jdbc.sql("""
                INSERT INTO order_admin_memo (order_id, memo_seq, memo_type, memo_content, written_by_admin_id, status, processed_by_admin_id, processed_at,
                                              destroy_scheduled_at, created_by, updated_by)
                SELECT ?, IFNULL(MAX(memo_seq), 0) + 1, 'MEMO_TYPE.SOLD_OUT_AFTER_SALE', ?, ?, 'MEMO_STATUS.DONE', ?, NOW(3), NOW(3) + INTERVAL 3 YEAR, ?, ?
                  FROM order_admin_memo WHERE order_id = ?""").params(orderId, ClaimService.cut(text, 2000), adminId, adminId, by, by, orderId).update();
    }

    private static void require(ActiveAdmin admin) {
        if (admin == null || !admin.can(AdminPermissions.PAYMENT_CANCEL)) throw new BusinessRuleException("판매 후 품절 취소는 결제 취소 권한이 있어야 해요");
    }
}
