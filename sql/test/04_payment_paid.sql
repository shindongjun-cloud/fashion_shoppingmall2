-- 시험 4: 결제 시작(T7) → 승인 완료(T6 이력) → 주문 결제 완료(T2 관문 → T1 연쇄)
SET NAMES utf8mb4;
SET @oid = 1, @by = 'CUSTOMER:1';
INSERT INTO payment (order_id, pg_order_no, pg_order_name, confirm_idempotency_key, pg_merchant_code, method_type, payment_terms_agreed_at, request_amount, cancelable_amount, created_by, updated_by)
VALUES (@oid, 'PGORDER0001', '시험 티셔츠', UUID(), 'tosstest', 'PAYMENT_METHOD_TYPE.CARD', NOW(3), 32000, 32000, @by, @by);
SET @payment_reason_type = 'APPROVED', @payment_actor_type = 'CUSTOMER';
UPDATE payment SET status = 'PAYMENT_STATUS.DONE', approved_at = NOW(3), pg_payment_key = 'pk_test_0001', updated_by = @by WHERE payment_id = 1;
SET @order_reason_type = 'PAYMENT_APPROVED';
UPDATE orders SET status = 'ORDER_STATUS.PAID', paid_at = NOW(3), updated_by = 'SYSTEM:PAYMENT' WHERE order_id = @oid;

SELECT '결제' 확인, status, cancelable_amount FROM payment;
SELECT '결제 이력' 확인, history_seq, after_status, change_reason_type, changed_by_type FROM payment_status_history;
SELECT '주문' 확인, status FROM orders;
SELECT '주문 상품' 확인, status FROM order_item;
SELECT '예약' 확인, status, IFNULL(expires_at, '만료 없음') FROM stock_reservation;
SELECT '주문 이력' 확인, COUNT(*) FROM order_status_history;
