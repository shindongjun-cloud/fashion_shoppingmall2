SET NAMES utf8mb4;
START TRANSACTION;
INSERT INTO stock_reservation (order_id, order_item_seq, reservation_purpose_type, sku_id, stock_location_id, expires_at, status_changed_at, created_by, updated_by) VALUES (2, 1, 'RESERVATION_PURPOSE_TYPE.ORDER', 2, 1, NOW(3) + INTERVAL 20 MINUTE, NOW(3), 'CUSTOMER:1', 'CUSTOMER:1');
SELECT '세션 A: 예약 성공, 3초 뒤 확정' AS 결과;
DO SLEEP(3);
COMMIT;
