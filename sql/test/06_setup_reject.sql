-- 시험 6 준비: 재고 1개뿐인 SKU(L) + 그 SKU를 담은 결제 대기 주문 2개
SET NAMES utf8mb4;
SET @admin_id = 1;
INSERT INTO size (size_group_id, size_code, size_name, display_order, created_by, updated_by) VALUES (1, 'L', 'L', 2, 'ADMIN:1', 'ADMIN:1');
INSERT INTO sku (product_id, product_color_id, size_group_id, size_id, sku_code, created_by, updated_by) VALUES (1, 1, 1, 2, 'TS001-BK-L', 'ADMIN:1', 'ADMIN:1');
INSERT INTO receipt (receipt_no, receipt_type, receive_location_id, arrived_at, created_by, updated_by) VALUES ('RC-0002', 'RECEIPT_TYPE.OPENING', 1, NOW(3), 'ADMIN:1', 'ADMIN:1');
INSERT INTO receipt_item (receipt_id, receipt_item_seq, sku_id, received_quantity, normal_quantity, created_by, updated_by) VALUES (2, 1, 2, 1, 1, 'ADMIN:1', 'ADMIN:1');
INSERT INTO stock_ledger (sku_id, stock_location_id, grade_type, movement_type, change_quantity, occurred_at, receipt_id, receipt_item_seq, lot_receipt_id, lot_receipt_item_seq, created_by, updated_by)
VALUES (2, 1, 'STOCK_GRADE.NORMAL', 'STOCK_MOVEMENT_TYPE.RECEIPT', 1, NOW(3), 2, 1, 2, 1, 'ADMIN:1', 'ADMIN:1');
SELECT start_at INTO @price_start FROM product_price WHERE product_id = 1;
INSERT INTO orders (order_no, order_request_key, customer_id, orderer_type, purchase_terms_id, purchase_agreed_at, shop_business_info_id, shipping_fee_policy_start_at, payment_expires_at, items_total_amount, base_shipping_fee, final_payment_amount, created_by, updated_by)
VALUES ('20261203-00000002', UUID(), 1, 'CUSTOMER_TYPE.MEMBER', 2, NOW(3), 1, '2026-01-01', NOW(3) + INTERVAL 20 MINUTE, 29000, 3000, 32000, 'CUSTOMER:1', 'CUSTOMER:1'),
       ('20261203-00000003', UUID(), 1, 'CUSTOMER_TYPE.MEMBER', 2, NOW(3), 1, '2026-01-01', NOW(3) + INTERVAL 20 MINUTE, 29000, 3000, 32000, 'CUSTOMER:1', 'CUSTOMER:1');
INSERT INTO order_item (order_id, order_item_seq, sku_id, product_id, price_start_at, product_code, sku_code, product_name, color_name, size_name, list_price, sale_price, payment_amount, cart_added_by_type, created_by, updated_by)
VALUES (2, 1, 2, 1, @price_start, 'TS001', 'TS001-BK-L', '시험 티셔츠', '블랙', 'L', 29000, 29000, 29000, 'CART_SOURCE_TYPE.CUSTOMER', 'CUSTOMER:1', 'CUSTOMER:1'),
       (3, 1, 2, 1, @price_start, 'TS001', 'TS001-BK-L', '시험 티셔츠', '블랙', 'L', 29000, 29000, 29000, 'CART_SOURCE_TYPE.CUSTOMER', 'CUSTOMER:1', 'CUSTOMER:1');
SELECT 'L 잔고' 확인, on_hand_quantity, reserved_quantity FROM stock_balance WHERE sku_id = 2;
