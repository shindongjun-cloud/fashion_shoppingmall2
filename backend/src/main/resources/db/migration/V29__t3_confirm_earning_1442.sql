-- =====================================================================
-- V29 주문 T3 보강: 구매 확정 때 적립 확정 원장이 MySQL 1442로 거절되던 문제 (2026-12-06, 혜택 연결 뒤 교환 시험에서 발견)
--   T3이 "INSERT INTO point_ledger ... SELECT ... FROM point_earning"으로 원장을 넣으면, 원장 트리거(T18)가 같은 point_earning의
--   남은 금액을 고치려다 "이 문장이 이미 쓰는 테이블은 트리거에서 고칠 수 없어요"(1442)로 실패해요. 적립 건이 생긴 뒤에야 드러났어요.
--   → 적립 건을 하나씩 변수로 읽고(INSERT가 point_earning을 읽지 않게) INSERT ... VALUES로 넣어요. 나머지는 V14와 같아요.
-- 이 파일은 백엔드에만 있어요 (sql/ 설계 복사본 T3에도 옮겨야 해요: backend/README.md)
-- =====================================================================
SET NAMES utf8mb4;
DELIMITER $$

DROP TRIGGER IF EXISTS trg_t3_order_item_au$$
CREATE TRIGGER trg_t3_order_item_au AFTER UPDATE ON order_item FOR EACH ROW
BEGIN
  DECLARE v_by VARCHAR(50) DEFAULT NEW.updated_by;
  DECLARE v_eid BIGINT UNSIGNED;
  DECLARE v_member BIGINT UNSIGNED;
  DECLARE v_amount BIGINT;
  DECLARE v_guard INT DEFAULT 0;
  IF NOT (NEW.status <=> OLD.status) THEN
    INSERT INTO order_item_status_history (order_id, order_item_seq, status_history_seq, before_status, after_status, change_reason_type, change_reason, changed_by_type, changed_by_id, created_by, updated_by)
    SELECT NEW.order_id, NEW.order_item_seq, IFNULL(MAX(status_history_seq), 0) + 1, OLD.status, NEW.status,
           CONCAT('ORDER_ITEM_STATUS_REASON_TYPE.', @item_reason_type), @item_reason, fn_actor3(v_by), fn_actor_id(v_by), v_by, v_by
      FROM order_item_status_history WHERE order_id = NEW.order_id AND order_item_seq = NEW.order_item_seq;

    IF NEW.status = 'ORDER_ITEM_STATUS.CONFIRMED' THEN
      -- 구매 확정 → 구매 적립 확정 + (게시된 리뷰가 있으면) 리뷰 적립 확정 (O-164, BN-111)
      UPDATE point_earning e
         SET e.status = 'POINT_EARNING_STATUS.CONFIRMED', e.confirmed_at = NOW(3),
             e.expires_at = fn_end_of_day(NOW(3) + INTERVAL IF(e.earn_type = 'POINT_EARN_TYPE.PURCHASE', 12, 6) MONTH),
             e.updated_by = v_by
       WHERE e.order_id = NEW.order_id AND e.order_item_seq = NEW.order_item_seq AND e.status = 'POINT_EARNING_STATUS.PENDING'
         AND (e.earn_type = 'POINT_EARN_TYPE.PURCHASE'
              OR (e.earn_type = 'POINT_EARN_TYPE.REVIEW' AND EXISTS (SELECT 1 FROM review r WHERE r.review_id = e.review_id AND r.status = 'REVIEW_STATUS.POSTED')));
      -- 확정됐는데 아직 적립 확정 원장이 없는 건마다 1줄 (한 줄에 구매·리뷰 최대 2건, 안전하게 10번까지)
      confirm_loop: LOOP
        SET v_eid = NULL;
        SELECT e.point_earning_id, e.member_id, e.earn_amount INTO v_eid, v_member, v_amount
          FROM point_earning e
         WHERE e.order_id = NEW.order_id AND e.order_item_seq = NEW.order_item_seq
           AND e.status = 'POINT_EARNING_STATUS.CONFIRMED' AND e.remaining_amount = 0
           AND NOT EXISTS (SELECT 1 FROM point_ledger l WHERE l.point_earning_id = e.point_earning_id AND l.tx_type = 'POINT_TX_TYPE.EARN_CONFIRM')
         ORDER BY e.point_earning_id LIMIT 1;
        IF v_eid IS NULL OR v_guard >= 10 THEN
          LEAVE confirm_loop;
        END IF;
        INSERT INTO point_ledger (member_id, tx_type, change_point, order_id, point_earning_id, tx_reason, created_by, updated_by)
        VALUES (v_member, 'POINT_TX_TYPE.EARN_CONFIRM', v_amount, NEW.order_id, v_eid, '구매 확정 적립', v_by, v_by);
        SET v_guard = v_guard + 1;
      END LOOP;
    ELSEIF NEW.status IN ('ORDER_ITEM_STATUS.CANCELED', 'ORDER_ITEM_STATUS.RETURNED') THEN
      -- 취소·반품 완료 → 적립 예정 취소 (확정 뒤 회수는 환불 쓰기 함수, O-167)
      UPDATE point_earning SET status = 'POINT_EARNING_STATUS.CANCELED', updated_by = v_by
       WHERE order_id = NEW.order_id AND order_item_seq = NEW.order_item_seq AND status = 'POINT_EARNING_STATUS.PENDING';
    END IF;
  END IF;
END$$

DELIMITER ;
