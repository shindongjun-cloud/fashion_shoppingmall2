package com.fashionshop.purchase;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.inventory.AdminInventoryService;

/**
 * 완제품 발주 (축소 설계 06-inventory 5·6, 입고 7·8, T16).
 * 흐름: 작성 중 → 발주 확정(거래처가 수량·날짜 확인) → 입고(들어온 만큼, 정상·불량) → 부분 입고 / 입고 완료 (T16이 자동).
 * 덜 들어온 잔량을 더 받지 않으면 "발주 마감"(사유 필수), 아무것도 안 들어왔으면 "발주 취소".
 * 입고 누계는 앱이 직접 못 바꿔요: 입고를 확정하면 T16이 발주 품목 누계·상태와 발주 상태를 맞춰요(초과 입고는 CHECK가 거부)
 */
@Service
public class PurchaseOrderService {

    static final String VIEW_ROLES = PartnerService.VIEW_ROLES;
    /** 발주서 만들기·확정·마감·취소 (사는 쪽) */
    static final String ORDER_ROLES = com.fashionshop.admin.AdminPermissions.PURCHASE_ORDER;
    /** 입고 처리 (받는 쪽) */
    static final String RECEIVE_ROLES = com.fashionshop.admin.AdminPermissions.PURCHASE_RECEIVE;
    static final int MAX_QTY = 10_000;

    private final JdbcClient jdbc;
    private final PartnerService partners;
    private final AdminInventoryService inventory;

    public PurchaseOrderService(JdbcClient jdbc, PartnerService partners, AdminInventoryService inventory) {
        this.jdbc = jdbc;
        this.partners = partners;
        this.inventory = inventory;
    }

    // ================================================================ 화면 값

    public record ItemForm(long skuId, int quantity, long unitPrice, LocalDate expectedDate) {
    }

    public record OrderForm(Long partnerId, Long locationId, String memo, List<ItemForm> items) {
    }

    public record OrderRow(String no, String status, String partnerName, LocalDate orderedDate, int itemCount, long orderQty, long receivedQty,
                           long amount, LocalDate nextExpected, LocalDateTime createdAt, String createdBy) {
    }

    public record ItemRow(int seq, long skuId, String skuCode, String productName, String colorName, String sizeName, int orderQty, int receivedQty,
                          long unitPrice, LocalDate expectedDate, String dateChangeReason, String status) {
    }

    public record ReceiptRow(String no, LocalDateTime confirmedAt, String invoiceNo, String memo, long normal, long defect, String by,
                             List<String> lines) {
    }

    public record OrderDetail(String no, String status, long partnerId, String partnerName, String partnerStatus, String partnerPhone,
                              String partnerEmail, long locationId, String locationName, LocalDate orderedDate, LocalDateTime confirmedAt,
                              String closeReason, String memo, LocalDateTime createdAt, String createdBy, List<ItemRow> items,
                              List<ReceiptRow> receipts) {
    }

    public record ReceiveLine(int seq, int normal, int defect) {
    }

    /** 발주서 만들기 화면에 미리 채울 SKU 정보 (재고 부족 화면에서 넘어올 때) */
    public record SkuSuggestion(long skuId, String skuCode, String productName, String colorName, String sizeName, long listPrice,
                                long available, long sold30d, long incoming, int suggestedQty, long suggestedUnitPrice) {
    }

    // ================================================================ 목록 · 상세

