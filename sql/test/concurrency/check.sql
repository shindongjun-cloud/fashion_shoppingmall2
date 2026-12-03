SET NAMES utf8mb4;
SELECT 'L 잔고' AS 확인, on_hand_quantity AS 실재고, reserved_quantity AS 예약 FROM stock_balance WHERE sku_id = 2;
SELECT '예약 행' AS 확인, order_id, status FROM stock_reservation WHERE sku_id = 2;
