package com.fashionshop.inventory;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 관리자 재고 관리 (카페24 "재고 관리·품절 재고 관리·안전 재고 관리" 참고).
 * - 재고는 원장(stock_ledger)으로만 바뀌어요(T14가 잔고 갱신). 화면은 잔고를 보여 주고, 바꿀 때는 입고·조정 전표를 만들어요
 * - 분실·파손·폐기·처분·실사 차이는 돈이 걸린 일이라 만든 사람과 다른 관리자가 승인해야 원장에 들어가요(DB CHECK self_approve)
 * - 위치 이동·등급 변경은 바로 반영 (재고 총량이 안 바뀌어서)
 */
@Service
public class AdminInventoryService {

    static final String VIEW_ROLES = com.fashionshop.admin.AdminPermissions.INVENTORY_VIEW;
    static final String EDIT_ROLES = com.fashionshop.admin.AdminPermissions.INVENTORY_EDIT;
    /** 승인이 필요한 조정 (재고가 사라지거나 실사로 바뀜) */
    static final Set<String> NEED_APPROVAL = Set.of("LOST", "DAMAGED", "DISPOSAL", "LIQUIDATION", "STOCKTAKE_DIFF");
    static final Set<String> GRADES = Set.of("NORMAL", "INSPECTION", "DEFECT", "HOLD");

    private final JdbcClient jdbc;
    private final DbSession session;
    private final SecureRandom random = new SecureRandom();

    public AdminInventoryService(JdbcClient jdbc, DbSession session) {
        this.jdbc = jdbc;
        this.session = session;
    }

    // ================================================================ 재고 목록 (SKU별)

    public record StockRow(long skuId, String skuCode, String productCode, String productName, String colorName, String sizeName, String skuStatus,
                           String productStatus, long onHand, long reserved, long available, long inspection, long defect, long hold,
                           long sold30d, String imageUrl, long incoming) {
    }

    public record StockPage(List<StockRow> items, int page, int pageSize, long total, int totalPages, int safetyStock, long soldOutCount,
                            long lowCount) {
    }