    /** status: ALL 또는 DRAFT·CONFIRMED·PARTIAL_RECEIVED·RECEIVED·CLOSED·CANCELED. keyword = 발주번호·거래처 이름. 기간 = 만든 날 */
    @Transactional(readOnly = true)
    public List<OrderRow> list(ActiveAdmin admin, String status, LocalDate from, LocalDate to, String keyword) {
        PartnerService.require(admin, VIEW_ROLES, "발주는 최고 관리자·물류센터·상품 MD·고객센터·재무 역할만 볼 수 있어요");
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> params = new ArrayList<>();
        if (status != null && !status.isBlank() && !"ALL".equals(status)) {
            where.append(" AND o.status = ?");
            params.add("PURCHASE_ORDER_STATUS." + status);
        }
        if (from != null) { where.append(" AND o.created_at >= ?"); params.add(from.atStartOfDay()); }
        if (to != null) { where.append(" AND o.created_at < ?"); params.add(to.plusDays(1).atStartOfDay()); }
        String k = keyword == null ? "" : keyword.strip();
        if (!k.isEmpty()) {
            where.append(" AND (o.purchase_order_no LIKE ? OR p.partner_name LIKE ?)");
            params.add(k.toUpperCase() + "%");
            params.add("%" + k.replace("%", "") + "%");
        }
        return jdbc.sql("""
                SELECT o.purchase_order_no, o.status, p.partner_name, o.ordered_date, o.created_at, o.created_by,
                       COUNT(i.purchase_order_item_seq) AS item_count, IFNULL(SUM(i.order_quantity), 0) AS order_qty,
                       IFNULL(SUM(i.received_quantity), 0) AS received_qty, IFNULL(SUM(i.order_quantity * i.order_unit_price), 0) AS amount,
                       MIN(IF(i.status IN ('PURCHASE_ORDER_ITEM_STATUS.WAITING', 'PURCHASE_ORDER_ITEM_STATUS.PARTIAL_RECEIVED'), i.expected_receipt_date, NULL)) AS next_expected
                  FROM purchase_order o JOIN partner p ON p.partner_id = o.supplier_partner_id
                  LEFT JOIN purchase_order_item i ON i.purchase_order_id = o.purchase_order_id""" + where + """
                 GROUP BY o.purchase_order_id, o.purchase_order_no, o.status, p.partner_name, o.ordered_date, o.created_at, o.created_by
                 ORDER BY o.created_at DESC, o.purchase_order_no DESC LIMIT 500""").params(params)
                .query((rs, i) -> new OrderRow(rs.getString("purchase_order_no"), PartnerService.code(rs.getString("status")),
                        rs.getString("partner_name"), rs.getObject("ordered_date", LocalDate.class), rs.getInt("item_count"), rs.getLong("order_qty"),
                        rs.getLong("received_qty"), rs.getLong("amount"), rs.getObject("next_expected", LocalDate.class),
                        rs.getTimestamp("created_at").toLocalDateTime(), actorName(rs.getString("created_by"))))
                .list();
    }

