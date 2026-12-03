package com.fashionshop.inventory;

import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.common.db.DbSession;

/**
 * 재고 쓰기 함수 (관리자용, 지금은 창고 만들기·기초 입고만).
 * 잔고 숫자는 앱이 쓰지 않아요: 원장을 넣으면 트리거(T14)가 잔고를 맞추고, 입고 확정 때 T16이 "원장 = 입고 수량"을 확인해요.
 */
@Service
@Transactional
public class InventoryAdminService {

    private final JdbcClient jdbc;
    private final DbSession dbSession;

    public InventoryAdminService(JdbcClient jdbc, DbSession dbSession) {
        this.jdbc = jdbc;
        this.dbSession = dbSession;
    }

    private String actor(long adminId) {
        dbSession.set(DbSession.ADMIN_ID, adminId);
        return "ADMIN:" + adminId;
    }

    /** 판매·출고 가능한 창고 */
    public long createWarehouse(long adminId, String code, String name, String zipCode, String address) {
        String by = actor(adminId);
        jdbc.sql("""
                INSERT INTO stock_location (location_code, location_name, location_type, is_sellable, is_shippable,
                                            zip_code, address, created_by, updated_by)
                VALUES (?, ?, 'STOCK_LOCATION_TYPE.WAREHOUSE', 1, 1, ?, ?, ?, ?)""")
                .params(code, name, zipCode, address, by, by).update();
        return jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
    }

    /**
     * 기초 재고 입고: 입고 → 품목 → 원장(정상 등급) → 확정. 수량이 0 이하인 SKU는 건너뛰어요.
     * @return 입고ID (넣을 품목이 없으면 null)
     */
    public Long receiveOpeningStock(long adminId, long locationId, Map<Long, Integer> quantityBySkuId) {
        if (quantityBySkuId.values().stream().noneMatch(q -> q != null && q > 0)) {
            return null;
        }
        String by = actor(adminId);
        long seq = jdbc.sql("SELECT COUNT(*) + 1 FROM receipt").query(Long.class).single();
        String receiptNo = jdbc.sql("SELECT CONCAT('RC-', DATE_FORMAT(NOW(3), '%Y%m%d'), '-', LPAD(?, 6, '0'))")
                .param(seq).query(String.class).single();
        jdbc.sql("""
                INSERT INTO receipt (receipt_no, receipt_type, receive_location_id, arrived_at, created_by, updated_by)
                VALUES (?, 'RECEIPT_TYPE.OPENING', ?, NOW(3), ?, ?)""")
                .params(receiptNo, locationId, by, by).update();
        long receiptId = jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();

        int itemSeq = 0;
        for (var e : quantityBySkuId.entrySet()) {
            Integer qty = e.getValue();
            if (qty == null || qty <= 0) continue;
            itemSeq++;
            jdbc.sql("""
                    INSERT INTO receipt_item (receipt_id, receipt_item_seq, sku_id, received_quantity, normal_quantity, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?)""")
                    .params(receiptId, itemSeq, e.getKey(), qty, qty, by, by).update();
            jdbc.sql("""
                    INSERT INTO stock_ledger (sku_id, stock_location_id, grade_type, movement_type, change_quantity, occurred_at,
                                              receipt_id, receipt_item_seq, lot_receipt_id, lot_receipt_item_seq, created_by, updated_by)
                    VALUES (?, ?, 'STOCK_GRADE.NORMAL', 'STOCK_MOVEMENT_TYPE.RECEIPT', ?, NOW(3), ?, ?, ?, ?, ?, ?)""")
                    .params(e.getKey(), locationId, qty, receiptId, itemSeq, receiptId, itemSeq, by, by).update();
        }
        jdbc.sql("""
                UPDATE receipt SET status = 'RECEIPT_STATUS.CONFIRMED', confirmed_at = NOW(3), inspected_by_id = ?, updated_by = ?
                 WHERE receipt_id = ?""")
                .params(adminId, by, receiptId).update();
        return receiptId;
    }
}
