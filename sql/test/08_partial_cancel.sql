-- 시험 8: 부분 취소 10,000원 요청 → 완료 (T8이 결제 금액 칸·상태·이력을 맞춤). 끝나면 되돌림
SET NAMES utf8mb4;
START TRANSACTION;
INSERT INTO payment_cancel (payment_id, cancel_amount, refund_method_type, cancel_reason_type, cancel_reason, cancel_idempotency_key, requested_by_type, requested_by_id, created_by, updated_by)
VALUES (1, 10000, 'REFUND_METHOD_TYPE.PG_CANCEL', 'CANCEL_REASON_TYPE.ADMIN', '시험 부분 취소', UUID(), 'PAYMENT_ACTOR_TYPE.ADMIN', 1, 'ADMIN:1', 'ADMIN:1');
SELECT '요청 후' 확인, status, canceled_total_amount 취소누계, cancel_pending_amount 진행중, cancelable_amount 취소가능 FROM payment;
UPDATE payment_cancel SET status = 'CANCEL_STATUS.DONE', canceled_at = NOW(3), pg_cancel_key = 'ck_test_1', updated_by = 'SYSTEM:PG' WHERE payment_id = 1;
SELECT '완료 후' 확인, status, canceled_total_amount 취소누계, cancel_pending_amount 진행중, cancelable_amount 취소가능 FROM payment;
SELECT '결제 이력' 확인, history_seq, after_status, change_reason_type FROM payment_status_history WHERE history_seq = 3;
ROLLBACK;
