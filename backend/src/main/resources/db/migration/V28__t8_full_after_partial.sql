-- =====================================================================
-- V28 결제 T8 보강: 부분 취소 뒤 나머지를 취소하면 거절되던 문제 (2026-12-06, 혜택 시험에서 발견)
--   sp_t8_apply가 ① 금액 칸 ② 상태 순서로 두 번 고쳐서, ①이 끝난 순간 "부분 취소인데 취소 누계 = 결제 금액"이 돼
--   ck_payment_canceled(부분 취소면 누계 < 결제 금액)에 걸렸어요.
--   → 취소 완료(p_done_delta > 0)면 금액과 상태를 UPDATE 한 번에 바꿔요(SET은 왼쪽부터 계산돼서 상태는 바뀐 누계로 정해요).
--   이력 사유·처리자 구분(V25)은 그대로 넘겨요.
-- 이 파일은 백엔드에만 있어요 (sql/ 설계 복사본 T8에도 옮겨야 해요: backend/README.md)
-- =====================================================================
SET NAMES utf8mb4;
DELIMITER $$

DROP PROCEDURE IF EXISTS sp_t8_apply$$
CREATE PROCEDURE sp_t8_apply(IN p_payment_id BIGINT UNSIGNED, IN p_pending_delta BIGINT, IN p_done_delta BIGINT, IN p_by VARCHAR(50), IN p_reason VARCHAR(30))
  COMMENT 'T8 내부용: 결제 금액 칸 갱신(트리거만 호출)'
BEGIN
  IF p_done_delta > 0 THEN
    SET @payment_reason_type = p_reason;
    UPDATE payment
       SET cancel_pending_amount = cancel_pending_amount + p_pending_delta,
           canceled_total_amount = canceled_total_amount + p_done_delta,
           cancelable_amount = request_amount - canceled_total_amount - cancel_pending_amount,
           status = IF(canceled_total_amount >= request_amount, 'PAYMENT_STATUS.CANCELED', 'PAYMENT_STATUS.PARTIAL_CANCELED'),
           updated_by = p_by
     WHERE payment_id = p_payment_id;
    SET @payment_reason_type = NULL;
  ELSE
    UPDATE payment
       SET cancel_pending_amount = cancel_pending_amount + p_pending_delta,
           canceled_total_amount = canceled_total_amount + p_done_delta,
           cancelable_amount = request_amount - canceled_total_amount - cancel_pending_amount,
           updated_by = p_by
     WHERE payment_id = p_payment_id;
  END IF;
END$$

DELIMITER ;
