package com.fashionshop.order;

import static com.fashionshop.order.AdminOrderService.VIEW_ROLES;
import static com.fashionshop.order.AdminOrderService.code;
import static com.fashionshop.order.AdminOrderService.require;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.order.AdminOrderService.Page;
import com.fashionshop.order.AdminOrderService.Search;

/**
 * 전체 주문 조회 (카페24 "전체 주문 조회" 참고): 주문번호별 목록 + 주문 상세(상품·결제·환불·출고·클레임·메모·이력) + 관리자 메모.
 * 목록은 가린 이름만 보여요(개인정보는 고객 화면의 열람으로, AD-75).
 */
@Service
public class AdminOrderQueryService {

    /** 메모를 남길 수 있는 종류 (출고 보류·클레임은 각 화면에서) */
    static final Set<String> MEMO_TYPES = Set.of("INQUIRY", "COMPLAINT", "DELIVERY_ISSUE", "FRAUD_SUSPECT", "ETC");
    static final Set<String> CHANNELS = Set.of("NONE", "PHONE", "CHAT", "EMAIL", "QNA");

    private final JdbcClient jdbc;
    private final DbSession session;
    private final AdminOrderService orders;
    private final ClaimService claims;

    public AdminOrderQueryService(JdbcClient jdbc, DbSession session, AdminOrderService orders, ClaimService claims) {
        this.jdbc = jdbc;
        this.session = session;
        this.orders = orders;
        this.claims = claims;
    }

    public record OrderRow(String orderNo, LocalDateTime orderedAt, LocalDateTime paidAt, String ordererName, String orderName, long itemsTotal,
                           long finalAmount, String paymentMethod, String paymentStatus, String orderStatus, int notShipped, int shipping,
                           int delivered, int confirmed, int canceled, int exchanged, int returned, int openClaims, int openMemos) {
    }

