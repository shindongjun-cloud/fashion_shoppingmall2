-- 시험 2: 상품(카테고리·사이즈·컬러·SKU·가격) + 창고 + 기초 입고 10개
SET NAMES utf8mb4;
SET @admin_id = 1;
INSERT INTO category (category_code, category_name, display_order, created_by, updated_by) VALUES ('TOP', '상의', 1, 'ADMIN:1', 'ADMIN:1');
INSERT INTO size_group (size_group_name, created_by, updated_by) VALUES ('상의 S-L', 'ADMIN:1', 'ADMIN:1');
INSERT INTO size (size_group_id, size_code, size_name, display_order, created_by, updated_by) VALUES (1, 'M', 'M', 1, 'ADMIN:1', 'ADMIN:1');
INSERT INTO color (color_code, color_name, color_hex, created_by, updated_by) VALUES ('BK', '블랙', '#000000', 'ADMIN:1', 'ADMIN:1');
INSERT INTO product (product_code, product_name, category_id, size_group_id, notice_category_code, created_by, updated_by)
VALUES ('TS001', '시험 티셔츠', 1, 1, 'NOTICE_CATEGORY.CLOTHING', 'ADMIN:1', 'ADMIN:1');
INSERT INTO product_color (product_id, color_id, display_order, created_by, updated_by) VALUES (1, 1, 1, 'ADMIN:1', 'ADMIN:1');
INSERT INTO sku (product_id, product_color_id, size_group_id, size_id, sku_code, created_by, updated_by) VALUES (1, 1, 1, 1, 'TS001-BK-M', 'ADMIN:1', 'ADMIN:1');
-- 가격: 작성자 = 관리자 2, 확정자 = 관리자 1 (작성자 ≠ 확정자)
INSERT INTO product_price (product_id, start_at, list_price, status, price_confirmed_by_id, created_by, updated_by)
VALUES (1, NOW(3), 29000, 'PRICE_STATUS.CONFIRMED', 1, 'ADMIN:2', 'ADMIN:2');
UPDATE product SET status = 'PRODUCT_STATUS.ON_SALE', sale_start_at = NOW(3), updated_by = 'ADMIN:1' WHERE product_id = 1;

INSERT INTO stock_location (location_code, location_name, location_type, is_sellable, is_shippable, zip_code, address, created_by, updated_by)
VALUES ('WH1', '본 창고', 'STOCK_LOCATION_TYPE.WAREHOUSE', 1, 1, '12345', '경기도 시험시 1', 'ADMIN:1', 'ADMIN:1');
-- 기초 입고: 입고 → 품목 → 원장(앱이 넣음) → 확정(T16이 원장 = 품목 수량 확인)
INSERT INTO receipt (receipt_no, receipt_type, receive_location_id, arrived_at, created_by, updated_by)
VALUES ('RC-0001', 'RECEIPT_TYPE.OPENING', 1, NOW(3), 'ADMIN:1', 'ADMIN:1');
INSERT INTO receipt_item (receipt_id, receipt_item_seq, sku_id, received_quantity, normal_quantity, created_by, updated_by)
VALUES (1, 1, 1, 10, 10, 'ADMIN:1', 'ADMIN:1');
INSERT INTO stock_ledger (sku_id, stock_location_id, grade_type, movement_type, change_quantity, occurred_at, receipt_id, receipt_item_seq, lot_receipt_id, lot_receipt_item_seq, created_by, updated_by)
VALUES (1, 1, 'STOCK_GRADE.NORMAL', 'STOCK_MOVEMENT_TYPE.RECEIPT', 10, NOW(3), 1, 1, 1, 1, 'ADMIN:1', 'ADMIN:1');
UPDATE receipt SET status = 'RECEIPT_STATUS.CONFIRMED', confirmed_at = NOW(3), inspected_by_id = 1, updated_by = 'ADMIN:1' WHERE receipt_id = 1;
SELECT '잔고' 확인, on_hand_quantity 실재고, reserved_quantity 예약, last_ledger_id 마지막원장 FROM stock_balance;
