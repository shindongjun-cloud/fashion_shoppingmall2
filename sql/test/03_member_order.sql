-- 시험 3: 회원 가입 → 주문(상품 1개 29,000 + 배송비 3,000) → 재고 예약
SET NAMES utf8mb4;
INSERT INTO customer (customer_type, created_by, updated_by) VALUES ('CUSTOMER_TYPE.MEMBER', 'SYSTEM:SIGNUP', 'SYSTEM:SIGNUP');
SET @cid = LAST_INSERT_ID();
INSERT INTO member (member_id, pg_customer_key, created_by, updated_by) VALUES (@cid, UUID(), 'SYSTEM:SIGNUP', 'SYSTEM:SIGNUP');
INSERT INTO customer_privacy (customer_id, customer_type, name_encrypted, name_masked, birth_date_encrypted, birth_month_day, phone_encrypted, phone_hash, phone_masked, email_encrypted, email_hash, email_masked, created_by, updated_by)
VALUES (@cid, 'CUSTOMER_TYPE.MEMBER', x'01', '김*수', x'02', '0505', x'03', REPEAT('a', 64), '010-****-1234', x'04', REPEAT('b', 64), 'k***@example.com', CONCAT('CUSTOMER:', @cid), CONCAT('CUSTOMER:', @cid));
INSERT INTO login_method (member_id, login_method_type, login_id, password_hash, created_by, updated_by)
VALUES (@cid, 'LOGIN_METHOD_TYPE.OWN', 'testuser', '$2b$10$abcdefghijklmnopqrstuv', CONCAT('CUSTOMER:', @cid), CONCAT('CUSTOMER:', @cid));

SET @by = CONCAT('CUSTOMER:', @cid);
SELECT start_at INTO @price_start FROM product_price WHERE product_id = 1;
INSERT INTO orders (order_no, order_request_key, customer_id, orderer_type, purchase_terms_id, purchase_agreed_at, shop_business_info_id, shipping_fee_policy_start_at,
                    payment_expires_at, items_total_amount, base_shipping_fee, final_payment_amount, created_by, updated_by)
VALUES ('20261203-00000001', UUID(), @cid, 'CUSTOMER_TYPE.MEMBER', 2, NOW(3), 1, '2026-01-01', NOW(3) + INTERVAL 20 MINUTE, 29000, 3000, 32000, @by, @by);
SET @oid = LAST_INSERT_ID();
INSERT INTO order_item (order_id, order_item_seq, sku_id, product_id, price_start_at, product_code, sku_code, product_name, color_name, size_name,
                        list_price, sale_price, payment_amount, cart_added_by_type, created_by, updated_by)
VALUES (@oid, 1, 1, 1, @price_start, 'TS001', 'TS001-BK-M', '시험 티셔츠', '블랙', 'M', 29000, 29000, 29000, 'CART_SOURCE_TYPE.CUSTOMER', @by, @by);
INSERT INTO order_orderer (order_id, orderer_name_encrypted, orderer_name_masked, orderer_phone_encrypted, orderer_phone_hash, orderer_phone_masked, orderer_email_encrypted, orderer_email_masked, created_by, updated_by)
VALUES (@oid, x'01', '김*수', x'03', REPEAT('a', 64), '010-****-1234', x'04', 'k***@example.com', @by, @by);
INSERT INTO order_shipping_address (order_id, address_version, is_current, recipient_name_encrypted, recipient_name_masked, recipient_phone_encrypted, recipient_phone_hash, recipient_phone_masked,
                                    zip_code, road_address, detail_address_encrypted, surcharge_zone_type, change_request_type, changed_by_type, changed_by_id, created_by, updated_by)
VALUES (@oid, 1, 1, x'01', '김*수', x'03', REPEAT('a', 64), '010-****-1234', '06000', '서울시 시험로 1', x'05', 'SURCHARGE_ZONE_TYPE.NONE', 'ADDRESS_CHANGE_REQUEST_TYPE.ORDER_INPUT', 'ACTOR_TYPE.CUSTOMER', @cid, @by, @by);
INSERT INTO stock_reservation (order_id, order_item_seq, reservation_purpose_type, sku_id, stock_location_id, expires_at, status_changed_at, created_by, updated_by)
VALUES (@oid, 1, 'RESERVATION_PURPOSE_TYPE.ORDER', 1, 1, NOW(3) + INTERVAL 20 MINUTE, NOW(3), @by, @by);

SELECT '주문' 확인, status 상태, final_payment_amount 결제금액 FROM orders WHERE order_id = @oid;
SELECT '주문 이력' 확인, COUNT(*) FROM order_status_history WHERE order_id = @oid;
SELECT '주문 상품 이력' 확인, COUNT(*) FROM order_item_status_history WHERE order_id = @oid;
SELECT '잔고' 확인, on_hand_quantity 실재고, reserved_quantity 예약 FROM stock_balance;
