package com.fashionshop.order;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
import com.fashionshop.customer.CustomerAccountService;

/**
 * 관리자 주문 관리 1단계(피킹부터는 {@link AdminShippingService}):배송 준비중(결제 완료) → 출고 지시(상품 준비 중) → 배송 대기 목록, 배송 보류, 출고 취소.
 * 화면은 카페24 "배송 준비중 관리 / 배송 대기 관리 / 주문 대시보드"를 참고했어요.
 *
 * - 출고 지시 = 출고(상자) 생성 + 물건마다 출고 상품(재고 예약 연결) + 주문 상품 "결제 완료 → 상품 준비 중". 한 트랜잭션 (O-52, IV-72)
 * - 주문 하나 = 상자 하나(합포장 금지). 재고 예약 위치가 여러 곳이면 위치마다 상자를 나눠요
 * - "출고 보류" 메모가 처리 필요면 지시할 수 없어요
 * - 출고 취소: 출고 완료 전(출고 지시·피킹 중·포장 완료)만, 사유 필수. 주문 상품은 결제 완료로 돌아가고 재고 예약은 그대로
 * - 실제 출고 SKU는 지시 때 주문 SKU로 채우고, 피킹 때 바코드로 덮어써요. 출고 완료 때 T17이 다시 비교해요(오배송 차단)
 * - 목록에는 가린 값만 (개인정보 원문 없음 → 열람 기록 불필요)
 */
@Service
public class AdminOrderService {

    /** 목록 보기·배송 보류 */
    public static final String VIEW_ROLES = com.fashionshop.admin.AdminPermissions.ORDER_VIEW;
    /** 출고 지시·출고 취소 */
    public static final String SHIP_ROLES = com.fashionshop.admin.AdminPermissions.ORDER_SHIP;
    /** 이 시각(시) 전에 지시하면 오전 회차, 이후면 오후 회차 */
    public static final int PM_ROUND_FROM_HOUR = 13;
    public static final int MAX_BULK = 100;

    private final JdbcClient jdbc;
    private final DbSession session;
    private final CustomerAccountService accounts;
    private final TransactionTemplate tx;
    private final SecureRandom random = new SecureRandom();

    private final int stallDays;

    public AdminOrderService(JdbcClient jdbc, DbSession session, CustomerAccountService accounts, PlatformTransactionManager txm,
                             @org.springframework.beans.factory.annotation.Value("${shop.shipping.stall-days:4}") int stallDays) {
        this.stallDays = stallDays;
        this.jdbc = jdbc;
        this.session = session;
        this.accounts = accounts;
        this.tx = new TransactionTemplate(txm);
    }

    // ================================================================ 대시보드

    /** 오늘의 할 일 (건수는 주문 수, 배송 대기는 출고 수) */
    public record Dashboard(long toPrepare, long onHold, long waiting, long dueToday, long overdue, long paymentUnknown, long shipping,
                            long deliveryIssue) {
    }