    /**
     * view: ALL / SOLD_OUT(판매 중인데 판매 가능 0 이하) / LOW(판매 가능 ≤ 안전 재고 + 3) / OTHER_GRADE(불량·보류·검수 대기 있음)
     * keyword = 상품명·상품 코드·SKU 코드. 판매 가능 = 판매 창고 정상 재고 − 예약 (안전 재고는 쇼핑몰 표시에만 빼요)
     */
    @Transactional(readOnly = true)
    public StockPage list(ActiveAdmin admin, String view, String keyword, String sort, int page, int size) {
        require(admin, VIEW_ROLES);
        int safety = safetyStock();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> params = new ArrayList<>();
        String k = keyword == null ? "" : keyword.strip();
        if (!k.isEmpty()) {
            where.append(" AND (p.product_name LIKE ? OR p.product_code LIKE ? OR k.sku_code LIKE ?)");
            params.add("%" + k.replace("%", "") + "%");
            params.add(k.toUpperCase() + "%");
            params.add(k.toUpperCase() + "%");
        }
        String base = """
                SELECT k.sku_id, k.sku_code, k.status AS sku_status, p.product_code, p.product_name, p.status AS product_status, c.color_name, z.size_name,
                       z.display_order AS size_order,
                       IFNULL(SUM(IF(b.grade_type = 'STOCK_GRADE.NORMAL' AND l.is_sellable = 1, b.on_hand_quantity, 0)), 0) AS on_hand,
                       IFNULL(SUM(IF(b.grade_type = 'STOCK_GRADE.NORMAL' AND l.is_sellable = 1, b.reserved_quantity, 0)), 0) AS reserved,
                       IFNULL(SUM(IF(b.grade_type = 'STOCK_GRADE.INSPECTION', b.on_hand_quantity, 0)), 0) AS inspection,
                       IFNULL(SUM(IF(b.grade_type = 'STOCK_GRADE.DEFECT', b.on_hand_quantity, 0)), 0) AS defect,
                       IFNULL(SUM(IF(b.grade_type = 'STOCK_GRADE.HOLD', b.on_hand_quantity, 0)), 0) AS hold,
                       (SELECT m.media_url FROM product_media m WHERE m.product_id = p.product_id AND (m.product_color_id = k.product_color_id OR m.product_color_id IS NULL)
                         ORDER BY m.product_color_id IS NULL, m.display_order LIMIT 1) AS image,
                       (SELECT COUNT(*) FROM order_item oi JOIN orders o ON o.order_id = oi.order_id WHERE oi.sku_id = k.sku_id
                           AND o.paid_at >= NOW(3) - INTERVAL 30 DAY AND oi.status NOT IN ('ORDER_ITEM_STATUS.AWAITING_PAYMENT', 'ORDER_ITEM_STATUS.CANCELED')) AS sold30d,
                       (SELECT IFNULL(SUM(poi.order_quantity - poi.received_quantity), 0) FROM purchase_order_item poi
                          JOIN purchase_order po ON po.purchase_order_id = poi.purchase_order_id
                         WHERE poi.sku_id = k.sku_id AND po.status IN ('PURCHASE_ORDER_STATUS.CONFIRMED', 'PURCHASE_ORDER_STATUS.PARTIAL_RECEIVED')
                           AND poi.status IN ('PURCHASE_ORDER_ITEM_STATUS.WAITING', 'PURCHASE_ORDER_ITEM_STATUS.PARTIAL_RECEIVED')) AS incoming
                  FROM sku k JOIN product p ON p.product_id = k.product_id
                  JOIN product_color pc ON pc.product_color_id = k.product_color_id JOIN color c ON c.color_id = pc.color_id
                  JOIN size z ON z.size_id = k.size_id
                  LEFT JOIN stock_balance b ON b.sku_id = k.sku_id
                  LEFT JOIN stock_location l ON l.stock_location_id = b.stock_location_id
                """ + where + " GROUP BY k.sku_id, k.sku_code, k.status, p.product_id, p.product_code, p.product_name, p.status, c.color_name, z.size_name, z.display_order";
        String outer = "SELECT t.*, t.on_hand - t.reserved AS available FROM (" + base + ") t";
        String onSale = "t.sku_status = 'SALE_STATUS.ON_SALE' AND t.product_status = 'PRODUCT_STATUS.ON_SALE'";
        String viewWhere = switch (view == null ? "ALL" : view) {
            case "SOLD_OUT" -> " WHERE " + onSale + " AND t.on_hand - t.reserved <= " + safety;
            case "LOW" -> " WHERE " + onSale + " AND t.on_hand - t.reserved > " + safety + " AND t.on_hand - t.reserved <= " + (safety + 3);
            case "OTHER_GRADE" -> " WHERE t.inspection + t.defect + t.hold > 0";
            default -> "";
        };
        long total = jdbc.sql("SELECT COUNT(*) FROM (" + outer + viewWhere + ") x").params(params).query(Long.class).single();
        long soldOut = jdbc.sql("SELECT COUNT(*) FROM (" + outer + " WHERE " + onSale + " AND t.on_hand - t.reserved <= " + safety + ") x")
                .params(params).query(Long.class).single();
        long low = jdbc.sql("SELECT COUNT(*) FROM (" + outer + " WHERE " + onSale + " AND t.on_hand - t.reserved > " + safety
                + " AND t.on_hand - t.reserved <= " + (safety + 3) + ") x").params(params).query(Long.class).single();
        int safeSize = Math.min(Math.max(size, 1), 200);
        int safePage = Math.max(page, 1);
        String order = switch (sort == null ? "" : sort) {
            case "AVAILABLE_ASC" -> "available, t.product_code, t.size_order";
            case "SOLD_DESC" -> "t.sold30d DESC, t.product_code, t.size_order";
            default -> "t.product_code, t.color_name, t.size_order";
        };
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(safeSize);
        pageParams.add((safePage - 1) * safeSize);
        List<StockRow> rows = jdbc.sql(outer + viewWhere + " ORDER BY " + order + " LIMIT ? OFFSET ?").params(pageParams)
                .query((rs, i) -> new StockRow(rs.getLong("sku_id"), rs.getString("sku_code"), rs.getString("product_code"), rs.getString("product_name"),
                        rs.getString("color_name"), rs.getString("size_name"), code(rs.getString("sku_status")), code(rs.getString("product_status")),
                        rs.getLong("on_hand"), rs.getLong("reserved"), rs.getLong("available"), rs.getLong("inspection"), rs.getLong("defect"),
                        rs.getLong("hold"), rs.getLong("sold30d"), rs.getString("image"), rs.getLong("incoming")))
                .list();
        return new StockPage(rows, safePage, safeSize, total, (int) Math.max(1, (total + safeSize - 1) / safeSize), safety, soldOut, low);
    }

