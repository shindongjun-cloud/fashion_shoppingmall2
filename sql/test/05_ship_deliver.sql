-- 시험 5: 상품 준비 → 출고 지시·피킹·포장 → 배송 등록 → 집하(T10 → T17: 예약 확정 + 원장 출고 −1 + 주문 상품 출고 완료) → 배송 완료
SET NAMES utf8mb4;
SET @oid = 1;
SET @item_reason_type = 'PREPARE';
UPDATE order_item SET status = 'ORDER_ITEM_STATUS.PREPARING', updated_by = 'ADMIN:1' WHERE order_id = @oid;
INSERT INTO shipment (shipment_no, order_id, shipment_type, ship_from_location_id, created_by, updated_by)
VALUES ('SH-0001', @oid, 'DELIVERY_TYPE.NORMAL', 1, 'ADMIN:1', 'ADMIN:1');
INSERT INTO shipment_item (shipment_id, shipment_item_seq, order_id, order_item_seq, shipped_sku_id, stock_reservation_id, pick_location_id, created_by, updated_by)
VALUES (1, 1, @oid, 1, 1, 1, 1, 'ADMIN:1', 'ADMIN:1');
UPDATE shipment SET status = 'SHIPMENT_STATUS.PICKING', updated_by = 'ADMIN:1' WHERE shipment_id = 1;
UPDATE shipment_item SET picked_at = NOW(3), picked_by_id = 1, pick_confirm_type = 'PICK_CONFIRM_TYPE.BARCODE', updated_by = 'ADMIN:1' WHERE shipment_id = 1;
UPDATE shipment SET status = 'SHIPMENT_STATUS.PACKED', packed_at = NOW(3), packing_photo_url = 'https://img.example.com/p1.jpg', updated_by = 'ADMIN:1' WHERE shipment_id = 1;
INSERT INTO delivery (delivery_no, order_id, shipment_id, address_version, delivery_type, carrier_code, tracking_no, created_by, updated_by)
VALUES ('DL-0001', @oid, 1, 1, 'DELIVERY_TYPE.NORMAL', 'CARRIER.CJ', '123456789012', 'ADMIN:1', 'ADMIN:1');
SELECT '집하 전 잔고' 확인, on_hand_quantity 실재고, reserved_quantity 예약 FROM stock_balance;
-- 택배사 조회 결과: 집하
SET @delivery_source_type = 'CARRIER_QUERY';
UPDATE delivery SET status = 'DELIVERY_STATUS.PICKED_UP', updated_by = 'SYSTEM:CARRIER' WHERE delivery_id = 1;
SELECT '집하 후 잔고' 확인, on_hand_quantity 실재고, reserved_quantity 예약 FROM stock_balance;
SELECT '원장' 확인, stock_ledger_id, movement_type, change_quantity, balance_after_quantity FROM stock_ledger;
SELECT '출고' 확인, s.status, si.status, r.status FROM shipment s JOIN shipment_item si USING (shipment_id) JOIN stock_reservation r ON r.stock_reservation_id = si.stock_reservation_id;
SELECT '주문 상품(집하 후)' 확인, status FROM order_item;
-- 배송 완료
UPDATE delivery SET status = 'DELIVERY_STATUS.DELIVERED', delivered_at = NOW(3), delivered_evidence_type = 'DELIVERY_SOURCE_TYPE.CARRIER_QUERY', updated_by = 'SYSTEM:CARRIER' WHERE delivery_id = 1;
SELECT '주문 상품(배송 완료)' 확인, status, auto_confirm_at FROM order_item;
SELECT '배송 이력' 확인, status_history_seq, after_status, change_source_type FROM delivery_status_history;
SELECT '주문 상품 이력' 확인, GROUP_CONCAT(SUBSTRING_INDEX(after_status, '.', -1) ORDER BY status_history_seq) FROM order_item_status_history;