    @Transactional(readOnly = true)
    public Dashboard dashboard(ActiveAdmin admin) {
        require(admin, VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        return jdbc.sql("""
                SELECT
                  (SELECT COUNT(*) FROM orders o WHERE %s AND NOT %s) AS to_prepare,
                  (SELECT COUNT(*) FROM orders o WHERE %s AND %s) AS on_hold,
                  (SELECT COUNT(*) FROM shipment s WHERE s.status IN (%s)) AS waiting,
                  (SELECT COUNT(DISTINCT oi.order_id) FROM order_item oi
                    WHERE oi.status IN ('ORDER_ITEM_STATUS.PAID', 'ORDER_ITEM_STATUS.PREPARING') AND oi.ship_due_date = CURDATE()) AS due_today,
                  (SELECT COUNT(DISTINCT oi.order_id) FROM order_item oi
                    WHERE oi.status IN ('ORDER_ITEM_STATUS.PAID', 'ORDER_ITEM_STATUS.PREPARING') AND oi.ship_due_date < CURDATE()) AS overdue,
                  (SELECT COUNT(*) FROM payment p WHERE p.status = 'PAYMENT_STATUS.UNKNOWN') AS unknown_pay,
                  (SELECT COUNT(*) FROM delivery d WHERE d.status IN (%s)) AS shipping,
                  (SELECT COUNT(*) FROM delivery d WHERE %s) AS delivery_issue"""
                .formatted(TO_PREPARE, OPEN_HOLD, TO_PREPARE, OPEN_HOLD, ACTIVE_SHIPMENT, IN_DELIVERY, deliveryIssue()))
                .query((rs, i) -> new Dashboard(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getLong(6), rs.getLong(7), rs.getLong(8)))
                .single();
    }

    /** 미수령 신고가 걸린 배송 (d = delivery) */
    static final String NOT_RECEIVED = "d.not_received_reported_at IS NOT NULL";
    /** 송장 등록 + 1영업일이 지나도 집하가 없음 (DL-93): 오늘 영업일 순번 > 등록일 순번 + 1 */
    static final String PICKUP_OVERDUE = """
            (d.status = 'DELIVERY_STATUS.WAITING' AND d.tracking_registered_at IS NOT NULL
             AND (SELECT c1.legal_business_day_seq FROM business_calendar c1 WHERE c1.calendar_date = CURDATE())
               > (SELECT c2.legal_business_day_seq FROM business_calendar c2 WHERE c2.calendar_date = DATE(d.tracking_registered_at)) + 1)""";

    /** 집하 뒤 정체 일수(설정 shop.shipping.stall-days)가 지나도 배송 완료가 아님 (DL-157) */
    String stalled() {
        return "(d.status IN (" + IN_DELIVERY + ") AND d.picked_up_at < NOW(3) - INTERVAL " + stallDays + " DAY)";
    }

    int stallDays() {
        return stallDays;
    }

    /** 점검 필요 배송: 미수령 신고 / 집하 지연 / 배송 정체 */
    String deliveryIssue() {
        return "(" + NOT_RECEIVED + " OR " + PICKUP_OVERDUE + " OR " + stalled() + ")";
    }

    /** 배송 중 (집하 완료 ~ 배송 출발) */
    static final String IN_DELIVERY = "'DELIVERY_STATUS.PICKED_UP', 'DELIVERY_STATUS.IN_TRANSIT', 'DELIVERY_STATUS.OUT_FOR_DELIVERY'";

    /** 결제 완료 주문 중 아직 출고 지시하지 않은 물건이 있는 주문 (o = orders) */
    private static final String TO_PREPARE = """
            o.status = 'ORDER_STATUS.PAID'
            AND EXISTS (SELECT 1 FROM order_item x WHERE x.order_id = o.order_id AND x.status = 'ORDER_ITEM_STATUS.PAID')""";
    /** 처리 필요인 "출고 보류" 메모가 있음 */
    private static final String OPEN_HOLD = """
            EXISTS (SELECT 1 FROM order_admin_memo h WHERE h.order_id = o.order_id
                     AND h.memo_type = 'MEMO_TYPE.SHIP_HOLD' AND h.status = 'MEMO_STATUS.NEEDED')""";
    private static final String ACTIVE_SHIPMENT = "'SHIPMENT_STATUS.INSTRUCTED', 'SHIPMENT_STATUS.PICKING', 'SHIPMENT_STATUS.PACKED'";

    // ================================================================ 목록 공통

    /**
     * 검색 조건. 날짜는 둘 다 비우면 전체(처리할 일이 기간 밖에 숨지 않게).
     * keywordType: ORDER_NO(앞부분 일치), ORDERER_PHONE·RECIPIENT_PHONE(번호 전체, 검색값 비교), SHIPMENT_NO(배송 대기만)
     */
    public record Search(LocalDate from, LocalDate to, String keywordType, String keyword, String sort, int page, int size) {
        int safeSize() {
            return size == 50 || size == 100 ? size : 20;
        }

        int safePage() {
            return Math.max(1, page);
        }
    }

    public record Page<T>(List<T> items, int page, int pageSize, long total, int totalPages) {
    }

    record Where(String sql, List<Object> params) {
    }

    Where keyword(Search s, String dateColumn, boolean shipmentNoAllowed) {
        StringBuilder w = new StringBuilder();
        List<Object> p = new ArrayList<>();
        if (s.from() != null) {
            w.append(" AND ").append(dateColumn).append(" >= ?");
            p.add(s.from().atStartOfDay());
        }
        if (s.to() != null) {
            w.append(" AND ").append(dateColumn).append(" < ?");
            p.add(s.to().plusDays(1).atStartOfDay());
        }
        String k = s.keyword() == null ? "" : s.keyword().trim();
        if (!k.isEmpty()) {
            String type = s.keywordType() == null ? "ORDER_NO" : s.keywordType();
            switch (type) {
                case "ORDER_NO" -> {
                    if (!k.matches("[0-9-]{1,17}")) throw new BusinessRuleException("주문번호는 숫자와 - 로 찾아 주세요 (예: 20261204-12345678)");
                    w.append(" AND o.order_no LIKE ?");
                    p.add(k + "%");
                }
                case "ORDERER_PHONE", "RECIPIENT_PHONE" -> {
                    if (!k.replaceAll("[\\s-]", "").matches("01\\d{8,9}")) {
                        throw new BusinessRuleException("휴대폰 번호는 전체를 넣어 주세요 (개인정보는 일부 숫자로 찾을 수 없어요)");
                    }
                    w.append(type.equals("ORDERER_PHONE")
                            ? " AND EXISTS (SELECT 1 FROM order_orderer oo WHERE oo.order_id = o.order_id AND oo.orderer_phone_hash = ?)"
                            : " AND EXISTS (SELECT 1 FROM order_shipping_address sa WHERE sa.order_id = o.order_id AND sa.is_current = 1 AND sa.recipient_phone_hash = ?)");
                    p.add(accounts.phoneHash(k));
                }
                case "SHIPMENT_NO", "DELIVERY_NO", "TRACKING_NO" -> {
                    if (!shipmentNoAllowed) throw new BusinessRuleException("출고번호·배송번호·송장번호는 배송 대기·배송 중 목록에서 찾을 수 있어요");
                    w.append(switch (type) {
                        case "SHIPMENT_NO" -> " AND s.shipment_no LIKE ?";
                        case "DELIVERY_NO" -> " AND d.delivery_no LIKE ?";
                        default -> " AND d.tracking_no LIKE ?";
                    });
                    p.add(k.replaceAll("[^A-Za-z0-9-]", "") + "%");
                }
                default -> throw new BusinessRuleException("검색어 종류가 올바르지 않아요");
            }
        }
        return new Where(w.toString(), p);
    }

    /** 대표 상품명 + 외 n건 (SKU 종류 기준) */
    static String orderName(String first, int kinds) {
        if (first == null) return "";
        return kinds <= 1 ? first : first + " 외 " + (kinds - 1) + "건";
    }

    static <T> Page<T> page(List<T> items, Search s, long total) {
        int size = s.safeSize();
        return new Page<>(items, s.safePage(), size, total, (int) Math.max(1, (total + size - 1) / size));
    }

    // ================================================================ 배송 준비중 목록

    /** tab: PREPARE(출고 대기, 보류 제외) 또는 HOLD(배송 보류) */
    public record PrepareRow(String orderNo, LocalDateTime orderedAt, LocalDateTime paidAt, String ordererName, String recipientName,
                             String orderName, int quantity, long finalAmount, LocalDate shipDueDate, String holdReason,
                             LocalDateTime holdAt) {
    }

    @Transactional(readOnly = true)
    public Page<PrepareRow> prepareList(ActiveAdmin admin, String tab, Search s) {
        require(admin, VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        boolean hold = "HOLD".equals(tab);
        Where k = keyword(s, "o.paid_at", false);
        String where = "WHERE " + TO_PREPARE + " AND " + (hold ? "" : "NOT ") + OPEN_HOLD + k.sql();
        long total = jdbc.sql("SELECT COUNT(*) FROM orders o " + where).params(k.params()).query(Long.class).single();

        String order = switch (s.sort() == null ? "" : s.sort()) {
            case "PAID_DESC" -> "o.paid_at DESC, o.order_id DESC";
            case "PAID_ASC" -> "o.paid_at, o.order_id";
            default -> "ship_due IS NULL, ship_due, o.paid_at, o.order_id";   // 출고 기한이 빠른 순
        };
        List<Object> params = new ArrayList<>(k.params());
        params.add(s.safeSize());
        params.add((s.safePage() - 1) * s.safeSize());
        List<PrepareRow> rows = jdbc.sql("""
                SELECT o.order_no, o.created_at, o.paid_at, oo.orderer_name_masked, sa.recipient_name_masked, o.final_payment_amount,
                       (SELECT oi.product_name FROM order_item oi WHERE oi.order_id = o.order_id AND oi.status = 'ORDER_ITEM_STATUS.PAID'
                         ORDER BY oi.order_item_seq LIMIT 1) AS first_name,
                       (SELECT COUNT(DISTINCT oi.sku_id) FROM order_item oi WHERE oi.order_id = o.order_id AND oi.status = 'ORDER_ITEM_STATUS.PAID') AS kinds,
                       (SELECT COUNT(*) FROM order_item oi WHERE oi.order_id = o.order_id AND oi.status = 'ORDER_ITEM_STATUS.PAID') AS qty,
                       (SELECT MIN(oi.ship_due_date) FROM order_item oi WHERE oi.order_id = o.order_id AND oi.status = 'ORDER_ITEM_STATUS.PAID') AS ship_due,
                       (SELECT h.memo_content FROM order_admin_memo h WHERE h.order_id = o.order_id AND h.memo_type = 'MEMO_TYPE.SHIP_HOLD'
                         AND h.status = 'MEMO_STATUS.NEEDED' ORDER BY h.memo_seq DESC LIMIT 1) AS hold_reason,
                       (SELECT h.created_at FROM order_admin_memo h WHERE h.order_id = o.order_id AND h.memo_type = 'MEMO_TYPE.SHIP_HOLD'
                         AND h.status = 'MEMO_STATUS.NEEDED' ORDER BY h.memo_seq DESC LIMIT 1) AS hold_at
                  FROM orders o
                  JOIN order_orderer oo ON oo.order_id = o.order_id
                  JOIN order_shipping_address sa ON sa.order_id = o.order_id AND sa.is_current = 1
                """ + where + " ORDER BY " + order + " LIMIT ? OFFSET ?")
                .params(params)
                .query((rs, i) -> new PrepareRow(rs.getString("order_no"), rs.getTimestamp("created_at").toLocalDateTime(),
                        rs.getTimestamp("paid_at").toLocalDateTime(), rs.getString("orderer_name_masked"), rs.getString("recipient_name_masked"),
                        orderName(rs.getString("first_name"), rs.getInt("kinds")), rs.getInt("qty"), rs.getLong("final_payment_amount"),
                        rs.getDate("ship_due") == null ? null : rs.getDate("ship_due").toLocalDate(), rs.getString("hold_reason"),
                        rs.getTimestamp("hold_at") == null ? null : rs.getTimestamp("hold_at").toLocalDateTime()))
                .list();
        return page(rows, s, total);
    }

    // ================================================================ 배송 대기 목록

    public record WaitingRow(String shipmentNo, String shipmentStatus, String round, LocalDateTime instructedAt, String orderNo,
                             LocalDateTime paidAt, String ordererName, String recipientName, String orderName, int quantity,
                             long finalAmount, LocalDate shipDueDate, String locationName,
                             String deliveryNo, String trackingNo, int pickedCount, String boxSize, boolean addressChanged, String shipmentType) {
    }

    @Transactional(readOnly = true)
    public Page<WaitingRow> waitingList(ActiveAdmin admin, Search s) {
        require(admin, VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        Where k = keyword(s, "s.created_at", true);
        String from = """
                  FROM shipment s
                  JOIN orders o ON o.order_id = s.order_id
                  JOIN order_orderer oo ON oo.order_id = o.order_id
                  JOIN order_shipping_address sa ON sa.order_id = o.order_id AND sa.is_current = 1
                  JOIN stock_location l ON l.stock_location_id = s.ship_from_location_id
                  LEFT JOIN delivery d ON d.shipment_id = s.shipment_id
                 WHERE s.status IN (%s)""".formatted(ACTIVE_SHIPMENT) + k.sql();
        long total = jdbc.sql("SELECT COUNT(*) " + from).params(k.params()).query(Long.class).single();
        String order = switch (s.sort() == null ? "" : s.sort()) {
            case "INSTRUCTED_DESC" -> "s.created_at DESC, s.shipment_id DESC";
            case "INSTRUCTED_ASC" -> "s.created_at, s.shipment_id";
            default -> "ship_due IS NULL, ship_due, s.created_at, s.shipment_id";
        };
        List<Object> params = new ArrayList<>(k.params());
        params.add(s.safeSize());
        params.add((s.safePage() - 1) * s.safeSize());
        List<WaitingRow> rows = jdbc.sql("""
                SELECT s.shipment_no, s.status, s.instruction_round_type, s.created_at AS instructed_at, o.order_no, o.paid_at,
                       oo.orderer_name_masked, sa.recipient_name_masked, o.final_payment_amount, l.location_name,
                       (SELECT oi.product_name FROM shipment_item si JOIN order_item oi ON oi.order_id = si.order_id AND oi.order_item_seq = si.order_item_seq
                         WHERE si.shipment_id = s.shipment_id ORDER BY si.shipment_item_seq LIMIT 1) AS first_name,
                       (SELECT COUNT(DISTINCT oi.sku_id) FROM shipment_item si JOIN order_item oi ON oi.order_id = si.order_id AND oi.order_item_seq = si.order_item_seq
                         WHERE si.shipment_id = s.shipment_id) AS kinds,
                       (SELECT COUNT(*) FROM shipment_item si WHERE si.shipment_id = s.shipment_id AND si.status = 'SHIPMENT_ITEM_STATUS.WAITING') AS qty,
                       (SELECT MIN(oi.ship_due_date) FROM shipment_item si JOIN order_item oi ON oi.order_id = si.order_id AND oi.order_item_seq = si.order_item_seq
                         WHERE si.shipment_id = s.shipment_id) AS ship_due,
                       (SELECT COUNT(*) FROM shipment_item si WHERE si.shipment_id = s.shipment_id AND si.status = 'SHIPMENT_ITEM_STATUS.WAITING'
                           AND si.picked_at IS NOT NULL) AS picked,
                       d.delivery_no, d.tracking_no, s.box_size_type, (d.address_version <> sa.address_version) AS address_changed, s.shipment_type
                """ + from + " ORDER BY " + order + " LIMIT ? OFFSET ?")
                .params(params)
                .query((rs, i) -> new WaitingRow(rs.getString("shipment_no"), code(rs.getString("status")), code(rs.getString("instruction_round_type")),
                        rs.getTimestamp("instructed_at").toLocalDateTime(), rs.getString("order_no"), rs.getTimestamp("paid_at").toLocalDateTime(),
                        rs.getString("orderer_name_masked"), rs.getString("recipient_name_masked"), orderName(rs.getString("first_name"), rs.getInt("kinds")),
                        rs.getInt("qty"), rs.getLong("final_payment_amount"),
                        rs.getDate("ship_due") == null ? null : rs.getDate("ship_due").toLocalDate(), rs.getString("location_name"),
                        rs.getString("delivery_no"), rs.getString("tracking_no"), rs.getInt("picked"), code(rs.getString("box_size_type")),
                        rs.getBoolean("address_changed"), code(rs.getString("shipment_type"))))
                .list();
        return page(rows, s, total);
    }

    /** 지금 오전·오후 출고 회차 */
    String currentRound() {
        return jdbc.sql("SELECT IF(HOUR(NOW()) < ?, 'INSTRUCTION_ROUND_TYPE.AM', 'INSTRUCTION_ROUND_TYPE.PM')").param(PM_ROUND_FROM_HOUR).query(String.class).single();
    }

    /** 'SHIPMENT_STATUS.PICKING' → 'PICKING' */
    static String code(String id) {
        return id == null ? null : id.substring(id.indexOf('.') + 1);
    }

    // ================================================================ 출고 지시

    public record Failure(String key, String message) {
    }

    /** 여러 건 처리 결과: 주문(또는 출고)마다 따로 처리해서 하나가 실패해도 나머지는 진행해요 */
    public record BulkResult(List<String> succeeded, List<Failure> failed) {
    }

    /** 체크한 주문들을 출고 지시. 주문마다 별도 트랜잭션 */
    public BulkResult instruct(ActiveAdmin admin, List<String> orderNos) {
        require(admin, SHIP_ROLES, "출고 지시는 최고 관리자·물류센터 역할만 할 수 있어요");
        List<String> keys = distinct(orderNos, "주문");
        List<String> ok = new ArrayList<>();
        List<Failure> failed = new ArrayList<>();
        for (String no : keys) {
            try {
                List<String> shipments = tx.execute(st -> instructOne(admin, no));
                ok.add(no + " → " + String.join(", ", shipments));
            } catch (BusinessRuleException e) {
                failed.add(new Failure(no, e.getMessage()));
            } catch (DataAccessException e) {
                failed.add(new Failure(no, dbMessage(e, "출고 지시를 저장하지 못했어요")));
            }
        }
        return new BulkResult(ok, failed);
    }

    /** 주문 하나 출고 지시 → 만든 출고번호들 */
    private List<String> instructOne(ActiveAdmin admin, String orderNo) {
        String by = actor(admin);
        Map<String, Object> o = lockOrder(orderNo);
        long orderId = ((Number) o.get("order_id")).longValue();
        if (!"ORDER_STATUS.PAID".equals(o.get("status"))) throw new BusinessRuleException("결제 완료된 주문이 아니에요");
        if (openHold(orderId)) throw new BusinessRuleException("배송 보류 중인 주문이에요. 보류를 먼저 풀어 주세요");

        record Item(int seq, long skuId, Long reservationId, Long locationId, boolean shippable) {
        }
        List<Item> items = jdbc.sql("""
                SELECT oi.order_item_seq, oi.sku_id, r.stock_reservation_id, r.stock_location_id, l.is_shippable
                  FROM order_item oi
                  LEFT JOIN stock_reservation r ON r.order_id = oi.order_id AND r.order_item_seq = oi.order_item_seq
                       AND r.status = 'RESERVATION_STATUS.RESERVED'
                  LEFT JOIN stock_location l ON l.stock_location_id = r.stock_location_id
                 WHERE oi.order_id = ? AND oi.status = 'ORDER_ITEM_STATUS.PAID'
                 ORDER BY oi.order_item_seq""")
                .param(orderId)
                .query((rs, i) -> new Item(rs.getInt(1), rs.getLong(2), (Long) rs.getObject(3, Long.class), (Long) rs.getObject(4, Long.class),
                        rs.getBoolean(5)))
                .list();
        if (items.isEmpty()) {
            long preparing = jdbc.sql("SELECT COUNT(*) FROM order_item WHERE order_id = ? AND status = 'ORDER_ITEM_STATUS.PREPARING'")
                    .param(orderId).query(Long.class).single();
            throw new BusinessRuleException(preparing > 0 ? "이미 출고 지시된 주문이에요" : "출고할 상품이 없어요");
        }
        for (Item it : items) {
            if (it.reservationId() == null) {
                throw new BusinessRuleException(it.seq() + "번 상품에 재고 예약이 없어요. 재고를 확인해 주세요 (IV-159)");
            }
            if (!it.shippable()) throw new BusinessRuleException(it.seq() + "번 상품의 재고 위치에서는 출고할 수 없어요");
        }

        // 예약 위치마다 상자 1개 (지금은 창고가 1곳이라 보통 1개)
        Map<Long, List<Item>> byLocation = new LinkedHashMap<>();
        for (Item it : items) byLocation.computeIfAbsent(it.locationId(), x -> new ArrayList<>()).add(it);

        String round = jdbc.sql("SELECT IF(HOUR(NOW()) < ?, 'INSTRUCTION_ROUND_TYPE.AM', 'INSTRUCTION_ROUND_TYPE.PM')")
                .param(PM_ROUND_FROM_HOUR).query(String.class).single();
        List<String> shipmentNos = new ArrayList<>();
        for (var e : byLocation.entrySet()) {
            String no = insertShipment(orderId, e.getKey(), round, by);
            long shipmentId = jdbc.sql("SELECT shipment_id FROM shipment WHERE shipment_no = ?").param(no).query(Long.class).single();
            int seq = 0;
            for (Item it : e.getValue()) {
                jdbc.sql("""
                        INSERT INTO shipment_item (shipment_id, shipment_item_seq, order_id, order_item_seq, shipped_sku_id, stock_reservation_id,
                                                   pick_location_id, created_by, updated_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                        .params(shipmentId, ++seq, orderId, it.seq(), it.skuId(), it.reservationId(), e.getKey(), by, by).update();
            }
            insertDelivery(orderId, shipmentId, by);
            shipmentNos.add(no);
        }

        session.set(DbSession.ITEM_REASON_TYPE, "PREPARE");
        session.set(DbSession.ITEM_REASON, "출고 지시 " + String.join(", ", shipmentNos));
        int n = jdbc.sql("UPDATE order_item SET status = 'ORDER_ITEM_STATUS.PREPARING', updated_by = ? WHERE order_id = ? AND status = 'ORDER_ITEM_STATUS.PAID'")
                .params(by, orderId).update();
        if (n != items.size()) throw new IllegalStateException("주문 상품 수가 맞지 않아요 (" + n + " ≠ " + items.size() + ")");
        return shipmentNos;
    }

    /** 출고번호 "S" + 날짜 + 무작위 8자리 (순서대로 매기면 하루 출고량을 짐작할 수 있어서) */
    private String insertShipment(long orderId, long locationId, String round, String by) {
        return insertShipment(orderId, locationId, round, by, "DELIVERY_TYPE.NORMAL", null, null);
    }

    /** 출고 만들기 (일반·교환·반품 반송). 일반이 아니면 원래 출고ID 필수, 반송이면 반송 사유 필수(CHECK) */
    String insertShipment(long orderId, long locationId, String round, String by, String type, Long originalShipmentId, String backReasonType) {
        String day = jdbc.sql("SELECT DATE_FORMAT(NOW(), '%Y%m%d')").query(String.class).single();
        for (int attempt = 0; attempt < 5; attempt++) {
            String no = "S" + day + "-" + String.format("%08d", random.nextInt(100_000_000));
            try {
                jdbc.sql("""
                        INSERT INTO shipment (shipment_no, order_id, shipment_type, return_back_reason_type, original_shipment_id, ship_from_location_id,
                                              instruction_round_type, created_by, updated_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                        .params(no, orderId, type, backReasonType, originalShipmentId, locationId, round, by, by).update();
                return no;
            } catch (DuplicateKeyException e) {
                // 출고번호가 겹쳤어요 → 다시 뽑기
            }
        }
        throw new IllegalStateException("출고번호를 만들지 못했어요");
    }

    /** 출고 1 : 배송 1. 출고 지시 때 "배송 대기"로 함께 만들어요(그때의 현재 배송지 버전). 배송번호 "D" + 날짜 + 무작위 8자리 */
    private void insertDelivery(long orderId, long shipmentId, String by) {
        insertDelivery(orderId, shipmentId, by, "DELIVERY_TYPE.NORMAL", null);
    }

    /** 배송 만들기 (출고 구분과 같은 구분). 교환·재발송이면 원래 배송ID 필수(CHECK) */
    String insertDelivery(long orderId, long shipmentId, String by, String type, Long originalDeliveryId) {
        int addressVersion = jdbc.sql("SELECT address_version FROM order_shipping_address WHERE order_id = ? AND is_current = 1")
                .param(orderId).query(Integer.class).single();
        String day = jdbc.sql("SELECT DATE_FORMAT(NOW(), '%Y%m%d')").query(String.class).single();
        for (int attempt = 0; attempt < 5; attempt++) {
            String no = "D" + day + "-" + String.format("%08d", random.nextInt(100_000_000));
            try {
                jdbc.sql("""
                        INSERT INTO delivery (delivery_no, order_id, shipment_id, address_version, delivery_type, original_delivery_id, created_by, updated_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")
                        .params(no, orderId, shipmentId, addressVersion, type, originalDeliveryId, by, by).update();
                return no;
            } catch (DuplicateKeyException e) {
                // 배송번호가 겹쳤어요 → 다시 뽑기
            }
        }
        throw new IllegalStateException("배송번호를 만들지 못했어요");
    }

    // ================================================================ 출고 취소

    /** 체크한 출고들을 취소 (출고 완료 전만). 출고마다 별도 트랜잭션 */
    public BulkResult cancelShipments(ActiveAdmin admin, List<String> shipmentNos, String reason) {
        require(admin, SHIP_ROLES, "출고 취소는 최고 관리자·물류센터 역할만 할 수 있어요");
        String why = requiredReason(reason, "출고 취소 사유");
        List<String> keys = distinct(shipmentNos, "출고");
        List<String> ok = new ArrayList<>();
        List<Failure> failed = new ArrayList<>();
        for (String no : keys) {
            try {
                tx.executeWithoutResult(st -> cancelOne(admin, no, why));
                ok.add(no);
            } catch (BusinessRuleException e) {
                failed.add(new Failure(no, e.getMessage()));
            } catch (DataAccessException e) {
                failed.add(new Failure(no, dbMessage(e, "출고 취소를 저장하지 못했어요")));
            }
        }
        return new BulkResult(ok, failed);
    }

    /** 출고 1건 취소 (부른 쪽 트랜잭션 안에서). 결제 전액 취소도 불러요 */
    void cancelOne(ActiveAdmin admin, String shipmentNo, String reason) {
        String by = actor(admin);
        // 잠그는 순서: 주문 → 출고 (출고 지시와 같은 순서라 서로 기다리다 멈추지 않아요)
        Long orderId = jdbc.sql("SELECT order_id FROM shipment WHERE shipment_no = ?").param(shipmentNo).query(Long.class).optional()
                .orElseThrow(() -> new BusinessRuleException("출고를 찾을 수 없어요"));
        jdbc.sql("SELECT order_id FROM orders WHERE order_id = ? FOR UPDATE").param(orderId).query(Long.class).single();
        var s = jdbc.sql("SELECT shipment_id, status, shipment_type FROM shipment WHERE shipment_no = ? FOR UPDATE").param(shipmentNo)
                .query((rs, i) -> new Object[] { rs.getLong(1), rs.getString(2), rs.getString(3) }).single();
        long shipmentId = (long) s[0];
        boolean resend = "DELIVERY_TYPE.RESEND".equals(s[2]);
        if (!"DELIVERY_TYPE.NORMAL".equals(s[2]) && !resend) throw new BusinessRuleException("일반·재발송 출고만 여기서 취소할 수 있어요");
        switch ((String) s[1]) {
            case "SHIPMENT_STATUS.INSTRUCTED", "SHIPMENT_STATUS.PICKING", "SHIPMENT_STATUS.PACKED" -> { }
            case "SHIPMENT_STATUS.SHIPPED" -> throw new BusinessRuleException("이미 출고 완료(택배 집하)된 출고예요. 취소 대신 반품으로 처리해요");
            case "SHIPMENT_STATUS.CANCELED" -> throw new BusinessRuleException("이미 취소된 출고예요");
            default -> throw new BusinessRuleException("지금 상태에서는 취소할 수 없어요");
        }
        // 취소 전에 담긴 물건을 기억해요 (취소하면 T17이 출고 상품을 "출고 취소"로 바꿔요)
        List<Integer> seqs = jdbc.sql("""
                SELECT order_item_seq FROM shipment_item WHERE shipment_id = ? AND status = 'SHIPMENT_ITEM_STATUS.WAITING' ORDER BY order_item_seq""")
                .param(shipmentId).query(Integer.class).list();
        // 배송을 "배송 취소"로 → T10이 출고를 같은 사유로 취소 → T17이 출고 상품을 "출고 취소"로 (IV-168)
        Long deliveryId = jdbc.sql("SELECT delivery_id FROM delivery WHERE shipment_id = ? FOR UPDATE").param(shipmentId)
                .query(Long.class).optional().orElse(null);
        if (deliveryId != null) {
            session.set(DbSession.DELIVERY_REASON, "출고 취소: " + reason);
            jdbc.sql("""
                    UPDATE delivery SET status = 'DELIVERY_STATUS.CANCELED', cancel_reason = ?, updated_by = ? WHERE delivery_id = ?""")
                    .params(reason, by, deliveryId).update();
        } else {
            // 배송 행이 생기기 전(V21 이전)에 지시한 출고
            jdbc.sql("""
                    UPDATE shipment SET status = 'SHIPMENT_STATUS.CANCELED', canceled_at = NOW(3), cancel_reason = ?, updated_by = ?
                     WHERE shipment_id = ?""").params(reason, by, shipmentId).update();
        }
        if (resend) {
            // 재발송: 주문 상품은 "배송 중(분실)" 그대로. 재발송용 재고 예약만 풀어요 → 분실·반송 화면에서 다시 재발송·분실 환불을 골라요
            jdbc.sql("""
                    UPDATE stock_reservation r JOIN shipment_item si ON si.stock_reservation_id = r.stock_reservation_id
                       SET r.status = 'RESERVATION_STATUS.RELEASED', r.release_reason_type = 'RESERVATION_RELEASE_REASON_TYPE.ADMIN', r.updated_by = ?
                     WHERE si.shipment_id = ? AND r.reservation_purpose_type = 'RESERVATION_PURPOSE_TYPE.RESEND'
                       AND r.status = 'RESERVATION_STATUS.RESERVED'""").params(by, shipmentId).update();
            return;
        }
        if (!seqs.isEmpty()) {
            session.set(DbSession.ITEM_REASON_TYPE, "SHIPMENT_CANCEL");
            session.set(DbSession.ITEM_REASON, "출고 취소 " + shipmentNo + ": " + reason);
            String in = String.join(",", seqs.stream().map(String::valueOf).toList());
            jdbc.sql("UPDATE order_item SET status = 'ORDER_ITEM_STATUS.PAID', updated_by = ? WHERE order_id = ? AND status = 'ORDER_ITEM_STATUS.PREPARING' AND order_item_seq IN (" + in + ")")
                    .params(by, orderId).update();
        }
    }

    // ================================================================ 배송 보류

    /** 배송 보류 걸기: "출고 보류" 메모(처리 필요). 출고 지시 전 주문만 */
    public BulkResult hold(ActiveAdmin admin, List<String> orderNos, String reason) {
        require(admin, VIEW_ROLES, "배송 보류는 최고 관리자·고객센터·물류센터 역할만 할 수 있어요");
        String why = requiredReason(reason, "배송 보류 사유");
        List<String> keys = distinct(orderNos, "주문");
        List<String> ok = new ArrayList<>();
        List<Failure> failed = new ArrayList<>();
        for (String no : keys) {
            try {
                tx.executeWithoutResult(st -> holdOne(admin, no, why));
                ok.add(no);
            } catch (BusinessRuleException e) {
                failed.add(new Failure(no, e.getMessage()));
            } catch (DataAccessException e) {
                failed.add(new Failure(no, dbMessage(e, "배송 보류를 저장하지 못했어요")));
            }
        }
        return new BulkResult(ok, failed);
    }

    private void holdOne(ActiveAdmin admin, String orderNo, String reason) {
        String by = actor(admin);
        Map<String, Object> o = lockOrder(orderNo);
        long orderId = ((Number) o.get("order_id")).longValue();
        if (!"ORDER_STATUS.PAID".equals(o.get("status"))) throw new BusinessRuleException("결제 완료된 주문만 보류할 수 있어요");
        if (openHold(orderId)) throw new BusinessRuleException("이미 배송 보류 중이에요");
        long waiting = jdbc.sql("SELECT COUNT(*) FROM order_item WHERE order_id = ? AND status = 'ORDER_ITEM_STATUS.PAID'").param(orderId)
                .query(Long.class).single();
        if (waiting == 0) throw new BusinessRuleException("이미 출고 지시된 주문이에요. 배송 대기에서 출고를 취소한 뒤 보류해 주세요");
        jdbc.sql("""
                INSERT INTO order_admin_memo (order_id, memo_seq, memo_type, memo_content, written_by_admin_id, status,
                                              destroy_scheduled_at, created_by, updated_by)
                SELECT ?, IFNULL(MAX(memo_seq), 0) + 1, 'MEMO_TYPE.SHIP_HOLD', ?, ?, 'MEMO_STATUS.NEEDED', NOW(3) + INTERVAL 3 YEAR, ?, ?
                  FROM order_admin_memo WHERE order_id = ?""")
                .params(orderId, reason, admin.adminId(), by, by, orderId).update();
    }

    /** 배송 보류 풀기: 열린 "출고 보류" 메모를 처리 완료로 (내용은 고치지 않아요) */
    public BulkResult release(ActiveAdmin admin, List<String> orderNos) {
        require(admin, VIEW_ROLES, "배송 보류 해제는 최고 관리자·고객센터·물류센터 역할만 할 수 있어요");
        List<String> keys = distinct(orderNos, "주문");
        List<String> ok = new ArrayList<>();
        List<Failure> failed = new ArrayList<>();
        for (String no : keys) {
            try {
                tx.executeWithoutResult(st -> {
                    String by = actor(admin);
                    long orderId = ((Number) lockOrder(no).get("order_id")).longValue();
                    int n = jdbc.sql("""
                            UPDATE order_admin_memo SET status = 'MEMO_STATUS.DONE', processed_by_admin_id = ?, processed_at = NOW(3), updated_by = ?
                             WHERE order_id = ? AND memo_type = 'MEMO_TYPE.SHIP_HOLD' AND status = 'MEMO_STATUS.NEEDED'""")
                            .params(admin.adminId(), by, orderId).update();
                    if (n == 0) throw new BusinessRuleException("배송 보류 중인 주문이 아니에요");
                });
                ok.add(no);
            } catch (BusinessRuleException e) {
                failed.add(new Failure(no, e.getMessage()));
            } catch (DataAccessException e) {
                failed.add(new Failure(no, dbMessage(e, "보류 해제를 저장하지 못했어요")));
            }
        }
        return new BulkResult(ok, failed);
    }

    // ================================================================ 도우미

    static void require(ActiveAdmin admin, String permission, String message) {
        if (admin == null || !admin.can(permission)) throw new BusinessRuleException(message);
    }

    private String actor(ActiveAdmin admin) {
        session.set(DbSession.ADMIN_ID, admin.adminId());
        return "ADMIN:" + admin.adminId();
    }

    /** 주문 행을 잠가요: 두 관리자가 같은 주문을 동시에 눌러도 차례로 처리돼요 */
    private Map<String, Object> lockOrder(String orderNo) {
        return jdbc.sql("SELECT order_id, status FROM orders WHERE order_no = ? FOR UPDATE").param(orderNo)
                .query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("주문을 찾을 수 없어요"));
    }

    private boolean openHold(long orderId) {
        return jdbc.sql("""
                SELECT COUNT(*) FROM order_admin_memo WHERE order_id = ? AND memo_type = 'MEMO_TYPE.SHIP_HOLD' AND status = 'MEMO_STATUS.NEEDED'""")
                .param(orderId).query(Long.class).single() > 0;
    }

    static List<String> distinct(List<String> keys, String what) {
        List<String> list = keys == null ? List.of() : keys.stream().filter(k -> k != null && !k.isBlank()).map(String::trim).distinct().toList();
        if (list.isEmpty()) throw new BusinessRuleException(what + "을 골라 주세요");
        if (list.size() > MAX_BULK) throw new BusinessRuleException("한 번에 " + MAX_BULK + "건까지 처리할 수 있어요");
        return list;
    }

    static String requiredReason(String reason, String name) {
        String r = reason == null ? "" : reason.trim();
        if (r.isEmpty()) throw new BusinessRuleException(name + "를 적어 주세요");
        if (r.length() > 300) throw new BusinessRuleException(name + "는 300자까지예요");
        return r;
    }

    /** 트리거 메시지([T17] …)는 그대로 보여 주고, 나머지 DB 오류는 일반 문구로 */
    static String dbMessage(DataAccessException e, String fallback) {
        String m = String.valueOf(e.getMostSpecificCause().getMessage());
        return m.matches("(?s).*\\[T\\d+\\].*") ? m.replaceAll("(?s).*(\\[T\\d+\\][^\\n]*).*", "$1") : fallback;
    }
}