    // ================================================================ SKU 상세 (위치·등급별 잔고 + 원장)

    public record Balance(long locationId, String locationName, String locationType, boolean sellable, String grade, long onHand, long reserved) {
    }

    public record Ledger(LocalDateTime at, String locationName, String grade, String movement, int change, int balanceAfter, String voucher, String by) {
    }

    public record SkuDetail(long skuId, String skuCode, String productName, String colorName, String sizeName, List<Balance> balances, List<Ledger> ledger) {
    }

    @Transactional(readOnly = true)
    public SkuDetail sku(ActiveAdmin admin, long skuId) {
        require(admin, VIEW_ROLES);
        Map<String, Object> k = jdbc.sql("""
                SELECT k.sku_code, p.product_name, c.color_name, z.size_name FROM sku k JOIN product p ON p.product_id = k.product_id
                  JOIN product_color pc ON pc.product_color_id = k.product_color_id JOIN color c ON c.color_id = pc.color_id JOIN size z ON z.size_id = k.size_id
                 WHERE k.sku_id = ?""").param(skuId).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("SKU를 찾을 수 없어요"));
        List<Balance> balances = jdbc.sql("""
                SELECT l.stock_location_id, l.location_name, l.location_type, l.is_sellable, b.grade_type, b.on_hand_quantity, b.reserved_quantity
                  FROM stock_balance b JOIN stock_location l ON l.stock_location_id = b.stock_location_id
                 WHERE b.sku_id = ? AND (b.on_hand_quantity <> 0 OR b.reserved_quantity <> 0) ORDER BY l.stock_location_id, b.grade_type""").param(skuId)
                .query((rs, i) -> new Balance(rs.getLong(1), rs.getString(2), code(rs.getString(3)), rs.getBoolean(4), code(rs.getString(5)), rs.getLong(6), rs.getLong(7)))
                .list();
        List<Ledger> ledger = jdbc.sql("""
                SELECT g.occurred_at, l.location_name, g.grade_type, cc.admin_code_name, g.change_quantity, g.balance_after_quantity,
                       COALESCE(r.receipt_no, s.shipment_no, rr.return_receipt_no, a.adjustment_no) AS voucher, g.created_by
                  FROM stock_ledger g JOIN stock_location l ON l.stock_location_id = g.stock_location_id
                  JOIN common_code cc ON cc.code_id = g.movement_type
                  LEFT JOIN receipt r ON r.receipt_id = g.receipt_id LEFT JOIN shipment s ON s.shipment_id = g.shipment_id
                  LEFT JOIN return_receipt rr ON rr.return_receipt_id = g.return_receipt_id LEFT JOIN stock_adjustment a ON a.stock_adjustment_id = g.stock_adjustment_id
                 WHERE g.sku_id = ? ORDER BY g.stock_ledger_id DESC LIMIT 100""").param(skuId)
                .query((rs, i) -> new Ledger(ts(rs.getTimestamp(1)), rs.getString(2), code(rs.getString(3)), rs.getString(4), rs.getInt(5), rs.getInt(6),
                        rs.getString(7), actorName(rs.getString(8))))
                .list();
        return new SkuDetail(skuId, (String) k.get("sku_code"), (String) k.get("product_name"), (String) k.get("color_name"), (String) k.get("size_name"),
                balances, ledger);
    }

    public record Location(long id, String code, String name, String type, boolean sellable, boolean shippable) {
    }

    @Transactional(readOnly = true)
    public List<Location> locations(ActiveAdmin admin) {
        require(admin, VIEW_ROLES);
        return jdbc.sql("""
                SELECT stock_location_id, location_code, location_name, location_type, is_sellable, is_shippable FROM stock_location
                 WHERE status = 'USE_STATUS.ACTIVE' ORDER BY stock_location_id""")
                .query((rs, i) -> new Location(rs.getLong(1), rs.getString(2), rs.getString(3), code(rs.getString(4)), rs.getBoolean(5), rs.getBoolean(6)))
                .list();
    }

    // ================================================================ 안전 재고

    /** 쇼핑몰에 "품절"로 보일 기준: 판매 가능 ≤ 안전 재고 (오버셀 방지 여유분) */
    @Transactional
    public void setSafetyStock(ActiveAdmin admin, int value) {
        require(admin, com.fashionshop.admin.AdminPermissions.INVENTORY_SETTING);
        if (value < 0 || value > 100) throw new BusinessRuleException("안전 재고는 0~100개예요");
        jdbc.sql("UPDATE common_code SET setting_value = ?, updated_by = ? WHERE code_id = 'INVENTORY_SETTING.SAFETY_STOCK'")
                .params(String.valueOf(value), actor(admin)).update();
    }

    int safetyStock() {
        return jdbc.sql("SELECT COALESCE(MAX(CAST(setting_value AS SIGNED)), 0) FROM common_code WHERE code_id = 'INVENTORY_SETTING.SAFETY_STOCK'")
                .query(Integer.class).single();
    }

    // ================================================================ 기타 입고 (발주 없이 들어온 재고: 샘플 반환·재고 발견 등)

    public record ReceiptLine(long skuId, int normal, int defect) {
    }

    @Transactional
    public String receive(ActiveAdmin admin, long locationId, List<ReceiptLine> lines, String memo) {
        require(admin, EDIT_ROLES);
        if (lines == null || lines.isEmpty()) throw new BusinessRuleException("입고할 SKU를 넣어 주세요");
        String note = memo == null ? "" : memo.strip();
        if (note.isEmpty()) throw new BusinessRuleException("입고 사유를 적어 주세요 (예: 촬영 샘플 반환)");
        String by = actor(admin);
        String no = number("RC");
        jdbc.sql("""
                INSERT INTO receipt (receipt_no, receipt_type, receive_location_id, arrived_at, receipt_memo, created_by, updated_by)
                VALUES (?, 'RECEIPT_TYPE.ETC', ?, NOW(3), ?, ?, ?)""").params(no, locationId, cut(note, 1000), by, by).update();
        long receiptId = jdbc.sql("SELECT receipt_id FROM receipt WHERE receipt_no = ?").param(no).query(Long.class).single();
        int seq = 0;
        for (ReceiptLine l : lines) {
            if (l.normal() < 0 || l.defect() < 0 || l.normal() + l.defect() < 1) throw new BusinessRuleException("수량은 1개 이상이에요");
            seq++;
            jdbc.sql("""
                    INSERT INTO receipt_item (receipt_id, receipt_item_seq, sku_id, received_quantity, normal_quantity, defect_quantity, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)""").params(receiptId, seq, l.skuId(), l.normal() + l.defect(), l.normal(), l.defect(), by, by).update();
            if (l.normal() > 0) receiptLedger(l.skuId(), locationId, "STOCK_GRADE.NORMAL", l.normal(), receiptId, seq, by);
            if (l.defect() > 0) receiptLedger(l.skuId(), locationId, "STOCK_GRADE.DEFECT", l.defect(), receiptId, seq, by);
        }
        try {
            jdbc.sql("""
                    UPDATE receipt SET status = 'RECEIPT_STATUS.CONFIRMED', confirmed_at = NOW(3), inspected_by_id = ?, updated_by = ? WHERE receipt_id = ?""")
                    .params(admin.adminId(), by, receiptId).update();
        } catch (DataAccessException e) {
            throw new BusinessRuleException("입고를 확정하지 못했어요: " + root(e));
        }
        return no;
    }

    /** 입고 원장 1줄 (기타 입고·발주 입고 공용). 입고를 확정하기 전에 정상·불량 줄을 넣어야 T16이 통과해요 */
    public void receiptLedger(long skuId, long locationId, String grade, int qty, long receiptId, int seq, String by) {
        jdbc.sql("""
                INSERT INTO stock_ledger (sku_id, stock_location_id, grade_type, movement_type, change_quantity, occurred_at, receipt_id, receipt_item_seq,
                                          lot_receipt_id, lot_receipt_item_seq, created_by, updated_by)
                VALUES (?, ?, ?, 'STOCK_MOVEMENT_TYPE.RECEIPT', ?, NOW(3), ?, ?, ?, ?, ?, ?)""")
                .params(skuId, locationId, grade, qty, receiptId, seq, receiptId, seq, by, by).update();
    }

    // ================================================================ 재고 조정

    /**
     * 조정 1건 (SKU 1개). type: MOVE / GRADE_CHANGE / LOST / DAMAGED / DISPOSAL / LIQUIDATION / STOCKTAKE_DIFF.
     * quantity: 실사 차이만 ±, 나머지는 1 이상. 승인이 필요한 종류는 "승인 대기"로 두고 다른 관리자가 승인하면 원장에 들어가요
     */
    @Transactional
    public String adjust(ActiveAdmin admin, String type, long skuId, long fromLocationId, Long toLocationId, String fromGrade, String toGrade,
                         int quantity, String reason) {
        require(admin, EDIT_ROLES);
        String t = type == null ? "" : type;
        if (!Set.of("MOVE", "GRADE_CHANGE", "LOST", "DAMAGED", "DISPOSAL", "LIQUIDATION", "STOCKTAKE_DIFF").contains(t)) {
            throw new BusinessRuleException("조정 종류를 골라 주세요");
        }
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) throw new BusinessRuleException("조정 사유를 적어 주세요");
        String from = grade(fromGrade == null || fromGrade.isBlank() ? "NORMAL" : fromGrade);
        if (from.equals("STOCK_GRADE.HOLD")) throw new BusinessRuleException("보류 재고는 반품 화면에서 처리해요 (반송·판정)");
        if (t.equals("STOCKTAKE_DIFF") ? quantity == 0 : quantity < 1) throw new BusinessRuleException(t.equals("STOCKTAKE_DIFF") ? "실사 차이는 0이 아닌 수예요 (모자라면 −)" : "수량은 1개 이상이에요");
        String to = null;
        if (t.equals("GRADE_CHANGE")) {
            to = grade(toGrade);
            if (to.equals(from)) throw new BusinessRuleException("바꿀 등급이 지금 등급과 같아요");
        } else if (t.equals("MOVE")) {
            if (toLocationId == null || toLocationId == fromLocationId) throw new BusinessRuleException("옮길 위치를 골라 주세요");
            to = from;
        }
        // 빼는 쪽 재고가 모자라면 미리 막아요 (예약된 정상 재고는 못 빼요)
        int minus = t.equals("STOCKTAKE_DIFF") ? Math.max(0, -quantity) : quantity;
        if (minus > 0) {
            long free = jdbc.sql("""
                    SELECT IFNULL(SUM(on_hand_quantity - reserved_quantity), 0) FROM stock_balance WHERE sku_id = ? AND stock_location_id = ? AND grade_type = ?""")
                    .params(skuId, fromLocationId, from).query(Long.class).single();
            if (free < minus) throw new BusinessRuleException("뺄 수 있는 재고가 " + free + "개예요 (예약된 재고는 뺄 수 없어요)");
        }
        String by = actor(admin);
        boolean approval = NEED_APPROVAL.contains(t);
        String no = number("SA");
        jdbc.sql("""
                INSERT INTO stock_adjustment (adjustment_no, adjustment_type, from_location_id, to_location_id, adjustment_reason, status, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(no, "STOCK_ADJUSTMENT_TYPE." + t, fromLocationId, t.equals("MOVE") ? toLocationId : null, cut(why, 500),
                        approval ? "STOCK_ADJUSTMENT_STATUS.PENDING_APPROVAL" : "STOCK_ADJUSTMENT_STATUS.DRAFT", by, by).update();
        long id = jdbc.sql("SELECT stock_adjustment_id FROM stock_adjustment WHERE adjustment_no = ?").param(no).query(Long.class).single();
        jdbc.sql("""
                INSERT INTO stock_adjustment_item (stock_adjustment_id, adjustment_item_seq, adjustment_type, sku_id, from_grade_type, to_grade_type, adjust_quantity,
                                                   created_by, updated_by)
                VALUES (?, 1, ?, ?, ?, ?, ?, ?, ?)""").params(id, "STOCK_ADJUSTMENT_TYPE." + t, skuId, from, to, quantity, by, by).update();
        if (!approval) apply(id, by, null);
        return no;
    }

    public record AdjustmentRow(String adjustmentNo, String type, String status, String skuCode, String productName, String option, String fromLocation,
                                String toLocation, String fromGrade, String toGrade, int quantity, String reason, String createdBy, LocalDateTime createdAt,
                                String approvedBy, LocalDateTime approvedAt, boolean mine) {
    }

    @Transactional(readOnly = true)
    public List<AdjustmentRow> adjustments(ActiveAdmin admin, String status) {
        require(admin, VIEW_ROLES);
        boolean pending = "PENDING".equals(status);
        return jdbc.sql("""
                SELECT a.adjustment_no, a.adjustment_type, a.status, k.sku_code, p.product_name, CONCAT(c.color_name, ' / ', z.size_name),
                       fl.location_name, tl.location_name, i.from_grade_type, i.to_grade_type, i.adjust_quantity, a.adjustment_reason, a.created_by,
                       a.created_at, ap.admin_name, a.approved_at
                  FROM stock_adjustment a JOIN stock_adjustment_item i ON i.stock_adjustment_id = a.stock_adjustment_id
                  JOIN sku k ON k.sku_id = i.sku_id JOIN product p ON p.product_id = k.product_id
                  JOIN product_color pc ON pc.product_color_id = k.product_color_id JOIN color c ON c.color_id = pc.color_id JOIN size z ON z.size_id = k.size_id
                  JOIN stock_location fl ON fl.stock_location_id = a.from_location_id LEFT JOIN stock_location tl ON tl.stock_location_id = a.to_location_id
                  LEFT JOIN admin ap ON ap.admin_id = a.approved_by_id
                 WHERE (? = 0 OR a.status = 'STOCK_ADJUSTMENT_STATUS.PENDING_APPROVAL')
                 ORDER BY a.stock_adjustment_id DESC LIMIT 200""").param(pending ? 1 : 0)
                .query((rs, i) -> new AdjustmentRow(rs.getString(1), code(rs.getString(2)), code(rs.getString(3)), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getString(8), code(rs.getString(9)), code(rs.getString(10)), rs.getInt(11), rs.getString(12),
                        actorName(rs.getString(13)), ts(rs.getTimestamp(14)), rs.getString(15), ts(rs.getTimestamp(16)),
                        ("ADMIN:" + admin.adminId()).equals(rs.getString(13))))
                .list();
    }

    /** 승인: 만든 사람과 다른 관리자만 (DB CHECK) → 원장 반영 */
    @Transactional
    public void approve(ActiveAdmin admin, String adjustmentNo) {
        require(admin, com.fashionshop.admin.AdminPermissions.INVENTORY_ADJUST_APPROVE);
        Map<String, Object> a = jdbc.sql("SELECT stock_adjustment_id, status, created_by FROM stock_adjustment WHERE adjustment_no = ? FOR UPDATE")
                .param(adjustmentNo).query().listOfRows().stream().findFirst().orElseThrow(() -> new BusinessRuleException("조정을 찾을 수 없어요"));
        if (!"STOCK_ADJUSTMENT_STATUS.PENDING_APPROVAL".equals(a.get("status"))) throw new BusinessRuleException("승인 대기인 조정이 아니에요");
        if (("ADMIN:" + admin.adminId()).equals(a.get("created_by"))) throw new BusinessRuleException("만든 사람이 아닌 다른 관리자가 승인해야 해요");
        long qty = jdbc.sql("SELECT IFNULL(SUM(ABS(adjust_quantity)), 0) FROM stock_adjustment_item WHERE stock_adjustment_id = ?")
                .param(a.get("stock_adjustment_id")).query(Long.class).single();
        long limit = admin.limit(com.fashionshop.admin.AdminPermissions.INVENTORY_ADJUST_APPROVE).longValue();
        if (qty > limit) throw new BusinessRuleException(String.format("수량 %,d개는 내 역할의 승인 한도(%,d개)를 넘어요 (AD-68)", qty, limit));
        String by = actor(admin);
        apply(((Number) a.get("stock_adjustment_id")).longValue(), by, admin.adminId());
    }

    @Transactional
    public void cancel(ActiveAdmin admin, String adjustmentNo) {
        require(admin, EDIT_ROLES);
        int n = jdbc.sql("""
                UPDATE stock_adjustment SET status = 'STOCK_ADJUSTMENT_STATUS.CANCELED', updated_by = ?
                 WHERE adjustment_no = ? AND status IN ('STOCK_ADJUSTMENT_STATUS.PENDING_APPROVAL', 'STOCK_ADJUSTMENT_STATUS.DRAFT')""")
                .params(actor(admin), adjustmentNo).update();
        if (n == 0) throw new BusinessRuleException("취소할 조정이 없어요 (이미 반영됐거나 취소됨)");
    }

    /** 원장 쓰기 + 완료. 이동·등급 변경은 빼기/더하기 2줄 */
    private void apply(long adjustmentId, String by, Long approverId) {
        Map<String, Object> a = jdbc.sql("SELECT * FROM stock_adjustment WHERE stock_adjustment_id = ?").param(adjustmentId).query().singleRow();
        String type = code((String) a.get("adjustment_type"));
        for (var it : jdbc.sql("SELECT * FROM stock_adjustment_item WHERE stock_adjustment_id = ?").param(adjustmentId).query().listOfRows()) {
            long sku = ((Number) it.get("sku_id")).longValue();
            int seq = ((Number) it.get("adjustment_item_seq")).intValue();
            int qty = ((Number) it.get("adjust_quantity")).intValue();
            Object from = a.get("from_location_id");
            String fromGrade = (String) it.get("from_grade_type");
            switch (type) {
                case "MOVE" -> {
                    ledger(sku, from, fromGrade, "MOVE_OUT", -qty, adjustmentId, seq, by);
                    ledger(sku, a.get("to_location_id"), fromGrade, "MOVE_IN", qty, adjustmentId, seq, by);
                }
                case "GRADE_CHANGE" -> {
                    ledger(sku, from, fromGrade, "GRADE_OUT", -qty, adjustmentId, seq, by);
                    ledger(sku, from, (String) it.get("to_grade_type"), "GRADE_IN", qty, adjustmentId, seq, by);
                }
                case "STOCKTAKE_DIFF" -> ledger(sku, from, fromGrade, "STOCKTAKE_DIFF", qty, adjustmentId, seq, by);
                default -> ledger(sku, from, fromGrade, type, -qty, adjustmentId, seq, by);
            }
        }
        try {
            jdbc.sql("""
                    UPDATE stock_adjustment SET status = 'STOCK_ADJUSTMENT_STATUS.DONE', approved_by_id = ?, approved_at = IF(? IS NULL, NULL, NOW(3)), updated_by = ?
                     WHERE stock_adjustment_id = ?""").params(approverId, approverId, by, adjustmentId).update();
        } catch (DataAccessException e) {
            throw new BusinessRuleException("조정을 반영하지 못했어요: " + root(e));
        }
    }

    private void ledger(long skuId, Object locationId, String grade, String movement, int qty, long adjustmentId, int seq, String by) {
        try {
            jdbc.sql("""
                    INSERT INTO stock_ledger (sku_id, stock_location_id, grade_type, movement_type, change_quantity, occurred_at, stock_adjustment_id,
                                              stock_adjustment_item_seq, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, NOW(3), ?, ?, ?, ?)""")
                    .params(skuId, locationId, grade, "STOCK_MOVEMENT_TYPE." + movement, qty, adjustmentId, seq, by, by).update();
        } catch (DataAccessException e) {
            throw new BusinessRuleException("재고에 반영하지 못했어요 (재고가 모자라거나 예약돼 있어요): " + root(e));
        }
    }

    // ================================================================ 도우미

    /** 입고·조정 번호: RC20261218-123456 (다른 서비스도 같은 규칙을 써요) */
    public String number(String prefix) {
        for (int i = 0; i < 5; i++) {
            String no = prefix + jdbc.sql("SELECT DATE_FORMAT(NOW(), '%Y%m%d')").query(String.class).single() + "-" + String.format("%06d", random.nextInt(1_000_000));
            long used = jdbc.sql("SELECT (SELECT COUNT(*) FROM receipt WHERE receipt_no = ?) + (SELECT COUNT(*) FROM stock_adjustment WHERE adjustment_no = ?)")
                    .params(no, no).query(Long.class).single();
            if (used == 0) return no;
        }
        throw new DuplicateKeyException("번호를 만들지 못했어요");
    }

    private String actor(ActiveAdmin admin) {
        session.set(DbSession.ADMIN_ID, admin.adminId());
        return "ADMIN:" + admin.adminId();
    }

    private String actorName(String createdBy) {
        if (createdBy == null) return null;
        if (createdBy.startsWith("ADMIN:")) {
            return jdbc.sql("SELECT admin_name FROM admin WHERE admin_id = ?").param(Long.parseLong(createdBy.substring(6))).query(String.class)
                    .optional().orElse(createdBy);
        }
        if (createdBy.startsWith("CUSTOMER")) return "고객";
        return "시스템";
    }

    static void require(ActiveAdmin admin, String roles) {
        if (admin == null || !admin.can(roles)) {
            throw new BusinessRuleException(VIEW_ROLES.equals(roles) ? "재고 관리는 최고 관리자·물류센터·상품 MD·고객센터 역할만 볼 수 있어요"
                    : com.fashionshop.admin.AdminPermissions.INVENTORY_SETTING.equals(roles) ? "재고 설정 권한이 있는 관리자만 바꿀 수 있어요"
                    : com.fashionshop.admin.AdminPermissions.INVENTORY_ADJUST_APPROVE.equals(roles) ? "재고 조정 승인 권한이 있는 관리자만 승인할 수 있어요"
                    : "재고를 바꾸는 일은 최고 관리자·물류센터 역할만 할 수 있어요");
        }
    }

    private static String grade(String g) {
        if (g == null || !GRADES.contains(g)) throw new BusinessRuleException("재고 등급이 올바르지 않아요");
        return "STOCK_GRADE." + g;
    }

    static String code(String id) {
        return id == null ? null : id.substring(id.indexOf('.') + 1);
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String root(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) t = t.getCause();
        return t.getMessage();
    }

    private static LocalDateTime ts(java.sql.Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }
}