    /**
     * status: ALL / PENDING(결제 대기) / PAID(결제 완료, 출고 전 있음) / SHIPPING / DELIVERED / CONFIRMED / CANCELED(취소 있음) / CLAIM(반품·교환 진행)
     * 기간 = 주문일, 검색 = 주문번호·휴대폰(AdminOrderService와 같은 규칙)
     */
    @Transactional(readOnly = true)
    public Page<OrderRow> list(ActiveAdmin admin, String status, Search s) {
        require(admin, VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        var k = orders.keyword(s, "o.created_at", false);
        String filter = switch (status == null ? "ALL" : status) {
            case "PENDING" -> " AND o.status = 'ORDER_STATUS.PENDING'";
            case "PAID" -> " AND " + has("'ORDER_ITEM_STATUS.PAID', 'ORDER_ITEM_STATUS.PREPARING'");
            case "SHIPPING" -> " AND " + has("'ORDER_ITEM_STATUS.SHIPPED'");
            case "DELIVERED" -> " AND " + has("'ORDER_ITEM_STATUS.DELIVERED', 'ORDER_ITEM_STATUS.EXCHANGED'");
            case "CONFIRMED" -> " AND " + has("'ORDER_ITEM_STATUS.CONFIRMED'");
            case "CANCELED" -> " AND (o.status IN ('ORDER_STATUS.PAID_CANCELED', 'ORDER_STATUS.CANCELED', 'ORDER_STATUS.EXPIRED') OR "
                    + has("'ORDER_ITEM_STATUS.CANCELED'") + ")";
            case "CLAIM" -> " AND EXISTS (SELECT 1 FROM claim c WHERE c.order_id = o.order_id AND c.status NOT IN ('CLAIM_STATUS.COMPLETED', 'CLAIM_STATUS.WITHDRAWN'))";
            default -> "";
        };
        String where = " WHERE 1 = 1" + filter + k.sql();
        long total = jdbc.sql("SELECT COUNT(*) FROM orders o" + where).params(k.params()).query(Long.class).single();
        String sort = "PAID_DESC".equals(s.sort()) ? "o.paid_at IS NULL, o.paid_at DESC, o.order_id DESC"
                : "AMOUNT_DESC".equals(s.sort()) ? "o.final_payment_amount DESC, o.order_id DESC" : "o.created_at DESC, o.order_id DESC";
        List<Object> params = new ArrayList<>(k.params());
        params.add(s.safeSize());
        params.add((s.safePage() - 1) * s.safeSize());
        List<OrderRow> rows = jdbc.sql("""
                SELECT o.order_no, o.created_at, o.paid_at, oo.orderer_name_masked, o.items_total_amount, o.final_payment_amount, o.status,
                       p.method_type, p.status AS pay_status,
                       (SELECT oi.product_name FROM order_item oi WHERE oi.order_id = o.order_id ORDER BY oi.order_item_seq LIMIT 1) AS first_name,
                       (SELECT COUNT(DISTINCT oi.sku_id) FROM order_item oi WHERE oi.order_id = o.order_id) AS kinds,
                       %s, %s, %s, %s, %s, %s, %s,
                       (SELECT COUNT(*) FROM claim c WHERE c.order_id = o.order_id AND c.status NOT IN ('CLAIM_STATUS.COMPLETED', 'CLAIM_STATUS.WITHDRAWN')) AS open_claims,
                       (SELECT COUNT(*) FROM order_admin_memo m WHERE m.order_id = o.order_id AND m.status = 'MEMO_STATUS.NEEDED') AS open_memos
                  FROM orders o JOIN order_orderer oo ON oo.order_id = o.order_id
                  LEFT JOIN payment p ON p.payment_id = (SELECT MAX(x.payment_id) FROM payment x WHERE x.order_id = o.order_id)
                """.formatted(cnt("'ORDER_ITEM_STATUS.PAID', 'ORDER_ITEM_STATUS.PREPARING'", "not_shipped"), cnt("'ORDER_ITEM_STATUS.SHIPPED'", "shipping"),
                        cnt("'ORDER_ITEM_STATUS.DELIVERED'", "delivered"), cnt("'ORDER_ITEM_STATUS.CONFIRMED'", "confirmed"),
                        cnt("'ORDER_ITEM_STATUS.CANCELED'", "canceled"), cnt("'ORDER_ITEM_STATUS.EXCHANGED'", "exchanged"),
                        cnt("'ORDER_ITEM_STATUS.RETURNED'", "returned"))
                + where + " ORDER BY " + sort + " LIMIT ? OFFSET ?")
                .params(params)
                .query((rs, i) -> new OrderRow(rs.getString("order_no"), ts(rs.getTimestamp("created_at")), ts(rs.getTimestamp("paid_at")),
                        rs.getString("orderer_name_masked"), AdminOrderService.orderName(rs.getString("first_name"), rs.getInt("kinds")),
                        rs.getLong("items_total_amount"), rs.getLong("final_payment_amount"), code(rs.getString("method_type")),
                        code(rs.getString("pay_status")), code(rs.getString("status")), rs.getInt("not_shipped"), rs.getInt("shipping"),
                        rs.getInt("delivered"), rs.getInt("confirmed"), rs.getInt("canceled"), rs.getInt("exchanged"), rs.getInt("returned"),
                        rs.getInt("open_claims"), rs.getInt("open_memos")))
                .list();
        return AdminOrderService.page(rows, s, total);
    }

    private static String has(String statuses) {
        return "EXISTS (SELECT 1 FROM order_item oi WHERE oi.order_id = o.order_id AND oi.status IN (" + statuses + "))";
    }

    private static String cnt(String statuses, String alias) {
        return "(SELECT COUNT(*) FROM order_item oi WHERE oi.order_id = o.order_id AND oi.status IN (" + statuses + ")) AS " + alias;
    }

    // ================================================================ 주문 상세

    public record Item(int seq, String productCode, String productName, String colorName, String sizeName, String skuCode, String imageUrl,
                       long listPrice, long salePrice, long couponAmount, long pointAmount, long paymentAmount, String status,
                       LocalDate shipDueDate, LocalDateTime deliveredAt, LocalDateTime autoConfirmAt) {
    }

    public record Payment(String pgOrderNo, String method, String status, long requestAmount, long canceledTotal, long cancelable,
                          LocalDateTime approvedAt, String failMessage) {
    }

    public record Refund(String refundNo, String type, String status, long total, LocalDateTime createdAt, LocalDateTime completedAt) {
    }

    public record Shipment(String shipmentNo, String type, String status, LocalDateTime instructedAt, LocalDateTime shippedAt, String deliveryNo,
                           String deliveryStatus, String trackingNo, LocalDateTime deliveredAt) {
    }

    public record Memo(int seq, String type, String channel, String content, String writer, String status, LocalDateTime createdAt,
                       String processor, LocalDateTime processedAt) {
    }

    public record HistoryRow(LocalDateTime at, int seq, String before, String after, String reasonType, String reason, String by) {
    }

    public record OrderDetail(String orderNo, String status, LocalDateTime orderedAt, LocalDateTime paidAt, String ordererName, String ordererPhone,
                              String recipientName, String recipientPhone, String zipCode, long itemsTotal, long couponDiscount, long pointUsed,
                              long shippingFee, long surchargeFee, long shippingDiscount, long finalAmount, List<Item> items, List<Payment> payments,
                              List<Refund> refunds, List<Shipment> shipments, List<ClaimService.ClaimInfo> claims, List<Memo> memos,
                              List<HistoryRow> history) {
    }

    @Transactional(readOnly = true)
    public OrderDetail detail(ActiveAdmin admin, String orderNo) {
        require(admin, VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        Map<String, Object> o = jdbc.sql("""
                SELECT o.*, oo.orderer_name_masked, oo.orderer_phone_masked, sa.recipient_name_masked, sa.recipient_phone_masked, sa.zip_code
                  FROM orders o JOIN order_orderer oo ON oo.order_id = o.order_id
                  LEFT JOIN order_shipping_address sa ON sa.order_id = o.order_id AND sa.is_current = 1
                 WHERE o.order_no = ?""").param(orderNo).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("주문을 찾을 수 없어요"));
        long orderId = ((Number) o.get("order_id")).longValue();
        List<Item> items = jdbc.sql("""
                SELECT order_item_seq, product_code, product_name, color_name, size_name, sku_code, image_url, list_price, sale_price,
                       coupon_allocated_amount, point_allocated_amount, payment_amount, status, ship_due_date, delivered_at, auto_confirm_at
                  FROM order_item WHERE order_id = ? ORDER BY order_item_seq""").param(orderId)
                .query((rs, i) -> new Item(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
                        rs.getString(7), rs.getLong(8), rs.getLong(9), rs.getLong(10), rs.getLong(11), rs.getLong(12), code(rs.getString(13)),
                        rs.getDate(14) == null ? null : rs.getDate(14).toLocalDate(), ts(rs.getTimestamp(15)), ts(rs.getTimestamp(16))))
                .list();
        List<Payment> payments = jdbc.sql("""
                SELECT pg_order_no, method_type, status, request_amount, canceled_total_amount, cancelable_amount, approved_at, fail_message
                  FROM payment WHERE order_id = ? ORDER BY payment_id""").param(orderId)
                .query((rs, i) -> new Payment(rs.getString(1), code(rs.getString(2)), code(rs.getString(3)), rs.getLong(4), rs.getLong(5), rs.getLong(6),
                        ts(rs.getTimestamp(7)), rs.getString(8)))
                .list();
        List<Refund> refunds = jdbc.sql("""
                SELECT refund_no, refund_type, status, refund_total_amount, created_at, completed_at FROM refund WHERE order_id = ? ORDER BY refund_id""")
                .param(orderId)
                .query((rs, i) -> new Refund(rs.getString(1), code(rs.getString(2)), code(rs.getString(3)), rs.getLong(4), ts(rs.getTimestamp(5)),
                        ts(rs.getTimestamp(6))))
                .list();
        List<Shipment> shipments = jdbc.sql("""
                SELECT s.shipment_no, s.shipment_type, s.status, s.created_at, s.shipped_at, d.delivery_no, d.status, d.tracking_no, d.delivered_at
                  FROM shipment s LEFT JOIN delivery d ON d.shipment_id = s.shipment_id WHERE s.order_id = ? ORDER BY s.shipment_id""").param(orderId)
                .query((rs, i) -> new Shipment(rs.getString(1), code(rs.getString(2)), code(rs.getString(3)), ts(rs.getTimestamp(4)),
                        ts(rs.getTimestamp(5)), rs.getString(6), code(rs.getString(7)), rs.getString(8), ts(rs.getTimestamp(9))))
                .list();
        List<Memo> memos = jdbc.sql("""
                SELECT m.memo_seq, m.memo_type, m.inquiry_channel_type, m.memo_content, w.admin_name, m.status, m.created_at, p.admin_name, m.processed_at
                  FROM order_admin_memo m JOIN admin w ON w.admin_id = m.written_by_admin_id LEFT JOIN admin p ON p.admin_id = m.processed_by_admin_id
                 WHERE m.order_id = ? ORDER BY m.memo_seq DESC""").param(orderId)
                .query((rs, i) -> new Memo(rs.getInt(1), code(rs.getString(2)), code(rs.getString(3)), rs.getString(4), rs.getString(5),
                        code(rs.getString(6)), ts(rs.getTimestamp(7)), rs.getString(8), ts(rs.getTimestamp(9))))
                .list();
        List<HistoryRow> history = jdbc.sql("""
                SELECT h.created_at, h.order_item_seq, h.before_status, h.after_status, cc.admin_code_name, h.change_reason, h.changed_by_type, a.admin_name
                  FROM order_item_status_history h LEFT JOIN common_code cc ON cc.code_id = h.change_reason_type
                  LEFT JOIN admin a ON a.admin_id = h.changed_by_id AND h.changed_by_type = 'ACTOR_TYPE.ADMIN'
                 WHERE h.order_id = ? ORDER BY h.created_at, h.order_item_seq, h.status_history_seq""").param(orderId)
                .query((rs, i) -> new HistoryRow(ts(rs.getTimestamp(1)), rs.getInt(2), code(rs.getString(3)), code(rs.getString(4)), rs.getString(5),
                        rs.getString(6), rs.getString(8) != null ? rs.getString(8) : actor(rs.getString(7))))
                .list();
        return new OrderDetail(orderNo, code((String) o.get("status")), (LocalDateTime) o.get("created_at"), (LocalDateTime) o.get("paid_at"),
                (String) o.get("orderer_name_masked"), (String) o.get("orderer_phone_masked"), (String) o.get("recipient_name_masked"),
                (String) o.get("recipient_phone_masked"), (String) o.get("zip_code"), n(o, "items_total_amount"), n(o, "coupon_discount_amount"),
                n(o, "point_used_amount"), n(o, "base_shipping_fee"), n(o, "surcharge_shipping_fee"), n(o, "shipping_discount_amount"),
                n(o, "final_payment_amount"), items, payments, refunds, shipments, claims.claimsOf(orderId), memos, history);
    }

    // ================================================================ 관리자 메모 (CS 상담 기록)

    public void addMemo(ActiveAdmin admin, String orderNo, String type, String channel, String content) {
        require(admin, VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 할 수 있어요");
        if (type == null || !MEMO_TYPES.contains(type)) throw new BusinessRuleException("메모 종류를 골라 주세요");
        String ch = channel == null || channel.isBlank() ? "NONE" : channel;
        if (!CHANNELS.contains(ch)) throw new BusinessRuleException("문의 경로가 올바르지 않아요");
        String text = content == null ? "" : content.strip();
        if (text.isEmpty()) throw new BusinessRuleException("메모 내용을 적어 주세요");
        if (text.length() > 2000) throw new BusinessRuleException("메모는 2000자까지 쓸 수 있어요");
        session.set(DbSession.ADMIN_ID, admin.adminId());
        String by = "ADMIN:" + admin.adminId();
        long orderId = jdbc.sql("SELECT order_id FROM orders WHERE order_no = ?").param(orderNo).query(Long.class).optional()
                .orElseThrow(() -> new BusinessRuleException("주문을 찾을 수 없어요"));
        jdbc.sql("""
                INSERT INTO order_admin_memo (order_id, memo_seq, memo_type, inquiry_channel_type, memo_content, written_by_admin_id, status,
                                              destroy_scheduled_at, created_by, updated_by)
                SELECT ?, IFNULL(MAX(memo_seq), 0) + 1, ?, ?, ?, ?, 'MEMO_STATUS.NEEDED', NOW(3) + INTERVAL 3 YEAR, ?, ?
                  FROM order_admin_memo WHERE order_id = ?""")
                .params(orderId, "MEMO_TYPE." + type, "INQUIRY_CHANNEL_TYPE." + ch, text, admin.adminId(), by, by, orderId).update();
    }

    /** 메모 처리 완료 (내용은 고치지 않아요: 기록이라서) */
    public void doneMemo(ActiveAdmin admin, String orderNo, int seq) {
        require(admin, VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 할 수 있어요");
        session.set(DbSession.ADMIN_ID, admin.adminId());
        int n = jdbc.sql("""
                UPDATE order_admin_memo m JOIN orders o ON o.order_id = m.order_id
                   SET m.status = 'MEMO_STATUS.DONE', m.processed_by_admin_id = ?, m.processed_at = NOW(3), m.updated_by = ?
                 WHERE o.order_no = ? AND m.memo_seq = ? AND m.status = 'MEMO_STATUS.NEEDED'""")
                .params(admin.adminId(), "ADMIN:" + admin.adminId(), orderNo, seq).update();
        if (n == 0) throw new BusinessRuleException("처리할 메모가 없어요(이미 처리됐어요)");
    }

    private static long n(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v == null ? 0 : ((Number) v).longValue();
    }

    private static String actor(String type) {
        return switch (type == null ? "" : type) {
            case "ACTOR_TYPE.CUSTOMER" -> "고객";
            case "ACTOR_TYPE.ADMIN" -> "관리자";
            default -> "시스템";
        };
    }

    private static LocalDateTime ts(java.sql.Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }
}
