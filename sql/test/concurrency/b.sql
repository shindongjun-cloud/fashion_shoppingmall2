SET NAMES utf8mb4;
SELECT '세션 B: 시작 (A가 잠근 잔고 줄을 기다림)' AS 결과;
INSERT INTO stock_reservation (order_id, order_item_seq, reservation_purpose_type, sku_id, stock_location_id, expires_at, status_changed_at, created_by, updated_by) VALUES (3, 1, 'RESERVATION_PURPOSE_TYPE.ORDER', 2, 1, NOW(3) + INTERVAL 20 MINUTE, NOW(3), 'CUSTOMER:1', 'CUSTOMER:1');
SELECT '세션 B: 예약 성공 (이러면 안 됨)' AS 결과;
