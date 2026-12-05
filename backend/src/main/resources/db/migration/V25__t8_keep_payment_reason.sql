-- =====================================================================
-- V25 결제 T8 보강: 결제 취소 완료 때 결제 상태 이력 사유가 사라지는 문제 (2026-12-05, 관리자 결제 전액 취소)
--   sp_t8_apply는 결제를 두 번 고쳐요(① 금액 칸 ② 상태). ①에서 T6(결제 AFTER UPDATE)이 상태는 그대로라 이력은 안 쓰지만
--   @payment_reason·@payment_actor_type을 비워 버려서, ②의 상태 이력에 사유·처리자 구분이 빠져요.
--   관리자 취소는 이력 사유가 필수(PM-62, ck_payment_status_history_admin_reason)라 거절됐어요.
--   → 처음에 두 값을 기억해 두고 ② 전에 되돌려 넣어요. 나머지는 V14와 같아요.
-- 이 파일은 백엔드에만 있어요 (sql/ 설계 복사본 T8에도 옮겨야 해요: backend/README.md)
-- =====================================================================
SET NAMES utf8mb4;
DELIMITER $$

DROP PROCEDURE IF EXISTS sp_t8_apply$$
CREATE PROCEDURE sp_t8_apply(IN p_payment_id BIGINT UNSIGNED, IN p_pending_delta BIGINT, IN p_done_delta BIGINT, IN p_by VARCHAR(50), IN p_reason VARCHAR(30))
  COMMENT 'T8 내부용: 결제 금액 칸 갱신(트리거만 호출)'
BEGIN
  DECLARE v_reason VARCHAR(500) DEFAULT @payment_reason;
  DECLARE v_actor VARCHAR(20) DEFAULT @payment_actor_type;
  UPDATE payment
     SET cancel_pending_amount = cancel_pending_amount + p_pending_delta,
         canceled_total_amount = canceled_total_amount + p_done_delta,
         cancelable_amount = request_amount - (canceled_total_amount) - (cancel_pending_amount),
         updated_by = p_by
   WHERE payment_id = p_payment_id;
  IF p_done_delta > 0 THEN
    SET @payment_reason_type = p_reason, @payment_reason = v_reason, @payment_actor_type = v_actor;
    UPDATE payment
       SET status = IF(canceled_total_amount >= request_amount, 'PAYMENT_STATUS.CANCELED', 'PAYMENT_STATUS.PARTIAL_CANCELED'),
           updated_by = p_by
     WHERE payment_id = p_payment_id;
    SET @payment_reason_type = NULL;
  END IF;
END$$

DELIMITER ;