    @Transactional(readOnly = true)
    public OrderDetail detail(ActiveAdmin admin, String no) {
        PartnerService.require(admin, VIEW_ROLES, "발주는 최고 관리자·물류센터·상품 MD·고객센터·재무 역할만 볼 수 있어요");
        Map<String, Object> o = jdbc.sql("""
                SELECT o.*, p.partner_name, p.status AS partner_status, p.main_phone, p.main_email, l.location_name
                  FROM purchase_order o JOIN partner p ON p.partner_id = o.supplier_partner_id
                  JOIN stock_location l ON l.stock_location_id = o.receive_location_id WHERE o.purchase_order_no = ?""")
                .param(no).query().listOfRows().stream().findFirst().orElseThrow(() -> new BusinessRuleException("발주를 찾지 못했어요"));
        long id = ((Number) o.get("purchase_order_id")).longValue();
        List<ItemRow> items = jdbc.sql("""
                SELECT i.purchase_order_item_seq, i.sku_id, k.sku_code, pr.product_name, c.color_name, z.size_name, i.order_quantity, i.received_quantity,
                       i.order_unit_price, i.expected_receipt_date, i.expected_date_change_reason, i.status
                  FROM purchase_order_item i JOIN sku k ON k.sku_id = i.sku_id JOIN product pr ON pr.product_id = k.product_id
                  JOIN product_color pc ON pc.product_color_id = k.product_color_id JOIN color c ON c.color_id = pc.color_id
                  JOIN size z ON z.size_id = k.size_id
                 WHERE i.purchase_order_id = ? ORDER BY i.purchase_order_item_seq""").param(id)
                .query((rs, i) -> new ItemRow(rs.getInt(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
                        rs.getInt(7), rs.getInt(8), rs.getLong(9), rs.getObject(10, LocalDate.class), rs.getString(11), PartnerService.code(rs.getString(12))))
                .list();
        List<ReceiptRow> receipts = new ArrayList<>();
        for (var r : jdbc.sql("""
                SELECT r.receipt_id, r.receipt_no, r.confirmed_at, r.supplier_invoice_no, r.receipt_memo, r.created_by
                  FROM receipt r WHERE r.purchase_order_id = ? AND r.status = 'RECEIPT_STATUS.CONFIRMED' ORDER BY r.confirmed_at""").param(id)
                .query().listOfRows()) {
            long rid = ((Number) r.get("receipt_id")).longValue();
            List<String> lines = new ArrayList<>();
            long normal = 0, defect = 0;
            for (var it : jdbc.sql("""
                    SELECT k.sku_code, ri.normal_quantity, ri.defect_quantity FROM receipt_item ri JOIN sku k ON k.sku_id = ri.sku_id
                     WHERE ri.receipt_id = ? ORDER BY ri.receipt_item_seq""").param(rid).query().listOfRows()) {
                int n = ((Number) it.get("normal_quantity")).intValue();
                int d = ((Number) it.get("defect_quantity")).intValue();
                normal += n;
                defect += d;
                lines.add(it.get("sku_code") + " 정상 " + n + (d > 0 ? " · 불량 " + d : ""));
            }
            receipts.add(new ReceiptRow((String) r.get("receipt_no"), toTime(r.get("confirmed_at")),
                    (String) r.get("supplier_invoice_no"), (String) r.get("receipt_memo"), normal, defect, actorName((String) r.get("created_by")), lines));
        }
        return new OrderDetail(no, PartnerService.code((String) o.get("status")), ((Number) o.get("supplier_partner_id")).longValue(),
                (String) o.get("partner_name"), PartnerService.code((String) o.get("partner_status")), (String) o.get("main_phone"),
                (String) o.get("main_email"), ((Number) o.get("receive_location_id")).longValue(), (String) o.get("location_name"),
                toDate(o.get("ordered_date")), toTime(o.get("confirmed_at")), (String) o.get("close_reason"), (String) o.get("purchase_order_memo"),
                toTime(o.get("created_at")), actorName((String) o.get("created_by")), items, receipts);
    }

    /** 발주서에 미리 채울 값: 추천 수량 = 안전 재고 + 30일 판매 − 판매 가능 − 이미 입고 예정 (최소 10개), 단가 = 정가의 40%(100원 단위) */
    @Transactional(readOnly = true)
    public List<SkuSuggestion> suggest(ActiveAdmin admin, List<Long> skuIds) {
        PartnerService.require(admin, ORDER_ROLES, "발주서는 최고 관리자·상품 MD 역할만 만들 수 있어요");
        if (skuIds == null || skuIds.isEmpty()) return List.of();
        int safety = jdbc.sql("SELECT COALESCE(MAX(CAST(setting_value AS SIGNED)), 0) FROM common_code WHERE code_id = 'INVENTORY_SETTING.SAFETY_STOCK'")
                .query(Integer.class).single();
        List<SkuSuggestion> out = new ArrayList<>();
        for (long skuId : skuIds.stream().distinct().limit(100).toList()) {
            jdbc.sql("""
                    SELECT k.sku_id, k.sku_code, p.product_name, c.color_name, z.size_name,
                           IFNULL((SELECT pp.list_price FROM product_price pp WHERE pp.product_id = p.product_id AND pp.status = 'PRICE_STATUS.CONFIRMED'
                                    AND pp.start_at <= NOW(3) ORDER BY pp.start_at DESC LIMIT 1), 0) AS list_price,
                           IFNULL((SELECT SUM(b.on_hand_quantity - b.reserved_quantity) FROM stock_balance b JOIN stock_location l ON l.stock_location_id = b.stock_location_id
                                    WHERE b.sku_id = k.sku_id AND b.grade_type = 'STOCK_GRADE.NORMAL' AND l.is_sellable = 1), 0) AS available,
                           (SELECT COUNT(*) FROM order_item oi JOIN orders o ON o.order_id = oi.order_id WHERE oi.sku_id = k.sku_id
                               AND o.paid_at >= NOW(3) - INTERVAL 30 DAY AND oi.status NOT IN ('ORDER_ITEM_STATUS.AWAITING_PAYMENT', 'ORDER_ITEM_STATUS.CANCELED')) AS sold30d,
                           (SELECT IFNULL(SUM(poi.order_quantity - poi.received_quantity), 0) FROM purchase_order_item poi
                              JOIN purchase_order po ON po.purchase_order_id = poi.purchase_order_id
                             WHERE poi.sku_id = k.sku_id AND po.status IN ('PURCHASE_ORDER_STATUS.CONFIRMED', 'PURCHASE_ORDER_STATUS.PARTIAL_RECEIVED')
                               AND poi.status IN ('PURCHASE_ORDER_ITEM_STATUS.WAITING', 'PURCHASE_ORDER_ITEM_STATUS.PARTIAL_RECEIVED')) AS incoming
                      FROM sku k JOIN product p ON p.product_id = k.product_id
                      JOIN product_color pc ON pc.product_color_id = k.product_color_id JOIN color c ON c.color_id = pc.color_id
                      JOIN size z ON z.size_id = k.size_id WHERE k.sku_id = ?""").param(skuId)
                    .query((rs, i) -> {
                        long price = rs.getLong("list_price");
                        long available = rs.getLong("available");
                        long sold = rs.getLong("sold30d");
                        long incoming = rs.getLong("incoming");
                        int qty = (int) Math.max(10, Math.min(MAX_QTY, safety + sold - available - incoming));
                        return new SkuSuggestion(rs.getLong("sku_id"), rs.getString("sku_code"), rs.getString("product_name"), rs.getString("color_name"),
                                rs.getString("size_name"), price, available, sold, incoming, qty, Math.round(price * 0.4 / 100.0) * 100);
                    })
                    .optional().ifPresent(out::add);
        }
        return out;
    }

    // ================================================================ 만들기 · 고치기 (작성 중)

    @Transactional
    public String create(ActiveAdmin admin, OrderForm f) {
        PartnerService.require(admin, ORDER_ROLES, "발주서는 최고 관리자·상품 MD 역할만 만들 수 있어요");
        check(f);
        String by = partners.actor(admin);
        String no = null;
        for (int attempt = 0; attempt < 5 && no == null; attempt++) {
            String prefix = "PO-" + jdbc.sql("SELECT DATE_FORMAT(NOW(), '%y%m')").query(String.class).single() + "-";
            int next = jdbc.sql("SELECT IFNULL(MAX(CAST(SUBSTRING(purchase_order_no, 9) AS UNSIGNED)), 0) + 1 FROM purchase_order WHERE purchase_order_no LIKE ?")
                    .param(prefix + "%").query(Integer.class).single();
            String candidate = prefix + String.format("%04d", next);
            try {
                jdbc.sql("""
                        INSERT INTO purchase_order (purchase_order_no, supplier_partner_id, receive_location_id, ordered_date, purchase_order_memo, created_by, updated_by)
                        VALUES (?, ?, ?, CURDATE(), ?, ?, ?)""")
                        .params(candidate, f.partnerId(), f.locationId(), memo(f.memo()), by, by).update();
                no = candidate;
            } catch (DuplicateKeyException e) {
                // 동시에 같은 번호: 다시 계산
            }
        }
        if (no == null) throw new BusinessRuleException("발주번호를 만들지 못했어요. 다시 시도해 주세요");
        long id = jdbc.sql("SELECT purchase_order_id FROM purchase_order WHERE purchase_order_no = ?").param(no).query(Long.class).single();
        insertItems(id, f.items(), by);
        return no;
    }

    /** 작성 중일 때만: 거래처·위치·비고·품목을 통째로 바꿔요 */
    @Transactional
    public void update(ActiveAdmin admin, String no, OrderForm f) {
        PartnerService.require(admin, ORDER_ROLES, "발주서는 최고 관리자·상품 MD 역할만 고칠 수 있어요");
        long id = lock(no, Set.of("DRAFT"), "작성 중인 발주서만 고칠 수 있어요 (확정한 뒤에는 입고 예정일만 바꿀 수 있어요)");
        check(f);
        String by = partners.actor(admin);
        jdbc.sql("UPDATE purchase_order SET supplier_partner_id = ?, receive_location_id = ?, purchase_order_memo = ?, updated_by = ? WHERE purchase_order_id = ?")
                .params(f.partnerId(), f.locationId(), memo(f.memo()), by, id).update();
        jdbc.sql("DELETE FROM purchase_order_item WHERE purchase_order_id = ?").param(id).update();
        insertItems(id, f.items(), by);
    }

    private void insertItems(long id, List<ItemForm> items, String by) {
        int seq = 0;
        for (ItemForm it : items) {
            seq++;
            jdbc.sql("""
                    INSERT INTO purchase_order_item (purchase_order_id, purchase_order_item_seq, sku_id, order_quantity, order_unit_price, expected_receipt_date,
                                                     created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(id, seq, it.skuId(), it.quantity(), it.unitPrice(), it.expectedDate(), by, by).update();
        }
    }

    private void check(OrderForm f) {
        List<String> problems = new ArrayList<>();
        if (f.partnerId() == null) problems.add("거래처를 골라 주세요");
        else {
            String st = jdbc.sql("SELECT status FROM partner WHERE partner_id = ?").param(f.partnerId()).query(String.class).optional().orElse(null);
            if (st == null) problems.add("거래처를 찾지 못했어요");
            else if (!"PARTNER_STATUS.ACTIVE".equals(st)) problems.add("거래 중지된 거래처에는 새로 발주할 수 없어요");
        }
        if (f.locationId() == null || jdbc.sql("SELECT COUNT(*) FROM stock_location WHERE stock_location_id = ? AND status = 'USE_STATUS.ACTIVE'")
                .param(f.locationId()).query(Long.class).single() == 0) problems.add("입고 위치를 골라 주세요");
        if (f.memo() != null && f.memo().strip().length() > 1000) problems.add("비고는 1,000자까지예요");
        if (f.items() == null || f.items().isEmpty()) problems.add("발주할 SKU를 한 개 이상 넣어 주세요");
        else {
            LocalDate today = jdbc.sql("SELECT CURDATE()").query(LocalDate.class).single();
            Set<Long> seen = new HashSet<>();
            for (ItemForm it : f.items()) {
                if (!seen.add(it.skuId())) { problems.add("[IV-54] 한 발주에 같은 SKU는 한 번만 넣어요"); break; }
                if (jdbc.sql("SELECT COUNT(*) FROM sku WHERE sku_id = ?").param(it.skuId()).query(Long.class).single() == 0) {
                    problems.add("없는 SKU예요 (" + it.skuId() + ")");
                    break;
                }
                if (it.quantity() < 1 || it.quantity() > MAX_QTY) { problems.add("[IV-54] 발주 수량은 1~10,000개예요"); break; }
                if (it.unitPrice() < 0 || it.unitPrice() > 100_000_000) { problems.add("발주 단가가 올바르지 않아요"); break; }
                if (it.expectedDate() == null || it.expectedDate().isBefore(today)) { problems.add("입고 예정일은 오늘 이후로 적어 주세요"); break; }
            }
        }
        if (!problems.isEmpty()) throw new BusinessRuleException(problems);
    }

    // ================================================================ 확정 · 날짜 변경 · 마감 · 취소

    /** 거래처가 수량·날짜를 확인했어요. 거래 중인 거래처만. 발주 일자 = 확정한 날 */
    @Transactional
    public void confirm(ActiveAdmin admin, String no) {
        PartnerService.require(admin, ORDER_ROLES, "발주 확정은 최고 관리자·상품 MD 역할만 할 수 있어요");
        long id = lock(no, Set.of("DRAFT"), "작성 중인 발주서만 확정할 수 있어요");
        String partnerStatus = jdbc.sql("SELECT p.status FROM purchase_order o JOIN partner p ON p.partner_id = o.supplier_partner_id WHERE o.purchase_order_id = ?")
                .param(id).query(String.class).single();
        if (!"PARTNER_STATUS.ACTIVE".equals(partnerStatus)) throw new BusinessRuleException("거래 중지된 거래처의 발주는 확정할 수 없어요");
        if (jdbc.sql("SELECT COUNT(*) FROM purchase_order_item WHERE purchase_order_id = ?").param(id).query(Long.class).single() == 0) {
            throw new BusinessRuleException("품목이 없는 발주서는 확정할 수 없어요");
        }
        jdbc.sql("""
                UPDATE purchase_order SET status = 'PURCHASE_ORDER_STATUS.CONFIRMED', confirmed_at = NOW(3), ordered_date = CURDATE(), updated_by = ?
                 WHERE purchase_order_id = ?""").params(partners.actor(admin), id).update();
    }

    /** 확정 뒤 입고 예정일이 바뀌면 사유가 꼭 있어야 해요 */
    @Transactional
    public void changeExpectedDate(ActiveAdmin admin, String no, int seq, LocalDate date, String reason) {
        if (admin == null || !(admin.can(ORDER_ROLES) || admin.can(RECEIVE_ROLES))) throw new BusinessRuleException("입고 예정일은 최고 관리자·상품 MD·물류센터 역할만 바꿀 수 있어요");   // 발주 또는 입고 권한
        long id = lock(no, Set.of("CONFIRMED", "PARTIAL_RECEIVED"), "확정했고 아직 다 들어오지 않은 발주만 날짜를 바꿀 수 있어요");
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) throw new BusinessRuleException("입고 예정일을 바꾸는 사유를 적어 주세요 (예: 원단 입고 지연)");
        if (date == null || date.isBefore(jdbc.sql("SELECT CURDATE()").query(LocalDate.class).single())) throw new BusinessRuleException("입고 예정일은 오늘 이후로 적어 주세요");
        int n = jdbc.sql("""
                UPDATE purchase_order_item SET expected_receipt_date = ?, expected_date_change_reason = ?, updated_by = ?
                 WHERE purchase_order_id = ? AND purchase_order_item_seq = ?
                   AND status IN ('PURCHASE_ORDER_ITEM_STATUS.WAITING', 'PURCHASE_ORDER_ITEM_STATUS.PARTIAL_RECEIVED')""")
                .params(date, cut(why, 300), partners.actor(admin), id, seq).update();
        if (n == 0) throw new BusinessRuleException("다 들어왔거나 마감한 품목은 날짜를 바꿀 수 없어요");
    }

    /** 덜 들어온 잔량을 더 받지 않아요. 부분 입고 상태에서만 (아무것도 안 들어왔으면 취소) */
    @Transactional
    public void close(ActiveAdmin admin, String no, String reason) {
        PartnerService.require(admin, ORDER_ROLES, "발주 마감은 최고 관리자·상품 MD 역할만 할 수 있어요");
        long id = lock(no, Set.of("PARTIAL_RECEIVED"), "일부만 들어온 발주만 마감할 수 있어요 (하나도 안 들어왔으면 취소해 주세요)");
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) throw new BusinessRuleException("[IV-51] 마감 사유를 적어 주세요 (예: 원단 단종으로 잔량 생산 불가)");
        String by = partners.actor(admin);
        jdbc.sql("""
                UPDATE purchase_order_item SET status = 'PURCHASE_ORDER_ITEM_STATUS.CLOSED', updated_by = ?
                 WHERE purchase_order_id = ? AND status IN ('PURCHASE_ORDER_ITEM_STATUS.WAITING', 'PURCHASE_ORDER_ITEM_STATUS.PARTIAL_RECEIVED')""")
                .params(by, id).update();
        jdbc.sql("UPDATE purchase_order SET status = 'PURCHASE_ORDER_STATUS.CLOSED', close_reason = ?, updated_by = ? WHERE purchase_order_id = ?")
                .params(cut(why, 300), by, id).update();
    }

    /** 작성 중이거나, 확정했지만 아직 하나도 안 들어온 발주만 취소 */
    @Transactional
    public void cancel(ActiveAdmin admin, String no) {
        PartnerService.require(admin, ORDER_ROLES, "발주 취소는 최고 관리자·상품 MD 역할만 할 수 있어요");
        long id = lock(no, Set.of("DRAFT", "CONFIRMED"), "작성 중이거나 아직 안 들어온 발주만 취소할 수 있어요 (일부 들어왔으면 마감)");
        if (jdbc.sql("SELECT IFNULL(SUM(received_quantity), 0) FROM purchase_order_item WHERE purchase_order_id = ?").param(id).query(Long.class).single() > 0) {
            throw new BusinessRuleException("이미 입고된 발주는 취소할 수 없어요. 마감해 주세요");
        }
        String by = partners.actor(admin);
        jdbc.sql("UPDATE purchase_order_item SET status = 'PURCHASE_ORDER_ITEM_STATUS.CLOSED', updated_by = ? WHERE purchase_order_id = ?").params(by, id).update();
        jdbc.sql("UPDATE purchase_order SET status = 'PURCHASE_ORDER_STATUS.CANCELED', updated_by = ? WHERE purchase_order_id = ?").params(by, id).update();
    }

    // ================================================================ 입고 (들어온 만큼)

    /**
     * 발주 입고 1건: 품목마다 정상·불량 수량. 남은 수량을 넘으면 거절(IV-55).
     * 입고 → 입고 품목(발주 품목 순번) → 원장(정상·불량) → 입고 확정 → T16이 발주 누계·상태를 맞춰요
     */
    @Transactional
    public String receive(ActiveAdmin admin, String no, String invoiceNo, String memo, List<ReceiveLine> lines) {
        PartnerService.require(admin, RECEIVE_ROLES, "입고 처리는 최고 관리자·물류센터 역할만 할 수 있어요");
        long id = lock(no, Set.of("CONFIRMED", "PARTIAL_RECEIVED"), "확정했고 아직 다 들어오지 않은 발주만 입고할 수 있어요");
        List<ReceiveLine> real = lines == null ? List.of() : lines.stream().filter(l -> l.normal() != 0 || l.defect() != 0).toList();
        if (real.isEmpty()) throw new BusinessRuleException("들어온 수량을 한 개 이상 적어 주세요");
        Map<String, Object> o = jdbc.sql("SELECT supplier_partner_id, receive_location_id FROM purchase_order WHERE purchase_order_id = ?").param(id).query().singleRow();
        long partnerId = ((Number) o.get("supplier_partner_id")).longValue();
        long locationId = ((Number) o.get("receive_location_id")).longValue();
        Set<Integer> seen = new HashSet<>();
        List<Object[]> checked = new ArrayList<>();
        for (ReceiveLine l : real) {
            if (!seen.add(l.seq())) throw new BusinessRuleException("같은 품목을 두 번 적었어요");
            if (l.normal() < 0 || l.defect() < 0) throw new BusinessRuleException("수량은 0 이상이에요");
            Map<String, Object> it = jdbc.sql("""
                    SELECT sku_id, order_quantity, received_quantity, status FROM purchase_order_item WHERE purchase_order_id = ? AND purchase_order_item_seq = ?""")
                    .params(id, l.seq()).query().listOfRows().stream().findFirst().orElseThrow(() -> new BusinessRuleException("발주 품목을 찾지 못했어요"));
            String st = (String) it.get("status");
            if (!"PURCHASE_ORDER_ITEM_STATUS.WAITING".equals(st) && !"PURCHASE_ORDER_ITEM_STATUS.PARTIAL_RECEIVED".equals(st)) {
                throw new BusinessRuleException("다 들어왔거나 마감한 품목이에요");
            }
            int remain = ((Number) it.get("order_quantity")).intValue() - ((Number) it.get("received_quantity")).intValue();
            if (l.normal() + l.defect() > remain) {
                throw new BusinessRuleException("[IV-55] 발주보다 많이 받을 수 없어요 (" + l.seq() + "번 품목 남은 수량 " + remain + "개)");
            }
            checked.add(new Object[] { l, ((Number) it.get("sku_id")).longValue() });
        }
        String by = partners.actor(admin);
        String receiptNo = inventory.number("RC");
        String invoice = invoiceNo == null || invoiceNo.isBlank() ? null : cut(invoiceNo.strip(), 50);
        jdbc.sql("""
                INSERT INTO receipt (receipt_no, receipt_type, purchase_order_id, supplier_partner_id, receive_location_id, supplier_invoice_no, arrived_at,
                                     receipt_memo, created_by, updated_by)
                VALUES (?, 'RECEIPT_TYPE.PURCHASE', ?, ?, ?, ?, NOW(3), ?, ?, ?)""")
                .params(receiptNo, id, partnerId, locationId, invoice, memo == null || memo.isBlank() ? null : cut(memo.strip(), 1000), by, by).update();
        long receiptId = jdbc.sql("SELECT receipt_id FROM receipt WHERE receipt_no = ?").param(receiptNo).query(Long.class).single();
        int seq = 0;
        for (Object[] c : checked) {
            ReceiveLine l = (ReceiveLine) c[0];
            long skuId = (long) c[1];
            seq++;
            jdbc.sql("""
                    INSERT INTO receipt_item (receipt_id, receipt_item_seq, purchase_order_id, purchase_order_item_seq, sku_id, received_quantity,
                                              normal_quantity, defect_quantity, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(receiptId, seq, id, l.seq(), skuId, l.normal() + l.defect(), l.normal(), l.defect(), by, by).update();
            if (l.normal() > 0) inventory.receiptLedger(skuId, locationId, "STOCK_GRADE.NORMAL", l.normal(), receiptId, seq, by);
            if (l.defect() > 0) inventory.receiptLedger(skuId, locationId, "STOCK_GRADE.DEFECT", l.defect(), receiptId, seq, by);
        }
        try {
            jdbc.sql("""
                    UPDATE receipt SET status = 'RECEIPT_STATUS.CONFIRMED', confirmed_at = NOW(3), inspected_by_id = ?, updated_by = ? WHERE receipt_id = ?""")
                    .params(admin.adminId(), by, receiptId).update();
        } catch (DataAccessException e) {
            throw new BusinessRuleException("입고를 확정하지 못했어요: " + root(e));
        }
        return receiptNo;
    }

    // ================================================================ 도우미

    /** 발주 행을 잠그고 상태를 확인 (두 관리자가 동시에 입고·마감해도 차례로) */
    private long lock(String no, Set<String> allowed, String message) {
        Map<String, Object> o = jdbc.sql("SELECT purchase_order_id, status FROM purchase_order WHERE purchase_order_no = ? FOR UPDATE").param(no)
                .query().listOfRows().stream().findFirst().orElseThrow(() -> new BusinessRuleException("발주를 찾지 못했어요"));
        if (!allowed.contains(PartnerService.code((String) o.get("status")))) throw new BusinessRuleException(message);
        return ((Number) o.get("purchase_order_id")).longValue();
    }

    private String actorName(String createdBy) {
        if (createdBy == null) return null;
        if (createdBy.startsWith("ADMIN:")) {
            return jdbc.sql("SELECT admin_name FROM admin WHERE admin_id = ?").param(Long.parseLong(createdBy.substring(6))).query(String.class)
                    .optional().orElse(createdBy);
        }
        return "시스템";
    }

    private static String memo(String m) {
        return m == null || m.isBlank() ? null : m.strip();
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String root(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) t = t.getCause();
        return t.getMessage();
    }

    private static LocalDate toDate(Object o) {
        if (o == null) return null;
        if (o instanceof LocalDate d) return d;
        if (o instanceof java.sql.Date d) return d.toLocalDate();
        return LocalDate.parse(o.toString());
    }

    private static LocalDateTime toTime(Object o) {
        if (o == null) return null;
        if (o instanceof LocalDateTime t) return t;
        if (o instanceof java.sql.Timestamp t) return t.toLocalDateTime();
        return LocalDateTime.parse(o.toString().replace(' ', 'T'));
    }
}
