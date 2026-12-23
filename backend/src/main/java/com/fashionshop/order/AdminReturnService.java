package com.fashionshop.order;

import static com.fashionshop.order.AdminOrderService.VIEW_ROLES;
import static com.fashionshop.order.AdminOrderService.code;
import static com.fashionshop.order.AdminOrderService.dbMessage;
import static com.fashionshop.order.AdminOrderService.require;
import static com.fashionshop.order.AdminOrderService.requiredReason;
import static com.fashionshop.order.ClaimService.num;
import static com.fashionshop.order.ClaimService.truthy;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.order.AdminOrderService.Page;
import com.fashionshop.order.AdminOrderService.Search;

/**
 * 관리자 반품·교환 관리 (카페24 "반품관리·교환관리·환불관리" 참고).
 *
 * 단계(탭): 회수 대기(송장 입력·수거) → 수거 완료(이동 중) → 도착·검수 → 승인 처리(환불·교환 출고) → 거절(이의 기간 → 반송) → 완료
 * - 도착: 반품 입고 + 입고 품목(물건마다) + 재고 원장 "반품 입고"(+1, 검수 대기 등급). 반품 입고에는 트리거가 없어서 원장을 여기서 써요
 * - 검수: 결과 → 등급(재판매 가능 = 정상, 판매자 하자 = 불량, 고객 훼손·다른 상품 = 보류, 우리 상품 아님 = 재고 아님). 원장 "검수 빼기 −1 / 더하기 +1"
 * - 판정: 승인·거절 + 확정 사유(귀책). 확정 사유를 바꾸거나 거절 → 승인은 사유 필수(T21이 판정 변경 이력을 남겨요)
 * - 처리: 반품 승인 → 환불(상품 금액 − 고객 사유 차감, {@link ReturnRefundCalculator}) → 토스 부분 취소 → 클레임 상품 환불 완료(T21 → 주문 상품 반품 완료)
 *         교환 승인 → 교환 출고 + 배송(배송 대기 화면에서 피킹·포장·송장·배송중 처리) → 교환품 배송 완료 = 교환 완료(T21 → 주문 상품 교환 완료)
 * - 거절: 거절 알림 + 7일 이의 기간(RF-117) → 회사 부담 반송 출고 → 배송 완료 = 반송 완료
 */
@Service
public class AdminReturnService {

    /** 반품 처리(회수·도착·검수): 최고 관리자·고객센터·물류센터 */
    static final String HANDLE_ROLES = com.fashionshop.admin.AdminPermissions.CLAIM_HANDLE;
    /** 판정·환불: 돈을 돌려주는 일이라 최고 관리자·고객센터 */
    static final String JUDGE_ROLES = com.fashionshop.admin.AdminPermissions.CLAIM_JUDGE;
    static final int OBJECTION_DAYS = 7;
    static final Map<String, String> GRADE = Map.of(
            "RESELLABLE", "STOCK_GRADE.NORMAL", "SELLER_DEFECT", "STOCK_GRADE.DEFECT",
            "CUSTOMER_DAMAGE", "STOCK_GRADE.HOLD", "WRONG_ITEM", "STOCK_GRADE.HOLD");

    private final JdbcClient jdbc;
    private final DbSession session;
    private final AdminOrderService orders;
    private final ClaimService claims;
    private final ReturnRefundCalculator calculator;
    private final RefundExecutor refunds;
    private final OrderNotifier notifier;
    private final TransactionTemplate tx;
    private final String carrierCode;

    public AdminReturnService(JdbcClient jdbc, DbSession session, AdminOrderService orders, ClaimService claims, ReturnRefundCalculator calculator,
                              RefundExecutor refunds, OrderNotifier notifier, PlatformTransactionManager txm,
                              @Value("${shop.shipping.carrier-code:CARRIER.CJ}") String carrierCode) {
        this.jdbc = jdbc;
        this.session = session;
        this.orders = orders;
        this.claims = claims;
        this.calculator = calculator;
        this.refunds = refunds;
        this.notifier = notifier;
        this.tx = new TransactionTemplate(txm);
        this.carrierCode = carrierCode;
    }

    // ================================================================ 목록

    public record ReturnRow(String claimNo, String action, String stage, String claimStatus, LocalDateTime requestedAt, String orderNo,
                            String ordererName, String orderName, int itemCount, String reasonName, boolean sellerFault,
                            String returnShipmentNo, String pickupStatus, String trackingNo, LocalDateTime arrivedAt, long quotedRefund,
                            String refundNo, String refundStatus, Long refundAmount, String itemStatuses, LocalDate objectionDue) {
    }

    public record StageCount(String stage, long count) {
    }

    /** 단계 판단 (클레임 상품 상태 기준, 가장 앞선 상품). PICKUP / COLLECTING / INSPECT / PROCESSING / REJECTED / DONE */
    static final String STAGE = """
            CASE
              WHEN c.status IN ('CLAIM_STATUS.COMPLETED', 'CLAIM_STATUS.WITHDRAWN') THEN 'DONE'
              WHEN EXISTS (SELECT 1 FROM claim_item x WHERE x.claim_id = c.claim_id AND x.status IN ('CLAIM_ITEM_STATUS.RECEIVED', 'CLAIM_ITEM_STATUS.PICKUP_WAIT', 'CLAIM_ITEM_STATUS.NOT_ARRIVED'))
                   THEN IF(rs.picked_up_at IS NULL, 'PICKUP', 'COLLECTING')
              WHEN EXISTS (SELECT 1 FROM claim_item x WHERE x.claim_id = c.claim_id AND x.status IN ('CLAIM_ITEM_STATUS.ARRIVED', 'CLAIM_ITEM_STATUS.INSPECTING')) THEN 'INSPECT'
              WHEN EXISTS (SELECT 1 FROM claim_item x WHERE x.claim_id = c.claim_id AND x.status IN ('CLAIM_ITEM_STATUS.APPROVED', 'CLAIM_ITEM_STATUS.EXCHANGE_SHIPPED')) THEN 'PROCESSING'
              WHEN EXISTS (SELECT 1 FROM claim_item x WHERE x.claim_id = c.claim_id AND x.status = 'CLAIM_ITEM_STATUS.REJECTED') THEN 'REJECTED'
              ELSE 'DONE' END""";

    /** action: RETURN(반품) / EXCHANGE(교환). stage: 위 단계 또는 ALL. 기간 = 신청일, 검색 = 클레임·주문·회수번호 앞부분 */
    @Transactional(readOnly = true)
    public Page<ReturnRow> list(ActiveAdmin admin, String action, String stage, Search s) {
        require(admin, VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        String act = "EXCHANGE".equals(action) ? "CLAIM_ITEM_ACTION_TYPE.EXCHANGE" : "CLAIM_ITEM_ACTION_TYPE.RETURN";
        StringBuilder where = new StringBuilder(" WHERE c.claim_type IN ('CLAIM_TYPE.RETURN_EXCHANGE', 'CLAIM_TYPE.BOUNCE_REFUND', 'CLAIM_TYPE.UNREQUESTED_RETURN') AND EXISTS (SELECT 1 FROM claim_item a WHERE a.claim_id = c.claim_id AND a.item_action_type = ?)");
        List<Object> params = new ArrayList<>(List.of(act));
        if (s.from() != null) { where.append(" AND c.requested_at >= ?"); params.add(s.from().atStartOfDay()); }
        if (s.to() != null) { where.append(" AND c.requested_at < ?"); params.add(s.to().plusDays(1).atStartOfDay()); }
        String k = s.keyword() == null ? "" : s.keyword().strip();
        if (!k.isEmpty()) {
            String like = k.replaceAll("[^A-Za-z0-9-]", "") + "%";
            where.append(" AND (c.claim_no LIKE ? OR o.order_no LIKE ? OR rs.return_shipment_no LIKE ? OR rs.tracking_no LIKE ?)");
            params.add(like); params.add(like); params.add(like); params.add(like);
        }
        String from = """
                 FROM claim c JOIN orders o ON o.order_id = c.order_id JOIN order_orderer oo ON oo.order_id = o.order_id
                 LEFT JOIN return_shipment rs ON rs.return_shipment_id = (SELECT MAX(ci.return_shipment_id) FROM claim_item ci WHERE ci.claim_id = c.claim_id)
                 LEFT JOIN refund r ON r.refund_id = (SELECT MAX(ri.refund_id) FROM refund_item ri WHERE ri.claim_id = c.claim_id)
                """ + where + " ";
        String stageFilter = stage == null || stage.isBlank() || stage.equals("ALL") ? "" : " AND (" + STAGE + ") = ?";
        List<Object> withStage = new ArrayList<>(params);
        if (!stageFilter.isEmpty()) withStage.add(stage);
        long total = jdbc.sql("SELECT COUNT(*)" + from + stageFilter).params(withStage).query(Long.class).single();
        List<Object> pageParams = new ArrayList<>(withStage);
        pageParams.add(s.safeSize());
        pageParams.add((s.safePage() - 1) * s.safeSize());
        List<ReturnRow> rows = jdbc.sql("""
                SELECT c.claim_no, c.status, c.requested_at, c.quoted_refund_amount, o.order_no, oo.orderer_name_masked, (%s) AS stage,
                       rs.return_shipment_no, rs.status AS rs_status, rs.tracking_no, rs.arrived_at, r.refund_no, r.status AS refund_status, r.refund_total_amount,
                       (SELECT oi.product_name FROM claim_item ci JOIN order_item oi ON oi.order_id = ci.order_id AND oi.order_item_seq = ci.order_item_seq
                         WHERE ci.claim_id = c.claim_id ORDER BY ci.claim_item_seq LIMIT 1) AS first_name,
                       (SELECT COUNT(*) FROM claim_item ci WHERE ci.claim_id = c.claim_id) AS cnt,
                       (SELECT cr.claim_reason_name FROM claim_item ci JOIN claim_reason cr ON cr.claim_reason_id = COALESCE(ci.confirmed_reason_id, ci.request_reason_id)
                         WHERE ci.claim_id = c.claim_id ORDER BY ci.claim_item_seq LIMIT 1) AS reason_name,
                       (SELECT cr.fault_type <> 'FAULT_TYPE.CUSTOMER' FROM claim_item ci JOIN claim_reason cr ON cr.claim_reason_id = COALESCE(ci.confirmed_reason_id, ci.request_reason_id)
                         WHERE ci.claim_id = c.claim_id ORDER BY ci.claim_item_seq LIMIT 1) AS seller,
                       (SELECT GROUP_CONCAT(SUBSTRING_INDEX(ci.status, '.', -1) ORDER BY ci.claim_item_seq) FROM claim_item ci WHERE ci.claim_id = c.claim_id) AS statuses,
                       (SELECT DATE(MIN(n.created_at)) + INTERVAL %d DAY FROM member_notification n WHERE n.claim_id = c.claim_id
                         AND n.notification_type = 'NOTIFICATION_TYPE.RETURN_REJECTED') AS objection_due
                """.formatted(STAGE, OBJECTION_DAYS) + from + stageFilter + " ORDER BY c.requested_at DESC, c.claim_id DESC LIMIT ? OFFSET ?")
                .params(pageParams)
                .query((rs, i) -> new ReturnRow(rs.getString("claim_no"), "EXCHANGE".equals(action) ? "EXCHANGE" : "RETURN", rs.getString("stage"),
                        code(rs.getString("status")), ts(rs.getTimestamp("requested_at")), rs.getString("order_no"), rs.getString("orderer_name_masked"),
                        rs.getString("first_name"), rs.getInt("cnt"), rs.getString("reason_name"), rs.getBoolean("seller"),
                        rs.getString("return_shipment_no"), code(rs.getString("rs_status")), rs.getString("tracking_no"), ts(rs.getTimestamp("arrived_at")),
                        rs.getLong("quoted_refund_amount"), rs.getString("refund_no"), code(rs.getString("refund_status")),
                        rs.getObject("refund_total_amount") == null ? null : rs.getLong("refund_total_amount"), rs.getString("statuses"),
                        rs.getDate("objection_due") == null ? null : rs.getDate("objection_due").toLocalDate()))
                .list();
        return AdminOrderService.page(rows, s, total);
    }

    /** 단계별 건수 (탭 숫자) */
    @Transactional(readOnly = true)
    public List<StageCount> counts(ActiveAdmin admin, String action) {
        require(admin, VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        String act = "EXCHANGE".equals(action) ? "CLAIM_ITEM_ACTION_TYPE.EXCHANGE" : "CLAIM_ITEM_ACTION_TYPE.RETURN";
        return jdbc.sql("""
                SELECT stage, COUNT(*) FROM (
                  SELECT (%s) AS stage FROM claim c
                    LEFT JOIN return_shipment rs ON rs.return_shipment_id = (SELECT MAX(ci.return_shipment_id) FROM claim_item ci WHERE ci.claim_id = c.claim_id)
                   WHERE c.claim_type IN ('CLAIM_TYPE.RETURN_EXCHANGE', 'CLAIM_TYPE.BOUNCE_REFUND', 'CLAIM_TYPE.UNREQUESTED_RETURN') AND EXISTS (SELECT 1 FROM claim_item a WHERE a.claim_id = c.claim_id AND a.item_action_type = ?)
                ) t GROUP BY stage""".formatted(STAGE)).param(act)
                .query((rs, i) -> new StageCount(rs.getString(1), rs.getLong(2))).list();
    }

    // ================================================================ 상세

    public record ItemDetail(int seq, int orderItemSeq, String productName, String option, String skuCode, long paymentAmount, String action,
                             String status, String requestReason, String confirmedReason, String confirmedReasonCode, boolean sellerFault,
                             String exchangeOption, boolean freeExchange, String judgment, LocalDateTime judgedAt, String judgedBy,
                             String inspectionResult, String inspectionMemo, String grade, LocalDateTime requestDeadline, LocalDate refundDueDate,
                             long quotedAmount, long refundedAmount) {
    }

    public record Attachment(int seq, Integer claimItemSeq, String type, String fileName, String uploadedBy, LocalDateTime createdAt) {
    }

    public record History(LocalDateTime at, String target, Integer claimItemSeq, String before, String after, String beforeReason, String afterReason,
                          String reason, String by) {
    }

    public record RefundLine(String type, String label, long amount) {
    }

    public record RefundSummary(String refundNo, String status, long total, LocalDateTime completedAt, List<RefundLine> lines) {
    }

    public record ReturnDetail(String claimNo, String claimType, String claimStatus, String stage, LocalDateTime requestedAt, String requester,
                               String channel, String detail, long quotedRefund, String orderNo, String ordererName, String returnShipmentNo,
                               String pickupStatus, String pickupPlace, String trackingNo, LocalDate pickupRequestedDate, LocalDateTime registeredAt,
                               LocalDateTime pickedUpAt, LocalDateTime arrivedAt, int pickupFailCount, String lastPickupFailReason,
                               String pickupAddress, String returnReceiptNo, String exchangeShipmentNo, String bounceShipmentNo,
                               LocalDate objectionDue, List<ItemDetail> items, List<Attachment> attachments, List<RefundSummary> refunds,
                               RefundPreview preview, List<History> history) {
    }

    /** 승인된(아직 환불 전) 반품 물건으로 지금 환불하면 얼마인지 */
    public record RefundPreview(long productTotal, long deductionTotal, long shippingRefund, long total, List<RefundLine> lines) {
    }

    @Transactional(readOnly = true)
    public ReturnDetail detail(ActiveAdmin admin, String claimNo) {
        require(admin, VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        Map<String, Object> c = jdbc.sql("""
                SELECT c.claim_id, c.claim_no, c.claim_type, c.status, c.requested_at, c.requester_type, c.channel_type, c.request_detail,
                       c.quoted_refund_amount, o.order_id, o.order_no, oo.orderer_name_masked, (%s) AS stage,
                       rs.return_shipment_no, rs.status AS rs_status, rs.pickup_place_type, rs.tracking_no, rs.pickup_requested_date, rs.registered_at,
                       rs.picked_up_at, rs.arrived_at, rs.pickup_fail_count, rs.last_pickup_fail_reason, rs.pickup_zip_code, rr.return_receipt_no,
                       (SELECT DATE(MIN(n.created_at)) + INTERVAL %d DAY FROM member_notification n WHERE n.claim_id = c.claim_id
                         AND n.notification_type = 'NOTIFICATION_TYPE.RETURN_REJECTED') AS objection_due
                  FROM claim c JOIN orders o ON o.order_id = c.order_id JOIN order_orderer oo ON oo.order_id = o.order_id
                  LEFT JOIN return_shipment rs ON rs.return_shipment_id = (SELECT MAX(ci.return_shipment_id) FROM claim_item ci WHERE ci.claim_id = c.claim_id)
                  LEFT JOIN return_receipt rr ON rr.return_shipment_id = rs.return_shipment_id
                 WHERE c.claim_no = ?""".formatted(STAGE, OBJECTION_DAYS)).param(claimNo).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("클레임을 찾을 수 없어요"));
        long claimId = num(c, "claim_id");
        long orderId = num(c, "order_id");
        List<ItemDetail> items = jdbc.sql("""
                SELECT ci.claim_item_seq, ci.order_item_seq, oi.product_name, CONCAT(oi.color_name, ' / ', oi.size_name) AS opt, oi.sku_code, oi.payment_amount,
                       ci.item_action_type, ci.status, rq.claim_reason_name AS rq_name, cf.claim_reason_name AS cf_name, cf.claim_reason_code AS cf_code,
                       COALESCE(cf.fault_type, rq.fault_type) <> 'FAULT_TYPE.CUSTOMER' AS seller,
                       CONCAT(xc.color_name, ' / ', xz.size_name) AS xopt, ci.is_free_exchange, ci.judgment_type, ci.judged_at, ja.admin_name,
                       ri.inspection_result_type, ri.inspection_memo, ri.after_grade_type, ci.request_deadline_at, ci.refund_due_date,
                       ci.quoted_item_refund_amount, ci.refunded_amount
                  FROM claim_item ci JOIN order_item oi ON oi.order_id = ci.order_id AND oi.order_item_seq = ci.order_item_seq
                  JOIN claim_reason rq ON rq.claim_reason_id = ci.request_reason_id
                  LEFT JOIN claim_reason cf ON cf.claim_reason_id = ci.confirmed_reason_id
                  LEFT JOIN sku xk ON xk.sku_id = ci.exchange_sku_id
                  LEFT JOIN product_color xpc ON xpc.product_color_id = xk.product_color_id LEFT JOIN color xc ON xc.color_id = xpc.color_id
                  LEFT JOIN size xz ON xz.size_id = xk.size_id
                  LEFT JOIN admin ja ON ja.admin_id = ci.judged_by_id
                  LEFT JOIN return_receipt_item ri ON ri.return_receipt_id = ci.return_receipt_id AND ri.return_receipt_item_seq = ci.return_receipt_item_seq
                 WHERE ci.claim_id = ? ORDER BY ci.claim_item_seq""").param(claimId)
                .query((rs, i) -> new ItemDetail(rs.getInt(1), rs.getInt(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getLong(6),
                        code(rs.getString(7)), code(rs.getString(8)), rs.getString(9), rs.getString(10), rs.getString(11), rs.getBoolean(12),
                        rs.getString(13), rs.getBoolean(14), code(rs.getString(15)), ts(rs.getTimestamp(16)), rs.getString(17), code(rs.getString(18)),
                        rs.getString(19), code(rs.getString(20)), ts(rs.getTimestamp(21)),
                        rs.getDate(22) == null ? null : rs.getDate(22).toLocalDate(), rs.getLong(23), rs.getLong(24)))
                .list();
        List<Attachment> attachments = jdbc.sql("""
                SELECT attachment_seq, claim_item_seq, attachment_type, original_file_name, uploaded_by_type, created_at
                  FROM claim_attachment WHERE claim_id = ? ORDER BY attachment_seq""").param(claimId)
                .query((rs, i) -> new Attachment(rs.getInt(1), (Integer) rs.getObject(2, Integer.class), code(rs.getString(3)), rs.getString(4),
                        code(rs.getString(5)), ts(rs.getTimestamp(6))))
                .list();
        List<RefundSummary> refundList = new ArrayList<>();
        for (var r : jdbc.sql("""
                SELECT DISTINCT r.refund_id, r.refund_no, r.status, r.refund_total_amount, r.completed_at FROM refund r JOIN refund_item ri ON ri.refund_id = r.refund_id
                 WHERE ri.claim_id = ? ORDER BY r.refund_id""").param(claimId).query().listOfRows()) {
            List<RefundLine> lines = jdbc.sql("""
                    SELECT ri.refund_item_type, COALESCE(ri.item_description, cc.admin_code_name), ri.item_amount FROM refund_item ri
                      JOIN common_code cc ON cc.code_id = ri.refund_item_type WHERE ri.refund_id = ? ORDER BY ri.refund_item_seq""")
                    .param(r.get("refund_id")).query((rs, i) -> new RefundLine(code(rs.getString(1)), rs.getString(2), rs.getLong(3))).list();
            refundList.add(new RefundSummary((String) r.get("refund_no"), code((String) r.get("status")), num(r, "refund_total_amount"),
                    (LocalDateTime) r.get("completed_at"), lines));
        }
        RefundPreview preview = null;
        Long rsId = jdbc.sql("SELECT MAX(return_shipment_id) FROM claim_item WHERE claim_id = ?").param(claimId).query(Long.class).optional().orElse(null);
        List<ReturnRefundCalculator.Item> approved = approvedReturnItems(claimId);
        if (!approved.isEmpty()) {
            ReturnRefundCalculator.Calc calc = calculator.calc(orderId, approved, rsId, otherActive(orderId, approved));
            preview = new RefundPreview(calc.productTotal(), calc.deductionTotal(), calc.shippingRefund(), calc.total(),
                    calc.lines().stream().map(l -> new RefundLine(l.type(), l.label(), l.amount())).toList());
        }
        List<History> history = jdbc.sql("""
                SELECT h.created_at, h.history_target_type, h.claim_item_seq, h.before_status, h.after_status, br.claim_reason_name, ar.claim_reason_name,
                       h.change_reason, h.changed_by_type, a.admin_name
                  FROM claim_status_history h LEFT JOIN claim_reason br ON br.claim_reason_id = h.before_reason_id
                  LEFT JOIN claim_reason ar ON ar.claim_reason_id = h.after_reason_id
                  LEFT JOIN admin a ON a.admin_id = h.changed_by_id AND h.changed_by_type = 'CLAIM_ACTOR_TYPE.ADMIN'
                 WHERE h.claim_id = ? ORDER BY h.history_seq""").param(claimId)
                .query((rs, i) -> new History(ts(rs.getTimestamp(1)), code(rs.getString(2)), (Integer) rs.getObject(3, Integer.class), code(rs.getString(4)),
                        code(rs.getString(5)), rs.getString(6), rs.getString(7), rs.getString(8),
                        rs.getString(10) != null ? rs.getString(10) : actorLabel(rs.getString(9))))
                .list();
        String exchangeShipment = jdbc.sql("""
                SELECT MAX(s.shipment_no) FROM shipment s JOIN shipment_item si ON si.shipment_id = s.shipment_id
                 WHERE si.claim_id = ? AND s.shipment_type = 'DELIVERY_TYPE.EXCHANGE'""").param(claimId).query(String.class).optional().orElse(null);
        String bounceShipment = jdbc.sql("""
                SELECT MAX(s.shipment_no) FROM shipment s JOIN shipment_item si ON si.shipment_id = s.shipment_id
                 WHERE si.claim_id = ? AND s.shipment_type = 'DELIVERY_TYPE.RETURN_BOUNCE'""").param(claimId).query(String.class).optional().orElse(null);
        return new ReturnDetail((String) c.get("claim_no"), code((String) c.get("claim_type")), code((String) c.get("status")), (String) c.get("stage"),
                (LocalDateTime) c.get("requested_at"), code((String) c.get("requester_type")), code((String) c.get("channel_type")),
                (String) c.get("request_detail"), num(c, "quoted_refund_amount"), (String) c.get("order_no"), (String) c.get("orderer_name_masked"),
                (String) c.get("return_shipment_no"), code((String) c.get("rs_status")), code((String) c.get("pickup_place_type")),
                (String) c.get("tracking_no"), c.get("pickup_requested_date") == null ? null : LocalDate.parse(c.get("pickup_requested_date").toString()),
                (LocalDateTime) c.get("registered_at"), (LocalDateTime) c.get("picked_up_at"), (LocalDateTime) c.get("arrived_at"),
                (int) num(c, "pickup_fail_count"), (String) c.get("last_pickup_fail_reason"),
                c.get("pickup_zip_code") == null ? null : "우편번호 " + c.get("pickup_zip_code") + " (주소는 개인정보 열람으로)",
                (String) c.get("return_receipt_no"), exchangeShipment, bounceShipment,
                c.get("objection_due") == null ? null : LocalDate.parse(c.get("objection_due").toString()),
                items, attachments, refundList, preview, history);
    }

    /** 첨부 사진 (고객 증빙·검수 사진) */
    @Transactional(readOnly = true)
    public byte[] attachment(ActiveAdmin admin, String claimNo, int seq) {
        require(admin, VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        String url = jdbc.sql("""
                SELECT a.file_url FROM claim_attachment a JOIN claim c ON c.claim_id = a.claim_id WHERE c.claim_no = ? AND a.attachment_seq = ?""")
                .params(claimNo, seq).query(String.class).optional().orElseThrow(() -> new BusinessRuleException("사진을 찾을 수 없어요"));
        return claims.readPhoto(url);
    }

    // ================================================================ 회수 (송장·수거·도착)

    /** 회수 접수: 택배사에 수거를 접수하고 회수 송장번호를 넣어요(택배사 연동 전이라 관리자 입력) */
    public void registerPickup(ActiveAdmin admin, String claimNo, String trackingNo) {
        require(admin, HANDLE_ROLES, "반품 처리는 최고 관리자·고객센터·물류센터 역할만 할 수 있어요");
        String no = trackingNo == null ? "" : trackingNo.trim().replaceAll("\\s", "");
        if (!no.matches("[0-9-]{8,30}")) throw new BusinessRuleException("송장번호는 숫자와 - 로 8~30자예요");
        run(admin, "회수 접수를 저장하지 못했어요", by -> {
            Locked l = lock(claimNo);
            String st = (String) l.rs().get("status");
            if (!List.of("RETURN_SHIPMENT_STATUS.WAITING", "RETURN_SHIPMENT_STATUS.FAILED", "RETURN_SHIPMENT_STATUS.REGISTERED").contains(st)) {
                throw new BusinessRuleException("수거 전 회수만 송장을 넣을 수 있어요");
            }
            try {
                jdbc.sql("""
                        UPDATE return_shipment SET status = 'RETURN_SHIPMENT_STATUS.REGISTERED', carrier_code = ?, tracking_no = ?, updated_by = ?
                         WHERE return_shipment_id = ?""").params(carrierCode, no, by, l.rsId()).update();
            } catch (DuplicateKeyException e) {
                throw new BusinessRuleException("이미 다른 회수·배송에 쓴 송장번호예요 (" + no + ")");
            }
            setClaimStatus(l.claimId(), "CLAIM_STATUS.COLLECTING", by, "회수 접수(송장 " + no + ")");
            if (!"RETURN_SHIPMENT_STATUS.REGISTERED".equals(st)) notifier.claim(l.orderId(), l.claimId(), "PICKUP_REGISTERED", by);
        });
        notifier.dispatchPending("ADMIN:" + admin.adminId());
    }

    /** 회수 실패(부재·상자 없음 등): 실패 횟수 +1, 다시 접수할 수 있어요. 3번 넘으면 고객에게 직접 발송을 안내해요 */
    public void pickupFailed(ActiveAdmin admin, String claimNo, String reason) {
        require(admin, HANDLE_ROLES, "반품 처리는 최고 관리자·고객센터·물류센터 역할만 할 수 있어요");
        String why = requiredReason(reason, "회수 실패 사유");
        run(admin, "회수 실패를 저장하지 못했어요", by -> {
            Locked l = lock(claimNo);
            if (!"RETURN_SHIPMENT_STATUS.REGISTERED".equals(l.rs().get("status"))) throw new BusinessRuleException("접수 완료된 회수만 실패로 바꿀 수 있어요");
            jdbc.sql("UPDATE return_shipment SET status = 'RETURN_SHIPMENT_STATUS.FAILED', last_pickup_fail_reason = ?, updated_by = ? WHERE return_shipment_id = ?")
                    .params(ClaimService.cut(why, 300), by, l.rsId()).update();
        });
    }

    /** 수거 완료: 택배사가 가져감. 이 뒤에는 고객이 철회할 수 없고(T21), 원래 출고 상품이 "회수 중"이 돼요(T11) */
    public void pickedUp(ActiveAdmin admin, String claimNo) {
        require(admin, HANDLE_ROLES, "반품 처리는 최고 관리자·고객센터·물류센터 역할만 할 수 있어요");
        run(admin, "수거 완료를 저장하지 못했어요", by -> {
            Locked l = lock(claimNo);
            if (!"RETURN_SHIPMENT_STATUS.REGISTERED".equals(l.rs().get("status"))) {
                throw new BusinessRuleException("회수 송장을 먼저 넣어 주세요(접수 완료 상태에서 수거 완료로 바꿔요)");
            }
            jdbc.sql("UPDATE return_shipment SET status = 'RETURN_SHIPMENT_STATUS.PICKED_UP', updated_by = ? WHERE return_shipment_id = ?")
                    .params(by, l.rsId()).update();
            setClaimStatus(l.claimId(), "CLAIM_STATUS.COLLECTING", by, "수거 완료");
        });
    }

    /**
     * 반품 센터 도착: 반품 입고(검수 기한 +2일) + 입고 품목(물건마다, 받은 SKU = 실제로 보냈던 SKU) + 재고 원장 "반품 입고" +1(검수 대기 등급).
     * 클레임 상품 "도착", 환급 기한 = 도착일 + 3영업일(⚠️ 검증 필요)
     */
    public void arrive(ActiveAdmin admin, String claimNo) {
        require(admin, HANDLE_ROLES, "반품 처리는 최고 관리자·고객센터·물류센터 역할만 할 수 있어요");
        run(admin, "도착 처리를 저장하지 못했어요", by -> {
            Locked l = lock(claimNo);
            String st = (String) l.rs().get("status");
            if (!List.of("RETURN_SHIPMENT_STATUS.PICKED_UP", "RETURN_SHIPMENT_STATUS.IN_TRANSIT").contains(st)) {
                throw new BusinessRuleException(st.equals("RETURN_SHIPMENT_STATUS.ARRIVED") ? "이미 도착 처리했어요" : "수거 완료된 회수만 도착 처리할 수 있어요");
            }
            jdbc.sql("UPDATE return_shipment SET status = 'RETURN_SHIPMENT_STATUS.ARRIVED', updated_by = ? WHERE return_shipment_id = ?")
                    .params(by, l.rsId()).update();
            long location = receiveLocation();
            String receiptNo = refunds.insertNumbered("RR", no -> jdbc.sql("""
                    INSERT INTO return_receipt (return_receipt_no, return_shipment_id, receive_location_id, inspection_due_at, created_by, updated_by)
                    VALUES (?, ?, ?, NOW(3) + INTERVAL 2 DAY, ?, ?)""").params(no, l.rsId(), location, by, by).update());
            long receiptId = jdbc.sql("SELECT return_receipt_id FROM return_receipt WHERE return_receipt_no = ?").param(receiptNo).query(Long.class).single();
            String due = refunds.refundDueDate("CURDATE()");
            int seq = 0;
            for (var ci : jdbc.sql("""
                    SELECT claim_item_seq, order_item_seq FROM claim_item
                     WHERE claim_id = ? AND return_shipment_id = ? AND status IN ('CLAIM_ITEM_STATUS.PICKUP_WAIT', 'CLAIM_ITEM_STATUS.NOT_ARRIVED')
                     ORDER BY claim_item_seq""").params(l.claimId(), l.rsId()).query().listOfRows()) {
                seq++;
                // 실제로 보냈던 물건 (회수 중인 출고 상품: 교환을 한 번 받았으면 교환품)
                Map<String, Object> sent = jdbc.sql("""
                        SELECT si.shipment_id, si.shipment_item_seq, si.shipped_sku_id FROM shipment_item si
                         WHERE si.order_id = ? AND si.order_item_seq = ? AND si.status IN ('SHIPMENT_ITEM_STATUS.RETURNING', 'SHIPMENT_ITEM_STATUS.SHIPPED', 'SHIPMENT_ITEM_STATUS.BOUNCED')
                         ORDER BY si.shipment_id DESC LIMIT 1""").params(l.orderId(), ci.get("order_item_seq")).query().listOfRows().stream().findFirst()
                        .orElseThrow(() -> new BusinessRuleException(ci.get("order_item_seq") + "번 상품의 출고 기록을 찾을 수 없어요"));
                jdbc.sql("""
                        INSERT INTO return_receipt_item (return_receipt_id, return_receipt_item_seq, original_shipment_id, original_shipment_item_seq,
                                                         received_sku_id, created_by, updated_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?)""")
                        .params(receiptId, seq, sent.get("shipment_id"), sent.get("shipment_item_seq"), sent.get("shipped_sku_id"), by, by).update();
                ledger(sent.get("shipped_sku_id"), location, "STOCK_GRADE.INSPECTION", "STOCK_MOVEMENT_TYPE.RETURN_RECEIPT", 1, receiptId, seq, by);
                session.set(DbSession.CLAIM_REASON, "반품 센터 도착 (" + receiptNo + ")");
                jdbc.sql("""
                        UPDATE claim_item SET status = 'CLAIM_ITEM_STATUS.ARRIVED', return_receipt_id = ?, return_receipt_item_seq = ?, refund_due_date = ?,
                               updated_by = ? WHERE claim_id = ? AND claim_item_seq = ?""")
                        .params(receiptId, seq, due, by, l.claimId(), ci.get("claim_item_seq")).update();
            }
            if (seq == 0) throw new BusinessRuleException("도착 처리할 상품이 없어요(모두 철회됐어요)");
            setClaimStatus(l.claimId(), "CLAIM_STATUS.INSPECTING", by, "반품 센터 도착");
        });
    }

    // ================================================================ 검수

    /**
     * 검수: 결과 → 등급. 원장 "검수 빼기"(검수 대기 −1) + "검수 더하기"(새 등급 +1). 우리 상품 아님이면 빼기만(재고 아님).
     * 판매자 하자·고객 훼손은 메모 필수(CHECK). 사진은 선택(검수 사진, 판정 뒤 수정 금지)
     */
    public void inspect(ActiveAdmin admin, String claimNo, int claimItemSeq, String result, String memo, byte[] photo, String photoName) {
        require(admin, HANDLE_ROLES, "반품 처리는 최고 관리자·고객센터·물류센터 역할만 할 수 있어요");
        if (result == null || !(GRADE.containsKey(result) || result.equals("NOT_OURS"))) throw new BusinessRuleException("검수 결과를 골라 주세요");
        String note = memo == null ? "" : memo.strip();
        if ((result.equals("SELLER_DEFECT") || result.equals("CUSTOMER_DAMAGE")) && note.isEmpty()) {
            throw new BusinessRuleException("판매자 하자·고객 훼손은 어떤 상태인지 메모를 남겨 주세요");
        }
        if (note.length() > 1000) throw new BusinessRuleException("메모는 1000자까지 쓸 수 있어요");
        String file = photo == null || photo.length == 0 ? null : claims.savePhoto(photo);
        try {
            run(admin, "검수를 저장하지 못했어요", by -> {
                Locked l = lock(claimNo);
                Map<String, Object> ci = item(l.claimId(), claimItemSeq);
                String st = (String) ci.get("status");
                if (!st.equals("CLAIM_ITEM_STATUS.ARRIVED")) {
                    throw new BusinessRuleException(st.equals("CLAIM_ITEM_STATUS.INSPECTING") ? "이미 검수한 상품이에요" : "도착한 상품만 검수할 수 있어요");
                }
                long receiptId = num(ci, "return_receipt_id");
                int receiptSeq = (int) num(ci, "return_receipt_item_seq");
                Map<String, Object> rr = jdbc.sql("""
                        SELECT ri.received_sku_id, r.receive_location_id FROM return_receipt_item ri JOIN return_receipt r ON r.return_receipt_id = ri.return_receipt_id
                         WHERE ri.return_receipt_id = ? AND ri.return_receipt_item_seq = ? FOR UPDATE""").params(receiptId, receiptSeq).query().singleRow();
                String grade = GRADE.get(result);
                jdbc.sql("""
                        UPDATE return_receipt_item SET inspection_result_type = ?, inspection_memo = ?, inspected_by_id = ?, after_grade_type = ?, graded_at = NOW(3),
                               status = ?, updated_by = ? WHERE return_receipt_id = ? AND return_receipt_item_seq = ?""")
                        .params("INSPECTION_RESULT_TYPE." + result, note.isEmpty() ? null : note, admin.adminId(), grade,
                                grade == null ? "RETURN_RECEIPT_ITEM_STATUS.NOT_STOCK" : "RETURN_RECEIPT_ITEM_STATUS.GRADED", by, receiptId, receiptSeq)
                        .update();
                Object sku = rr.get("received_sku_id");
                Object loc = rr.get("receive_location_id");
                ledger(sku, loc, "STOCK_GRADE.INSPECTION", "STOCK_MOVEMENT_TYPE.RETURN_INSPECT_OUT", -1, receiptId, receiptSeq, by);
                if (grade != null) ledger(sku, loc, grade, "STOCK_MOVEMENT_TYPE.RETURN_INSPECT_IN", 1, receiptId, receiptSeq, by);
                // 반품 입고: 모두 끝나면 등급 처리 완료, 아니면 검수 중
                long waiting = jdbc.sql("SELECT COUNT(*) FROM return_receipt_item WHERE return_receipt_id = ? AND status = 'RETURN_RECEIPT_ITEM_STATUS.WAITING'")
                        .param(receiptId).query(Long.class).single();
                jdbc.sql("""
                        UPDATE return_receipt SET status = ?, inspected_at = IF(? = 0, NOW(3), inspected_at), updated_by = ? WHERE return_receipt_id = ?""")
                        .params(waiting == 0 ? "RETURN_RECEIPT_STATUS.GRADED" : "RETURN_RECEIPT_STATUS.INSPECTING", waiting, by, receiptId).update();
                session.set(DbSession.CLAIM_REASON, "검수: " + result);
                jdbc.sql("UPDATE claim_item SET status = 'CLAIM_ITEM_STATUS.INSPECTING', updated_by = ? WHERE claim_id = ? AND claim_item_seq = ?")
                        .params(by, l.claimId(), claimItemSeq).update();
                if (file != null) {
                    jdbc.sql("""
                            INSERT INTO claim_attachment (claim_id, attachment_seq, claim_item_seq, attachment_type, file_url, original_file_name, uploaded_by_type,
                                                          created_by, updated_by)
                            SELECT ?, IFNULL(MAX(attachment_seq), 0) + 1, ?, 'ATTACHMENT_TYPE.INSPECTION', ?, ?, 'ACTOR_TYPE.ADMIN', ?, ?
                              FROM claim_attachment WHERE claim_id = ?""")
                            .params(l.claimId(), claimItemSeq, "claim-photo:" + file, ClaimService.cut(photoName, 255), by, by, l.claimId()).update();
                }
            });
        } catch (RuntimeException e) {
            if (file != null) claims.deletePhoto(file);
            throw e;
        }
    }

    // ================================================================ 판정

    /**
     * 판정: APPROVE / REJECT + 확정 사유 코드(비우면 신청 사유). 거절 → 승인(이의 인용)과 확정 사유 변경은 사유 필수(T21 판정 변경 이력).
     * 거절하면 반품 거절 알림 → 이의 기한 = 알림 + 7일
     */
    public void judge(ActiveAdmin admin, String claimNo, int claimItemSeq, String decision, String reasonCode, String memo) {
        require(admin, JUDGE_ROLES, "판정은 최고 관리자·고객센터 역할만 할 수 있어요");
        if (!"APPROVE".equals(decision) && !"REJECT".equals(decision)) throw new BusinessRuleException("승인인지 거절인지 골라 주세요");
        String note = memo == null ? "" : memo.strip();
        run(admin, "판정을 저장하지 못했어요", by -> {
            Locked l = lock(claimNo);
            Map<String, Object> ci = item(l.claimId(), claimItemSeq);
            String st = (String) ci.get("status");
            boolean reopen = st.equals("CLAIM_ITEM_STATUS.REJECTED");
            if (!(st.equals("CLAIM_ITEM_STATUS.INSPECTING") || st.equals("CLAIM_ITEM_STATUS.ARRIVED") || (reopen && decision.equals("APPROVE")))) {
                throw new BusinessRuleException(reopen ? "이미 거절한 상품이에요(승인으로 바꿀 때만 다시 판정해요)" : "도착·검수한 상품만 판정할 수 있어요");
            }
            if (reopen && bounceStarted(l.claimId(), claimItemSeq)) throw new BusinessRuleException("이미 반송을 시작해서 판정을 바꿀 수 없어요");
            long requestReason = num(ci, "request_reason_id");
            Long current = ci.get("confirmed_reason_id") == null ? null : num(ci, "confirmed_reason_id");
            // 반송 뒤 환불은 반송 사유에서, 반품·교환은 반품·교환 사유에서 골라요
            boolean bounce = "CLAIM_TYPE.BOUNCE_REFUND".equals(jdbc.sql("SELECT claim_type FROM claim WHERE claim_id = ?").param(l.claimId())
                    .query(String.class).single());
            String actionType = bounce ? "CLAIM_ACTION_TYPE.BOUNCE_REFUND" : "CLAIM_ACTION_TYPE.RETURN_EXCHANGE";
            long confirmed = reasonCode == null || reasonCode.isBlank() ? (current != null ? current : requestReason)
                    : jdbc.sql("SELECT claim_reason_id FROM claim_reason WHERE claim_reason_code = ? AND applicable_action_type = ?")
                            .params(reasonCode, actionType).query(Long.class).optional().orElseThrow(() -> new BusinessRuleException("확정 사유를 찾을 수 없어요"));
            if (bounce) {
                // 반송은 돌아온 물건이라 거절(고객에게 다시 보냄)이 없어요. 귀책(DL-156)을 먼저 확정해야 환불 금액이 정해져요
                if (decision.equals("REJECT")) throw new BusinessRuleException("반송은 거절할 수 없어요. 귀책(고객 사유 / 택배사·판매자 사유)을 골라 승인해 주세요");
                String code = jdbc.sql("SELECT claim_reason_code FROM claim_reason WHERE claim_reason_id = ?").param(confirmed).query(String.class).single();
                if (code.equals("BOUNCE_PENDING")) throw new BusinessRuleException("귀책을 먼저 확정해 주세요(고객 사유 / 택배사·판매자 사유)");
            }
            boolean changed = (current != null && current != confirmed) || reopen || (current == null && confirmed != requestReason);
            if (changed && note.isEmpty()) {
                throw new BusinessRuleException(reopen ? "거절을 승인으로 바꾸는 이유(이의 인용 내용)를 적어 주세요"
                        : bounce ? "귀책 판단 근거를 적어 주세요(예: 택배사 반송 사유 '수취 거부' 확인)" : "신청 사유와 다르게 확정하는 이유를 적어 주세요");
            }
            boolean exchange = "CLAIM_ITEM_ACTION_TYPE.EXCHANGE".equals(ci.get("item_action_type"));
            boolean confirmedSeller = !"FAULT_TYPE.CUSTOMER".equals(jdbc.sql("SELECT fault_type FROM claim_reason WHERE claim_reason_id = ?")
                    .param(confirmed).query(String.class).single());
            if (decision.equals("APPROVE") && exchange && !confirmedSeller && !truthy(ci.get("is_free_exchange"))) {
                throw new BusinessRuleException("고객 사유 교환은 사이즈 무료 교환만 승인할 수 있어요(유료 교환 없음)");
            }
            session.set(DbSession.CLAIM_REASON, note.isEmpty() ? (decision.equals("APPROVE") ? "검수 승인" : "검수 거절") : ClaimService.cut(note, 500));
            jdbc.sql("""
                    UPDATE claim_item SET judgment_type = ?, judged_at = NOW(3), judged_by_id = ?, confirmed_reason_id = ?, status = ?, updated_by = ?
                     WHERE claim_id = ? AND claim_item_seq = ?""")
                    .params(decision.equals("APPROVE") ? "JUDGMENT_TYPE.APPROVED" : "JUDGMENT_TYPE.REJECTED", admin.adminId(), confirmed,
                            decision.equals("APPROVE") ? "CLAIM_ITEM_STATUS.APPROVED" : "CLAIM_ITEM_STATUS.REJECTED", by, l.claimId(), claimItemSeq)
                    .update();
            if (decision.equals("REJECT")) {
                long sent = jdbc.sql("""
                        SELECT COUNT(*) FROM member_notification WHERE claim_id = ? AND notification_type = 'NOTIFICATION_TYPE.RETURN_REJECTED'""")
                        .param(l.claimId()).query(Long.class).single();
                if (sent == 0) notifier.claim(l.orderId(), l.claimId(), "RETURN_REJECTED", by);
            }
            setClaimStatus(l.claimId(), "CLAIM_STATUS.PROCESSING", by, "판정");
        });
        notifier.dispatchPending("ADMIN:" + admin.adminId());
    }

    // ================================================================ 처리: 환불 · 교환 출고

    public record ProcessResult(String claimNo, String refundNo, long refundAmount, String refundResult, String exchangeShipmentNo, String message) {
    }

    /**
     * 승인된 물건 처리: 반품 → 환불(토스 부분 취소, 거래 밖에서 보내요) / 교환 → 교환 출고 지시(배송 대기 화면으로).
     * 교환 출고는 원래 물건이 수거된 뒤에만 만들 수 있어요(같은 주문 상품의 출고 상품은 대기·출고 상태 1개뿐, uk_shipment_item_1)
     */
    public ProcessResult process(ActiveAdmin admin, String claimNo) {
        require(admin, JUDGE_ROLES, "환불·교환 처리는 최고 관리자·고객센터 역할만 할 수 있어요");
        String by = "ADMIN:" + admin.adminId();
        record Step(RefundExecutor.Prepared refund, String exchangeShipment) {
        }
        Step step;
        try {
            step = tx.execute(st -> {
                session.set(DbSession.ADMIN_ID, admin.adminId());
                Locked l = lock(claimNo);
                String exchangeNo = shipExchanges(l, by);
                RefundExecutor.Prepared p = refundReturns(l, admin.adminId(), by);
                if (exchangeNo == null && p == null) throw new BusinessRuleException("처리할 승인 상품이 없어요(환불·교환 출고가 이미 끝났거나 판정 전이에요)");
                return new Step(p, exchangeNo);
            });
        } catch (DataAccessException e) {
            throw new BusinessRuleException(dbMessage(e, "처리를 저장하지 못했어요"));
        }
        String refundResult = null;
        String message;
        if (step.refund() != null) {
            RefundExecutor.Outcome r = refunds.send(step.refund(), by);
            refundResult = r.result();
            if ("DONE".equals(r.result())) {
                tx.executeWithoutResult(st -> notifier.claim(step.refund().orderId(),
                        jdbc.sql("SELECT claim_id FROM claim WHERE claim_no = ?").param(claimNo).query(Long.class).single(), "REFUND_DONE", by));
                notifier.dispatchPending(by);
            }
            message = switch (r.result()) {
                case "DONE" -> step.refund().amount() + "원 환불했어요" + (step.refund().done() ? "(차감 뒤 0원이라 결제 취소 없이 끝났어요)" : "(결제 부분 취소)");
                case "FAILED" -> "토스가 취소를 거절했어요: " + r.tossMessage() + ". 결제 확인 화면에서 다시 시도할 수 있어요";
                case "ACCOUNT_WAIT" -> "토스로 바로 취소할 수 없는 결제라 직접 송금으로 환불해요. 고객에게 계좌를 요청했어요(결제 확인 화면 > 직접 송금)";
                default -> "토스 응답이 없어 결과를 모르는 상태예요. 결제 확인 화면에서 다시 확인해 주세요";
            };
        } else {
            message = "교환 출고를 지시했어요. 배송 대기 화면에서 피킹·포장·송장·배송중 처리를 해 주세요";
        }
        if (step.refund() != null && step.exchangeShipment() != null) message += " / 교환 출고 " + step.exchangeShipment() + "도 지시했어요";
        return new ProcessResult(claimNo, step.refund() == null ? null : step.refund().refundNo(), step.refund() == null ? 0 : step.refund().amount(),
                refundResult, step.exchangeShipment(), message);
    }

    /** 승인된 반품 물건(환불 전)으로 환불을 만들고 결제 취소 요청까지. 없으면 null */
    private RefundExecutor.Prepared refundReturns(Locked l, long adminId, String by) {
        List<ReturnRefundCalculator.Item> items = approvedReturnItems(l.claimId());
        if (items.isEmpty()) return null;
        long open = jdbc.sql("""
                SELECT COUNT(*) FROM refund r WHERE r.order_id = ? AND r.status IN ('REFUND_STATUS.EXECUTING', 'REFUND_STATUS.FAILED', 'REFUND_STATUS.PARTIAL_FAILED')""")
                .param(l.orderId()).query(Long.class).single();
        if (open > 0) throw new BusinessRuleException("이 주문에 끝나지 않은 환불이 있어요. 결제 확인 화면에서 먼저 정리해 주세요");
        Long rsId = l.rsId();
        ReturnRefundCalculator.Calc calc = calculator.calc(l.orderId(), items, rsId, otherActive(l.orderId(), items));
        Map<String, Object> due = jdbc.sql("""
                SELECT MIN(ci.refund_due_date) AS due, DATE(MIN(rs.arrived_at)) AS base FROM claim_item ci LEFT JOIN return_shipment rs ON rs.return_shipment_id = ci.return_shipment_id
                 WHERE ci.claim_id = ? AND ci.status = 'CLAIM_ITEM_STATUS.APPROVED'""").param(l.claimId()).query().singleRow();
        String refundNo = refunds.insertNumbered("R", no -> jdbc.sql("""
                INSERT INTO refund (refund_no, order_id, refund_type, due_base_date, refund_due_date, status, status_changed_at, created_by, updated_by)
                VALUES (?, ?, 'REFUND_TYPE.CLAIM_REFUND', ?, ?, 'REFUND_STATUS.CALCULATING', NOW(3), ?, ?)""")
                .params(no, l.orderId(), due.get("base"), due.get("due"), by, by).update());
        long refundId = jdbc.sql("SELECT refund_id FROM refund WHERE refund_no = ?").param(refundNo).query(Long.class).single();
        for (ReturnRefundCalculator.Line line : calc.lines()) {
            jdbc.sql("""
                    INSERT INTO refund_item (refund_id, refund_item_seq, order_id, refund_item_type, item_amount, claim_id, claim_item_seq,
                                             deduction_return_shipment_id, coupon_use_seq, item_description, created_by, updated_by)
                    VALUES (?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(refundId, l.orderId(), "REFUND_ITEM_TYPE." + line.type(), line.amount(),
                            line.claimItemSeq() == null ? null : l.claimId(), line.claimItemSeq(),
                            line.type().equals("RETURN_FEE_DEDUCT") || line.type().equals("BOUNCE_FEE_DEDUCT") ? rsId : null, line.couponUseSeq(), line.label(), by, by)
                    .update();
        }
        long total = jdbc.sql("SELECT refund_total_amount FROM refund WHERE refund_id = ?").param(refundId).query(Long.class).single();
        if (total != calc.total()) throw new IllegalStateException("환불 총액(" + total + ")이 계산(" + calc.total() + ")과 달라요");
        setClaimStatus(l.claimId(), "CLAIM_STATUS.PROCESSING", by, "환불 실행");
        String kind = "CLAIM_TYPE.BOUNCE_REFUND".equals(jdbc.sql("SELECT claim_type FROM claim WHERE claim_id = ?").param(l.claimId())
                .query(String.class).single()) ? "반송 환불 " : "반품 환불 ";
        return refunds.requestCancel(l.orderId(), refundId, (String) l.claim().get("claim_no"), kind + l.claim().get("claim_no"),
                "CANCEL_REASON_TYPE.CLAIM_REFUND", "ADMIN", adminId, by);
    }

    /** 승인된 교환 물건으로 교환 출고(배송 대기). 없으면 null */
    private String shipExchanges(Locked l, String by) {
        List<Map<String, Object>> items = jdbc.sql("""
                SELECT ci.claim_item_seq, ci.order_item_seq, ci.exchange_sku_id, ci.exchange_reservation_id, r.stock_location_id, r.status AS r_status
                  FROM claim_item ci JOIN stock_reservation r ON r.stock_reservation_id = ci.exchange_reservation_id
                 WHERE ci.claim_id = ? AND ci.status = 'CLAIM_ITEM_STATUS.APPROVED' AND ci.item_action_type = 'CLAIM_ITEM_ACTION_TYPE.EXCHANGE'
                   AND NOT EXISTS (SELECT 1 FROM shipment_item si JOIN shipment s ON s.shipment_id = si.shipment_id
                                    WHERE si.claim_id = ci.claim_id AND si.claim_item_seq = ci.claim_item_seq AND s.status <> 'SHIPMENT_STATUS.CANCELED')
                 ORDER BY ci.claim_item_seq""").param(l.claimId()).query().listOfRows();
        if (items.isEmpty()) return null;
        if (l.rs().get("picked_up_at") == null) throw new BusinessRuleException("원래 상품을 수거한 뒤에 교환품을 보낼 수 있어요");
        long location = num(items.get(0), "stock_location_id");
        // 원래 출고·배송 (교환품이 어떤 출고를 대신하는지)
        Map<String, Object> orig = jdbc.sql("""
                SELECT si.shipment_id, d.delivery_id FROM shipment_item si JOIN delivery d ON d.shipment_id = si.shipment_id
                 WHERE si.order_id = ? AND si.order_item_seq = ? AND si.status = 'SHIPMENT_ITEM_STATUS.RETURNING' ORDER BY si.shipment_id DESC LIMIT 1""")
                .params(l.orderId(), items.get(0).get("order_item_seq")).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("원래 출고 상품이 회수 중이 아니에요. 수거 완료를 먼저 처리해 주세요"));
        String shipmentNo = orders.insertShipment(l.orderId(), location, orders.currentRound(), by, "DELIVERY_TYPE.EXCHANGE", num(orig, "shipment_id"), null);
        long shipmentId = jdbc.sql("SELECT shipment_id FROM shipment WHERE shipment_no = ?").param(shipmentNo).query(Long.class).single();
        int seq = 0;
        for (var it : items) {
            if (!"RESERVATION_STATUS.RESERVED".equals(it.get("r_status"))) {
                throw new BusinessRuleException(it.get("claim_item_seq") + "번 교환 상품의 재고 예약이 없어요. 재고를 확인해 주세요");
            }
            jdbc.sql("""
                    INSERT INTO shipment_item (shipment_id, shipment_item_seq, order_id, order_item_seq, shipped_sku_id, stock_reservation_id, claim_id,
                                               claim_item_seq, pick_location_id, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(shipmentId, ++seq, l.orderId(), it.get("order_item_seq"), it.get("exchange_sku_id"), it.get("exchange_reservation_id"),
                            l.claimId(), it.get("claim_item_seq"), num(it, "stock_location_id"), by, by).update();
        }
        orders.insertDelivery(l.orderId(), shipmentId, by, "DELIVERY_TYPE.EXCHANGE", num(orig, "delivery_id"));
        setClaimStatus(l.claimId(), "CLAIM_STATUS.PROCESSING", by, "교환 출고 지시 " + shipmentNo);
        return shipmentNo;
    }

    // ================================================================ 반송 (거절된 물건)

    /**
     * 거절된 물건을 회사 부담으로 돌려보내요(반품 반송 출고 → 배송 대기 화면). 이의 기한(거절 알림 + 7일)이 지나고
     * 처리 필요 이의 메모(클레임·환불 메모)가 없을 때만(RF-40, RF-117)
     */
    public String sendBack(ActiveAdmin admin, String claimNo) {
        require(admin, JUDGE_ROLES, "반송은 최고 관리자·고객센터 역할만 할 수 있어요");
        String by = "ADMIN:" + admin.adminId();
        try {
            return tx.execute(st -> {
                session.set(DbSession.ADMIN_ID, admin.adminId());
                Locked l = lock(claimNo);
                LocalDate due = jdbc.sql("""
                        SELECT DATE(MIN(created_at)) + INTERVAL %d DAY FROM member_notification WHERE claim_id = ?
                           AND notification_type = 'NOTIFICATION_TYPE.RETURN_REJECTED'""".formatted(OBJECTION_DAYS))
                        .param(l.claimId()).query(LocalDate.class).optional().orElse(null);
                if (due == null) throw new BusinessRuleException("반품 거절 알림이 없어요");
                if (!LocalDate.now().isAfter(due)) throw new BusinessRuleException("이의 기한(" + due + ")이 지나야 반송할 수 있어요");
                long dispute = jdbc.sql("""
                        SELECT COUNT(*) FROM order_admin_memo WHERE order_id = ? AND memo_type IN ('MEMO_TYPE.CLAIM_REFUND', 'MEMO_TYPE.COMPLAINT')
                           AND status = 'MEMO_STATUS.NEEDED'""").param(l.orderId()).query(Long.class).single();
                if (dispute > 0) throw new BusinessRuleException("처리 필요인 클레임·불만 메모가 있어요. 이의를 먼저 정리해 주세요");
                List<Map<String, Object>> items = jdbc.sql("""
                        SELECT ci.claim_item_seq, ci.order_item_seq, ci.return_receipt_id, ci.return_receipt_item_seq, ri.received_sku_id, ri.after_grade_type,
                               ri.original_shipment_id, r.receive_location_id
                          FROM claim_item ci JOIN return_receipt_item ri ON ri.return_receipt_id = ci.return_receipt_id AND ri.return_receipt_item_seq = ci.return_receipt_item_seq
                          JOIN return_receipt r ON r.return_receipt_id = ri.return_receipt_id
                         WHERE ci.claim_id = ? AND ci.status = 'CLAIM_ITEM_STATUS.REJECTED'
                           AND NOT EXISTS (SELECT 1 FROM shipment_item si JOIN shipment s ON s.shipment_id = si.shipment_id
                                            WHERE si.claim_id = ci.claim_id AND si.claim_item_seq = ci.claim_item_seq AND s.status <> 'SHIPMENT_STATUS.CANCELED')
                         ORDER BY ci.claim_item_seq""").param(l.claimId()).query().listOfRows();
                if (items.isEmpty()) throw new BusinessRuleException("반송할 거절 상품이 없어요");
                for (var it : items) {
                    if (it.get("after_grade_type") == null) throw new BusinessRuleException("검수 결과가 '우리 상품 아님'인 물건은 반송 출고로 보낼 수 없어요(고객센터 처리)");
                }
                long location = num(items.get(0), "receive_location_id");
                String no = orders.insertShipment(l.orderId(), location, orders.currentRound(), by, "DELIVERY_TYPE.RETURN_BOUNCE",
                        num(items.get(0), "original_shipment_id"), "RETURN_BACK_REASON_TYPE.REJECTED");
                long shipmentId = jdbc.sql("SELECT shipment_id FROM shipment WHERE shipment_no = ?").param(no).query(Long.class).single();
                int seq = 0;
                for (var it : items) {
                    jdbc.sql("""
                            INSERT INTO shipment_item (shipment_id, shipment_item_seq, order_id, order_item_seq, shipped_sku_id, claim_id, claim_item_seq,
                                                       return_target_receipt_id, return_target_receipt_item_seq, pick_location_id, created_by, updated_by)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                            .params(shipmentId, ++seq, l.orderId(), it.get("order_item_seq"), it.get("received_sku_id"), l.claimId(), it.get("claim_item_seq"),
                                    it.get("return_receipt_id"), it.get("return_receipt_item_seq"), location, by, by).update();
                }
                orders.insertDelivery(l.orderId(), shipmentId, by, "DELIVERY_TYPE.RETURN_BOUNCE", null);
                return no;
            });
        } catch (DataAccessException e) {
            throw new BusinessRuleException(dbMessage(e, "반송 출고를 만들지 못했어요"));
        }
    }

    // ================================================================ 관리자 철회

    /** 관리자 철회(고객이 전화로 취소 요청 등): 도착 전 물건만. 사유 필수 */
    public void withdraw(ActiveAdmin admin, String claimNo, String reason) {
        require(admin, JUDGE_ROLES, "철회는 최고 관리자·고객센터 역할만 할 수 있어요");
        String why = requiredReason(reason, "철회 사유");
        run(admin, "철회를 저장하지 못했어요", by -> {
            Locked l = lock(claimNo);
            if ("CLAIM_TYPE.BOUNCE_REFUND".equals(jdbc.sql("SELECT claim_type FROM claim WHERE claim_id = ?").param(l.claimId()).query(String.class).single())) {
                throw new BusinessRuleException("반송은 철회할 수 없어요(물건이 돌아오는 중이에요). 도착 뒤 귀책을 정해 환불해 주세요");
            }
            claims.withdrawItems(l.claimId(), by, "관리자 철회: " + why, false);
        });
    }

    // ================================================================ 배송 화면에서 부르는 연결 (교환·반송 출고)

    /** 교환 출고가 집하됨 → 클레임 상품 "교환 출고" + 교환품 발송 알림. 반송 출고는 할 일 없음(T17이 원장) */
    void onShipped(long shipmentId, String type, String by) {
        if (!"DELIVERY_TYPE.EXCHANGE".equals(type)) return;
        for (var ci : jdbc.sql("""
                SELECT DISTINCT si.claim_id, si.claim_item_seq, c.order_id FROM shipment_item si JOIN claim c ON c.claim_id = si.claim_id
                 WHERE si.shipment_id = ?""").param(shipmentId).query().listOfRows()) {
            session.set(DbSession.CLAIM_REASON, "교환품 집하");
            jdbc.sql("""
                    UPDATE claim_item SET status = 'CLAIM_ITEM_STATUS.EXCHANGE_SHIPPED', updated_by = ?
                     WHERE claim_id = ? AND claim_item_seq = ? AND status = 'CLAIM_ITEM_STATUS.APPROVED'""")
                    .params(by, ci.get("claim_id"), ci.get("claim_item_seq")).update();
        }
        jdbc.sql("""
                SELECT DISTINCT si.claim_id, c.order_id FROM shipment_item si JOIN claim c ON c.claim_id = si.claim_id WHERE si.shipment_id = ?""")
                .param(shipmentId).query().listOfRows()
                .forEach(c -> notifier.claim(num(c, "order_id"), num(c, "claim_id"), "EXCHANGE_SHIPPED", by));
    }

    /** 교환·반송 배송 완료 → 교환 완료(T21이 주문 상품 교환 완료) / 반송 완료(자동 확정 예정 +7일) → 클레임이 끝나면 완료 */
    void onDelivered(long deliveryId, String type, String by) {
        if (!"DELIVERY_TYPE.EXCHANGE".equals(type) && !"DELIVERY_TYPE.RETURN_BOUNCE".equals(type)) return;
        boolean exchange = type.equals("DELIVERY_TYPE.EXCHANGE");
        List<Map<String, Object>> rows = jdbc.sql("""
                SELECT si.claim_id, si.claim_item_seq, si.order_id, si.order_item_seq FROM shipment_item si JOIN delivery d ON d.shipment_id = si.shipment_id
                 WHERE d.delivery_id = ? AND si.claim_id IS NOT NULL""").param(deliveryId).query().listOfRows();
        for (var r : rows) {
            session.set(DbSession.CLAIM_REASON, exchange ? "교환품 배송 완료" : "반송 배송 완료");
            jdbc.sql("UPDATE claim_item SET status = ?, updated_by = ? WHERE claim_id = ? AND claim_item_seq = ? AND status = ?")
                    .params(exchange ? "CLAIM_ITEM_STATUS.EXCHANGED" : "CLAIM_ITEM_STATUS.SENT_BACK", by, r.get("claim_id"), r.get("claim_item_seq"),
                            exchange ? "CLAIM_ITEM_STATUS.EXCHANGE_SHIPPED" : "CLAIM_ITEM_STATUS.REJECTED")
                    .update();
            if (!exchange) {
                // 돌려받은 물건은 받은 날 + 7일에 자동 구매 확정 (반송 동안 멈춰 있던 확정을 다시 잡아요)
                jdbc.sql("""
                        UPDATE order_item SET auto_confirm_at = GREATEST(IFNULL(auto_confirm_at, NOW(3)), NOW(3) + INTERVAL 7 DAY), updated_by = ?
                         WHERE order_id = ? AND order_item_seq = ? AND status = 'ORDER_ITEM_STATUS.DELIVERED'""")
                        .params(by, r.get("order_id"), r.get("order_item_seq")).update();
            }
        }
        rows.stream().map(r -> num(r, "claim_id")).distinct().forEach(id -> refunds.closeClaimIfDone(id, by, exchange ? "교환 완료" : "반송 완료"));
    }

    // ================================================================ 도우미

    private record Locked(long claimId, long orderId, Map<String, Object> claim, long rsId, Map<String, Object> rs) {
    }

    /** 주문 → 클레임 → 회수 순서로 잠가요(다른 처리와 같은 순서) */
    private Locked lock(String claimNo) {
        Map<String, Object> head = jdbc.sql("SELECT claim_id, order_id, claim_type FROM claim WHERE claim_no = ?").param(claimNo).query().listOfRows().stream()
                .findFirst().orElseThrow(() -> new BusinessRuleException("클레임을 찾을 수 없어요"));
        if (!List.of("CLAIM_TYPE.RETURN_EXCHANGE", "CLAIM_TYPE.BOUNCE_REFUND", "CLAIM_TYPE.UNREQUESTED_RETURN").contains(head.get("claim_type"))) throw new BusinessRuleException("반품·교환·반송 클레임이 아니에요");
        long orderId = num(head, "order_id");
        jdbc.sql("SELECT order_id FROM orders WHERE order_id = ? FOR UPDATE").param(orderId).query(Long.class).single();
        Map<String, Object> c = jdbc.sql("SELECT claim_id, claim_no, status FROM claim WHERE claim_id = ? FOR UPDATE").param(head.get("claim_id"))
                .query().singleRow();
        if (List.of("CLAIM_STATUS.COMPLETED", "CLAIM_STATUS.WITHDRAWN").contains(c.get("status"))) throw new BusinessRuleException("이미 끝난 클레임이에요");
        Long rsId = jdbc.sql("SELECT MAX(return_shipment_id) FROM claim_item WHERE claim_id = ?").param(head.get("claim_id")).query(Long.class)
                .optional().orElse(null);
        if (rsId == null) throw new BusinessRuleException("회수 정보가 없어요");
        Map<String, Object> rs = jdbc.sql("SELECT return_shipment_id, status, picked_up_at FROM return_shipment WHERE return_shipment_id = ? FOR UPDATE")
                .param(rsId).query().singleRow();
        return new Locked(num(head, "claim_id"), orderId, c, rsId, rs);
    }

    private Map<String, Object> item(long claimId, int seq) {
        return jdbc.sql("SELECT * FROM claim_item WHERE claim_id = ? AND claim_item_seq = ? FOR UPDATE").params(claimId, seq).query().listOfRows().stream()
                .findFirst().orElseThrow(() -> new BusinessRuleException("클레임 상품을 찾을 수 없어요"));
    }

    /** 승인됐고 아직 상품 금액을 환불하지 않은 반품 물건 (귀책 = 확정 사유) */
    private List<ReturnRefundCalculator.Item> approvedReturnItems(long claimId) {
        return jdbc.sql("""
                SELECT ci.claim_item_seq, ci.order_item_seq, ci.refundable_amount - ci.refunded_amount AS amount, cr.fault_type = 'FAULT_TYPE.CUSTOMER' AS customer
                  FROM claim_item ci JOIN claim_reason cr ON cr.claim_reason_id = COALESCE(ci.confirmed_reason_id, ci.request_reason_id)
                 WHERE ci.claim_id = ? AND ci.status = 'CLAIM_ITEM_STATUS.APPROVED' AND ci.item_action_type = 'CLAIM_ITEM_ACTION_TYPE.RETURN'
                   AND ci.refundable_amount > ci.refunded_amount
                 ORDER BY ci.claim_item_seq""").param(claimId)
                .query((rs, i) -> new ReturnRefundCalculator.Item(rs.getInt(2), rs.getLong(3), rs.getBoolean(4), rs.getInt(1)))
                .list();
    }

    private List<Integer> otherActive(long orderId, List<ReturnRefundCalculator.Item> items) {
        List<Integer> mine = items.stream().map(ReturnRefundCalculator.Item::orderItemSeq).toList();
        return claims.activeReturnSeqs(orderId).stream().filter(s -> !mine.contains(s)).toList();
    }

    private boolean bounceStarted(long claimId, int seq) {
        return jdbc.sql("""
                SELECT COUNT(*) FROM shipment_item si JOIN shipment s ON s.shipment_id = si.shipment_id
                 WHERE si.claim_id = ? AND si.claim_item_seq = ? AND s.shipment_type = 'DELIVERY_TYPE.RETURN_BOUNCE' AND s.status <> 'SHIPMENT_STATUS.CANCELED'""")
                .params(claimId, seq).query(Long.class).single() > 0;
    }

    // ================================================================ 신청 없는 반품 (DL-65·75·76·82)

    public record Unrequested(String returnShipmentNo, String carrier, String trackingNo, LocalDateTime receivedAt) {
    }

    /** 주문을 아직 못 찾은 신청 없는 반품 (반품 센터에 온 상자) */
    @Transactional(readOnly = true)
    public List<Unrequested> unrequested(ActiveAdmin admin) {
        require(admin, VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        return jdbc.sql("""
                SELECT r.return_shipment_no, (SELECT cc.admin_code_name FROM common_code cc WHERE cc.code_id = r.carrier_code), r.tracking_no, r.created_at
                  FROM return_shipment r WHERE r.return_type = 'RETURN_SHIPMENT_TYPE.UNREQUESTED_RETURN' AND r.order_id IS NULL
                   AND r.status <> 'RETURN_SHIPMENT_STATUS.CANCELED' ORDER BY r.return_shipment_id""")
                .query((rs, i) -> new Unrequested(rs.getString(1), rs.getString(2), rs.getString(3), ts(rs.getTimestamp(4)))).list();
    }

    /** 신청 없이 반품 센터에 온 상자 등록: 주문을 모르면 주문 없이 회수만 만들어요(DL-65). 주문을 찾은 근거는 연결할 때 클레임 내용에 남겨요 */
    public String registerUnrequested(ActiveAdmin admin, String carrierCode, String trackingNo) {
        require(admin, HANDLE_ROLES, "반품 처리는 최고 관리자·고객센터·물류센터 역할만 할 수 있어요");
        String carrier = carrierCode == null || carrierCode.isBlank() ? null : (carrierCode.startsWith("CARRIER.") ? carrierCode : "CARRIER." + carrierCode.strip());
        String no = trackingNo == null ? "" : trackingNo.strip();
        if (!no.isEmpty() && !no.matches("[0-9-]{8,30}")) throw new BusinessRuleException("송장번호는 숫자와 - 8~30자예요");
        String[] out = new String[1];
        run(admin, "신청 없는 반품을 저장하지 못했어요", by -> out[0] = refunds.insertNumbered("RT", n -> jdbc.sql("""
                INSERT INTO return_shipment (return_shipment_no, order_id, return_type, pickup_request_type, carrier_code, tracking_no, created_by, updated_by)
                VALUES (?, NULL, 'RETURN_SHIPMENT_TYPE.UNREQUESTED_RETURN', 'PICKUP_REQUEST_TYPE.CUSTOMER_SEND', ?, ?, ?, ?)""")
                .params(n, no.isEmpty() ? null : carrier, no.isEmpty() ? null : no, by, by).update()));
        return out[0];
    }

    /**
     * 주문 연결 → 클레임(신청 없는 반품, 신청자·채널 = 시스템, 신청 일시 = 상자를 받은 때) → 회수 "수거 완료" → 반품 센터 도착 처리까지 (DL-82).
     * 그 뒤는 보통 반품처럼 검수·판정·환불. 반품 배송비는 고객이 이미 냈으니 빼지 않아요
     */
    public String linkUnrequested(ActiveAdmin admin, String returnShipmentNo, String orderNo, List<Integer> seqs, String memo) {
        require(admin, HANDLE_ROLES, "반품 처리는 최고 관리자·고객센터·물류센터 역할만 할 수 있어요");
        String note = memo == null ? "" : memo.strip();
        if (note.isEmpty()) throw new BusinessRuleException("주문을 찾은 근거(보낸 사람·동봉 메모 등)를 적어 주세요");
        if (seqs == null || seqs.isEmpty()) throw new BusinessRuleException("돌아온 상품을 골라 주세요");
        String[] claimNo = new String[1];
        run(admin, "주문 연결을 저장하지 못했어요", by -> {
            long orderId = jdbc.sql("SELECT order_id FROM orders WHERE order_no = ? FOR UPDATE").param(orderNo == null ? "" : orderNo.strip())
                    .query(Long.class).optional().orElseThrow(() -> new BusinessRuleException("주문을 찾을 수 없어요"));
            Map<String, Object> rs = jdbc.sql("""
                    SELECT return_shipment_id, order_id, status, created_at FROM return_shipment
                     WHERE return_shipment_no = ? AND return_type = 'RETURN_SHIPMENT_TYPE.UNREQUESTED_RETURN' FOR UPDATE""")
                    .param(returnShipmentNo).query().listOfRows().stream().findFirst().orElseThrow(() -> new BusinessRuleException("신청 없는 반품을 찾을 수 없어요"));
            if (rs.get("order_id") != null) throw new BusinessRuleException("이미 주문에 연결했어요 (DL-76)");
            long rsId = num(rs, "return_shipment_id");
            List<Integer> distinct = seqs.stream().distinct().toList();
            List<Map<String, Object>> items = jdbc.sql("SELECT order_item_seq, status, payment_amount FROM order_item WHERE order_id = ? AND order_item_seq IN (%s)"
                    .formatted(AdminPaymentCancelService.in(distinct))).param(orderId).query().listOfRows();
            if (items.size() != distinct.size()) throw new BusinessRuleException("이 주문에 없는 상품이 있어요");
            for (var i : items) {
                if (!List.of("ORDER_ITEM_STATUS.DELIVERED", "ORDER_ITEM_STATUS.SHIPPED").contains(i.get("status"))) {
                    throw new BusinessRuleException(i.get("order_item_seq") + "번 상품은 배송된 상품이 아니에요(구매 확정·취소·반품된 상품은 연결할 수 없어요)");
                }
            }
            long active = jdbc.sql("""
                    SELECT COUNT(*) FROM claim_item WHERE order_id = ? AND order_item_seq IN (%s)
                       AND status NOT IN ('CLAIM_ITEM_STATUS.REFUNDED', 'CLAIM_ITEM_STATUS.EXCHANGED', 'CLAIM_ITEM_STATUS.WITHDRAWN', 'CLAIM_ITEM_STATUS.SENT_BACK')"""
                    .formatted(AdminPaymentCancelService.in(distinct))).param(orderId).query(Long.class).single();
            if (active > 0) throw new BusinessRuleException("진행 중인 교환·반품이 있는 상품이에요. 그 클레임에서 처리해 주세요 (DL-81)");
            jdbc.sql("UPDATE return_shipment SET order_id = ?, updated_by = ? WHERE return_shipment_id = ?").params(orderId, by, rsId).update();
            long reasonId = jdbc.sql("SELECT claim_reason_id FROM claim_reason WHERE claim_reason_code = 'UNREQUESTED_RETURN'").query(Long.class).single();
            long total = items.stream().mapToLong(i -> num(i, "payment_amount")).sum();
            claimNo[0] = refunds.insertNumbered("C", n -> jdbc.sql("""
                    INSERT INTO claim (claim_no, order_id, claim_type, requester_type, channel_type, request_detail, quoted_refund_amount, requested_at, created_by, updated_by)
                    VALUES (?, ?, 'CLAIM_TYPE.UNREQUESTED_RETURN', 'CLAIM_REQUESTER_TYPE.SYSTEM', 'CLAIM_CHANNEL_TYPE.SYSTEM', ?, ?, ?, ?, ?)""")
                    .params(n, orderId, ClaimService.cut("신청 없는 반품 " + returnShipmentNo + ": " + note, 1000), total, rs.get("created_at"), by, by).update());
            long claimId = jdbc.sql("SELECT claim_id FROM claim WHERE claim_no = ?").param(claimNo[0]).query(Long.class).single();
            for (var i : items) {
                jdbc.sql("""
                        INSERT INTO claim_item (claim_id, claim_item_seq, order_id, order_item_seq, item_action_type, request_reason_id, return_shipment_id,
                                                quoted_item_refund_amount, refundable_amount, created_by, updated_by)
                        VALUES (?, 0, ?, ?, 'CLAIM_ITEM_ACTION_TYPE.RETURN', ?, ?, ?, ?, ?, ?)""")
                        .params(claimId, orderId, i.get("order_item_seq"), reasonId, rsId, i.get("payment_amount"), i.get("payment_amount"), by, by).update();
            }
            session.set(DbSession.CLAIM_REASON, "신청 없는 반품: 주문 연결");
            jdbc.sql("UPDATE claim_item SET status = 'CLAIM_ITEM_STATUS.PICKUP_WAIT', updated_by = ? WHERE claim_id = ?").params(by, claimId).update();
            jdbc.sql("UPDATE return_shipment SET status = 'RETURN_SHIPMENT_STATUS.PICKED_UP', updated_by = ? WHERE return_shipment_id = ?").params(by, rsId).update();
            setClaimStatus(claimId, "CLAIM_STATUS.COLLECTING", by, "신청 없는 반품: 받은 상자");
        });
        arrive(admin, claimNo[0]);
        return claimNo[0];
    }

    private void setClaimStatus(long claimId, String status, String by, String reason) {
        String now = jdbc.sql("SELECT status FROM claim WHERE claim_id = ?").param(claimId).query(String.class).single();
        if (now.equals(status)) return;
        session.set(DbSession.CLAIM_REASON, reason);
        jdbc.sql("UPDATE claim SET status = ?, updated_by = ? WHERE claim_id = ?").params(status, by, claimId).update();
    }

    /** 반품 받는 곳: 반품 센터가 있으면 거기, 없으면 창고 */
    private long receiveLocation() {
        return jdbc.sql("""
                SELECT stock_location_id FROM stock_location WHERE status = 'USE_STATUS.ACTIVE'
                   AND location_type IN ('STOCK_LOCATION_TYPE.RETURN_CENTER', 'STOCK_LOCATION_TYPE.WAREHOUSE')
                 ORDER BY location_type = 'STOCK_LOCATION_TYPE.RETURN_CENTER' DESC, stock_location_id LIMIT 1""")
                .query(Long.class).optional().orElseThrow(() -> new IllegalStateException("반품 받을 재고 위치가 없어요"));
    }

    private void ledger(Object skuId, Object locationId, String grade, String movement, int qty, long receiptId, int receiptSeq, String by) {
        jdbc.sql("""
                INSERT INTO stock_ledger (sku_id, stock_location_id, grade_type, movement_type, change_quantity, occurred_at, return_receipt_id,
                                          return_receipt_item_seq, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, NOW(3), ?, ?, ?, ?)""")
                .params(skuId, locationId, grade, movement, qty, receiptId, receiptSeq, by, by).update();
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

    private static String actorLabel(String type) {
        return switch (type == null ? "" : type) {
            case "CLAIM_ACTOR_TYPE.CUSTOMER" -> "고객";
            case "CLAIM_ACTOR_TYPE.ADMIN" -> "관리자";
            case "CLAIM_ACTOR_TYPE.CARRIER" -> "택배사";
            default -> "시스템";
        };
    }

    private static LocalDateTime ts(java.sql.Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }
}
