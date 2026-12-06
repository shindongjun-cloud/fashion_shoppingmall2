-- =====================================================================
-- 결제 T6: 결제 상태가 바뀌면 결제 상태 이력을 써요(T6만 씀)
--   앱이 넣어 주는 값: @payment_reason_type(예 'APPROVED'), @payment_reason, @payment_actor_type(예 'WEBHOOK')
--   처리자 구분을 안 넣으면 수정자 값(구분:ID)에서 꺼내요
-- =====================================================================
CREATE TRIGGER trg_t6_payment_ai AFTER INSERT ON payment FOR EACH ROW
BEGIN
  DECLARE v_t VARCHAR(20) DEFAULT IFNULL(@payment_actor_type, IF(fn_actor_type(NEW.created_by) = 'AGENT', 'SYSTEM', fn_actor_type(NEW.created_by)));
  INSERT INTO payment_status_history (payment_id, history_seq, before_status, after_status, change_reason_type, change_reason, changed_by_type, changed_by_id, created_by, updated_by)
  VALUES (NEW.payment_id, 1, NULL, NEW.status, CONCAT('PAYMENT_STATUS_REASON_TYPE.', IFNULL(@payment_reason_type, 'OPENED')), @payment_reason,
          CONCAT('PAYMENT_ACTOR_TYPE.', v_t), IF(v_t IN ('CUSTOMER', 'ADMIN'), fn_actor_id(NEW.created_by), NULL), NEW.created_by, NEW.created_by);
  SET @payment_reason_type = NULL, @payment_reason = NULL, @payment_actor_type = NULL;
END$$

CREATE TRIGGER trg_t6_payment_au AFTER UPDATE ON payment FOR EACH ROW
BEGIN
  DECLARE v_t VARCHAR(20) DEFAULT IFNULL(@payment_actor_type, IF(fn_actor_type(NEW.updated_by) = 'AGENT', 'SYSTEM', fn_actor_type(NEW.updated_by)));
  IF NOT (NEW.status <=> OLD.status) THEN
    IF @payment_reason_type IS NULL THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T6] @payment_reason_type(결제 상태 변경 사유)을 먼저 넣어 주세요';
    END IF;
    INSERT INTO payment_status_history (payment_id, history_seq, before_status, after_status, change_reason_type, change_reason, changed_by_type, changed_by_id, created_by, updated_by)
    SELECT NEW.payment_id, IFNULL(MAX(history_seq), 0) + 1, OLD.status, NEW.status, CONCAT('PAYMENT_STATUS_REASON_TYPE.', @payment_reason_type), @payment_reason,
           CONCAT('PAYMENT_ACTOR_TYPE.', v_t), IF(v_t IN ('CUSTOMER', 'ADMIN'), fn_actor_id(NEW.updated_by), NULL), NEW.updated_by, NEW.updated_by
      FROM payment_status_history WHERE payment_id = NEW.payment_id;
  END IF;
  SET @payment_reason_type = NULL, @payment_reason = NULL, @payment_actor_type = NULL;
END$$

-- 결제 T7: 결제 시작 관문 — 주문이 결제 대기이고 만료 전, 요청 금액 = 최종 결제 금액 (PM-22)
CREATE TRIGGER trg_t7_payment_bi BEFORE INSERT ON payment FOR EACH ROW
BEGIN
  DECLARE v_status VARCHAR(71); DECLARE v_exp DATETIME(3); DECLARE v_amt BIGINT;
  SELECT status, payment_expires_at, final_payment_amount INTO v_status, v_exp, v_amt FROM orders WHERE order_id = NEW.order_id FOR UPDATE;
  IF v_status <> 'ORDER_STATUS.PENDING' OR v_exp <= NOW(3) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T7] 결제 대기이고 만료 전인 주문만 결제를 시작할 수 있어요';
  END IF;
  IF NEW.request_amount <> v_amt THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T7] 결제 요청 금액이 주문 최종 결제 금액과 달라요';
  END IF;
  IF NEW.status <> 'PAYMENT_STATUS.IN_PROGRESS' OR NEW.canceled_total_amount <> 0 OR NEW.cancel_pending_amount <> 0 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T7] 결제는 진행 중·취소 0으로 시작해요';
  END IF;
END$$

-- =====================================================================
-- 결제 T8: 결제 취소 → 결제의 취소 누계·진행 중·취소 가능 금액·상태를 맞춰요(앱은 금액을 직접 쓰지 않음)
--   PM-68 부분 취소 불가면 전액만(직접 송금 예외), PM-142 한 번 직접 송금했으면 계속 직접 송금
--   환불 연결: 환불의 완료된 결제 취소 합 = 환불 총액이면 환불 완료(T23 관문 통과)
-- =====================================================================
CREATE TRIGGER trg_t8_payment_cancel_bi BEFORE INSERT ON payment_cancel FOR EACH ROW
BEGIN
  DECLARE v_cancelable BIGINT; DECLARE v_partial TINYINT; DECLARE v_status VARCHAR(71); DECLARE v_direct INT;
  SELECT cancelable_amount, is_partial_cancelable, status INTO v_cancelable, v_partial, v_status FROM payment WHERE payment_id = NEW.payment_id FOR UPDATE;
  IF v_status NOT IN ('PAYMENT_STATUS.DONE', 'PAYMENT_STATUS.PARTIAL_CANCELED') THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T8] 완료·부분 취소 결제만 취소할 수 있어요';
  END IF;
  IF NEW.status NOT IN ('CANCEL_STATUS.REQUESTED', 'CANCEL_STATUS.DONE') THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T8] 취소는 요청 또는 완료(결제업자 상계)로만 넣어요';
  END IF;
  IF NEW.cancel_amount > v_cancelable THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T8] 취소 금액이 취소 가능 금액보다 커요';
  END IF;
  IF v_partial = 0 AND NEW.refund_method_type = 'REFUND_METHOD_TYPE.PG_CANCEL' AND NEW.cancel_amount <> v_cancelable THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T8] 부분 취소가 안 되는 결제는 전액만 취소하거나 직접 송금해요 (PM-68)';
  END IF;
  SELECT COUNT(*) INTO v_direct FROM payment_cancel
   WHERE payment_id = NEW.payment_id AND refund_method_type = 'REFUND_METHOD_TYPE.DIRECT_TRANSFER' AND status = 'CANCEL_STATUS.DONE';
  IF v_direct > 0 AND NEW.refund_method_type <> 'REFUND_METHOD_TYPE.DIRECT_TRANSFER' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T8] 직접 송금한 결제는 이후에도 직접 송금만 가능해요 (PM-142)';
  END IF;
  IF NEW.cancel_seq IS NULL OR NEW.cancel_seq = 0 THEN
    SET NEW.cancel_seq = (SELECT IFNULL(MAX(cancel_seq), 0) + 1 FROM payment_cancel WHERE payment_id = NEW.payment_id);
  END IF;
END$$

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

CREATE TRIGGER trg_t8_payment_cancel_ai AFTER INSERT ON payment_cancel FOR EACH ROW
BEGIN
  IF NEW.status = 'CANCEL_STATUS.DONE' THEN
    CALL sp_t8_apply(NEW.payment_id, 0, NEW.cancel_amount, NEW.created_by, IF(NEW.cancel_reason_type = 'CANCEL_REASON_TYPE.PG_OFFSET', 'PG_OFFSET', 'PARTIAL_CANCEL'));
  ELSE
    CALL sp_t8_apply(NEW.payment_id, NEW.cancel_amount, 0, NEW.created_by, NULL);
  END IF;
END$$

CREATE TRIGGER trg_t8_payment_cancel_bu BEFORE UPDATE ON payment_cancel FOR EACH ROW
BEGIN
  IF NOT (NEW.cancel_amount <=> OLD.cancel_amount AND NEW.payment_id <=> OLD.payment_id AND NEW.refund_method_type <=> OLD.refund_method_type) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T8] 취소 금액·결제·환급 방식은 바꿀 수 없어요';
  END IF;
  IF NOT (NEW.status <=> OLD.status) AND NOT (
       (OLD.status = 'CANCEL_STATUS.REQUESTED' AND NEW.status IN ('CANCEL_STATUS.DONE', 'CANCEL_STATUS.FAILED', 'CANCEL_STATUS.UNKNOWN'))
    OR (OLD.status = 'CANCEL_STATUS.UNKNOWN'   AND NEW.status IN ('CANCEL_STATUS.DONE', 'CANCEL_STATUS.FAILED', 'CANCEL_STATUS.REQUESTED'))) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T8] 허용되지 않은 취소 상태 변경이에요';
  END IF;
END$$

CREATE TRIGGER trg_t8_payment_cancel_au AFTER UPDATE ON payment_cancel FOR EACH ROW
BEGIN
  DECLARE v_total BIGINT; DECLARE v_done BIGINT; DECLARE v_rstatus VARCHAR(71);
  IF NOT (NEW.status <=> OLD.status) THEN
    IF NEW.status = 'CANCEL_STATUS.DONE' THEN
      CALL sp_t8_apply(NEW.payment_id, -NEW.cancel_amount, NEW.cancel_amount, NEW.updated_by, 'PARTIAL_CANCEL');
      IF NEW.refund_id IS NOT NULL THEN
        SELECT refund_total_amount, status INTO v_total, v_rstatus FROM refund WHERE refund_id = NEW.refund_id;
        SELECT IFNULL(SUM(cancel_amount), 0) INTO v_done FROM payment_cancel WHERE refund_id = NEW.refund_id AND status = 'CANCEL_STATUS.DONE';
        IF v_done = v_total AND v_rstatus IN ('REFUND_STATUS.EXECUTING', 'REFUND_STATUS.PARTIAL_FAILED') THEN
          UPDATE refund SET status = 'REFUND_STATUS.COMPLETED', completed_at = NOW(3), updated_by = NEW.updated_by WHERE refund_id = NEW.refund_id;
        END IF;
      END IF;
    ELSEIF NEW.status = 'CANCEL_STATUS.FAILED' THEN
      CALL sp_t8_apply(NEW.payment_id, -NEW.cancel_amount, 0, NEW.updated_by, NULL);
    END IF;
  END IF;
END$$

-- =====================================================================
-- 배송 T10: 배송 상태 흐름 + 이력 + 연쇄
--   DL-43 집하 전 송장 필수, DL-41 분실은 관리자 + 사유, DL-151 배송 구분 = 출고 구분
--   DL-143 집하 → 출고 완료(T17이 예약 확정·원장 출고), DL-50 배송 완료 → 주문 상품(일반·재발송), 교환은 일시만
--   DL-154 분실 → 출고 상품 "분실"(재고 조정 없음)
--   앱이 넣어 주는 값: @delivery_changed_at(택배사 발생 시각), @delivery_source_type(예 'CARRIER_QUERY'), @delivery_reason
-- =====================================================================
CREATE TRIGGER trg_t10_delivery_bi BEFORE INSERT ON delivery FOR EACH ROW
BEGIN
  DECLARE v_type VARCHAR(71); DECLARE v_order BIGINT UNSIGNED;
  SELECT shipment_type, order_id INTO v_type, v_order FROM shipment WHERE shipment_id = NEW.shipment_id;
  IF NOT (v_type <=> NEW.delivery_type) OR NOT (v_order <=> NEW.order_id) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T10] 배송 구분·주문이 출고와 달라요 (DL-151)';
  END IF;
  IF NEW.status <> 'DELIVERY_STATUS.WAITING' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T10] 배송은 배송 대기로 시작해요';
  END IF;
END$$

CREATE TRIGGER trg_t10_delivery_bu BEFORE UPDATE ON delivery FOR EACH ROW
BEGIN
  IF NOT (NEW.delivery_type <=> OLD.delivery_type AND NEW.order_id <=> OLD.order_id AND NEW.shipment_id <=> OLD.shipment_id) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T10] 배송의 구분·주문·출고는 바꿀 수 없어요';
  END IF;
  IF NOT (NEW.status <=> OLD.status) THEN
    IF NOT (
         (OLD.status = 'DELIVERY_STATUS.WAITING'          AND NEW.status IN ('DELIVERY_STATUS.PICKED_UP', 'DELIVERY_STATUS.CANCELED'))
      OR (OLD.status = 'DELIVERY_STATUS.PICKED_UP'        AND NEW.status IN ('DELIVERY_STATUS.IN_TRANSIT', 'DELIVERY_STATUS.OUT_FOR_DELIVERY', 'DELIVERY_STATUS.DELIVERED', 'DELIVERY_STATUS.BOUNCED', 'DELIVERY_STATUS.LOST'))
      OR (OLD.status = 'DELIVERY_STATUS.IN_TRANSIT'       AND NEW.status IN ('DELIVERY_STATUS.OUT_FOR_DELIVERY', 'DELIVERY_STATUS.DELIVERED', 'DELIVERY_STATUS.BOUNCED', 'DELIVERY_STATUS.LOST'))
      OR (OLD.status = 'DELIVERY_STATUS.OUT_FOR_DELIVERY' AND NEW.status IN ('DELIVERY_STATUS.IN_TRANSIT', 'DELIVERY_STATUS.DELIVERED', 'DELIVERY_STATUS.BOUNCED'))) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T10] 허용되지 않은 배송 상태 변경이에요 (DL-41)';
    END IF;
    IF NEW.status = 'DELIVERY_STATUS.PICKED_UP' THEN
      IF NEW.tracking_no IS NULL THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T10] 집하 전에 송장번호가 있어야 해요 (DL-43)';
      END IF;
      IF NEW.picked_up_at IS NULL THEN SET NEW.picked_up_at = IFNULL(@delivery_changed_at, NOW(3)); END IF;
    END IF;
    IF NEW.status = 'DELIVERY_STATUS.LOST' AND (fn_actor_type(NEW.updated_by) <> 'ADMIN' OR @delivery_reason IS NULL) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T10] 분실 확정은 관리자가 사유와 함께 해요 (DL-154)';
    END IF;
  END IF;
END$$

CREATE TRIGGER trg_t10_delivery_au AFTER UPDATE ON delivery FOR EACH ROW
BEGIN
  DECLARE v_by VARCHAR(50) DEFAULT NEW.updated_by;
  DECLARE v_at DATETIME(3) DEFAULT IFNULL(@delivery_changed_at, NOW(3));
  IF NOT (NEW.status <=> OLD.status) THEN
    INSERT INTO delivery_status_history (delivery_id, status_history_seq, before_status, after_status, changed_at, changed_by_type, changed_by_id, change_source_type, change_reason, created_by, updated_by)
    SELECT NEW.delivery_id, IFNULL(MAX(status_history_seq), 0) + 1, OLD.status, NEW.status, v_at, fn_actor3(v_by), fn_actor_id(v_by),
           CONCAT('DELIVERY_SOURCE_TYPE.', IFNULL(@delivery_source_type, IF(fn_actor_type(v_by) = 'ADMIN', 'ADMIN_INPUT', IF(fn_actor_type(v_by) = 'CUSTOMER', 'CUSTOMER_CONFIRM', 'CARRIER_QUERY')))),
           @delivery_reason, v_by, v_by
      FROM delivery_status_history WHERE delivery_id = NEW.delivery_id;

    IF NEW.status = 'DELIVERY_STATUS.PICKED_UP' THEN
      UPDATE shipment SET status = 'SHIPMENT_STATUS.SHIPPED', shipped_at = NEW.picked_up_at, updated_by = v_by WHERE shipment_id = NEW.shipment_id;
    ELSEIF NEW.status = 'DELIVERY_STATUS.DELIVERED' THEN
      IF NEW.delivery_type IN ('DELIVERY_TYPE.NORMAL', 'DELIVERY_TYPE.RESEND') THEN
        SET @item_reason_type = 'DELIVERED';
        UPDATE order_item oi JOIN shipment_item si ON si.order_id = oi.order_id AND si.order_item_seq = oi.order_item_seq
           SET oi.status = 'ORDER_ITEM_STATUS.DELIVERED', oi.delivered_at = NEW.delivered_at,
               oi.auto_confirm_at = NEW.delivered_at + INTERVAL 7 DAY, oi.updated_by = v_by
         WHERE si.shipment_id = NEW.shipment_id AND oi.status = 'ORDER_ITEM_STATUS.SHIPPED';
        SET @item_reason_type = NULL;
      ELSEIF NEW.delivery_type = 'DELIVERY_TYPE.EXCHANGE' THEN
        UPDATE order_item oi JOIN shipment_item si ON si.order_id = oi.order_id AND si.order_item_seq = oi.order_item_seq
           SET oi.delivered_at = NEW.delivered_at, oi.auto_confirm_at = NEW.delivered_at + INTERVAL 7 DAY, oi.updated_by = v_by
         WHERE si.shipment_id = NEW.shipment_id;
      END IF;
    ELSEIF NEW.status = 'DELIVERY_STATUS.LOST' THEN
      UPDATE shipment_item SET status = 'SHIPMENT_ITEM_STATUS.LOST', updated_by = v_by
       WHERE shipment_id = NEW.shipment_id AND status = 'SHIPMENT_ITEM_STATUS.SHIPPED';
    ELSEIF NEW.status = 'DELIVERY_STATUS.CANCELED' THEN
      UPDATE shipment SET status = 'SHIPMENT_STATUS.CANCELED', canceled_at = NOW(3), cancel_reason = NEW.cancel_reason, updated_by = v_by
       WHERE shipment_id = NEW.shipment_id AND status <> 'SHIPMENT_STATUS.CANCELED';
    END IF;
  END IF;
  SET @delivery_changed_at = NULL, @delivery_source_type = NULL, @delivery_reason = NULL;
END$$

-- =====================================================================
-- 배송 T11: 회수 상태 흐름 + 상태 변경 일시 + 신청 없는 반품의 주문 연결은 한 번만
--   수거 → 이 회수ID를 가진 클레임 상품 → 원래 출고 상품 "회수 중" (DL-144)
-- =====================================================================
CREATE TRIGGER trg_t11_return_shipment_bu BEFORE UPDATE ON return_shipment FOR EACH ROW
BEGIN
  IF OLD.order_id IS NOT NULL AND NOT (NEW.order_id <=> OLD.order_id) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T11] 회수의 주문 연결은 한 번만 할 수 있어요 (DL-76)';
  END IF;
  IF OLD.order_id IS NULL AND NEW.order_id IS NOT NULL AND NEW.order_linked_at IS NULL THEN
    SET NEW.order_linked_at = NOW(3);
  END IF;
  IF NOT (NEW.status <=> OLD.status) THEN
    IF NOT (
         (OLD.status = 'RETURN_SHIPMENT_STATUS.WAITING'    AND NEW.status IN ('RETURN_SHIPMENT_STATUS.REGISTERED', 'RETURN_SHIPMENT_STATUS.CANCELED', 'RETURN_SHIPMENT_STATUS.PICKED_UP', 'RETURN_SHIPMENT_STATUS.IN_TRANSIT', 'RETURN_SHIPMENT_STATUS.ARRIVED'))
      OR (OLD.status = 'RETURN_SHIPMENT_STATUS.REGISTERED' AND NEW.status IN ('RETURN_SHIPMENT_STATUS.PICKED_UP', 'RETURN_SHIPMENT_STATUS.CANCELED', 'RETURN_SHIPMENT_STATUS.FAILED'))
      OR (OLD.status = 'RETURN_SHIPMENT_STATUS.FAILED'     AND NEW.status IN ('RETURN_SHIPMENT_STATUS.REGISTERED', 'RETURN_SHIPMENT_STATUS.CANCELED'))
      OR (OLD.status = 'RETURN_SHIPMENT_STATUS.PICKED_UP'  AND NEW.status IN ('RETURN_SHIPMENT_STATUS.IN_TRANSIT', 'RETURN_SHIPMENT_STATUS.ARRIVED'))
      OR (OLD.status = 'RETURN_SHIPMENT_STATUS.IN_TRANSIT' AND NEW.status = 'RETURN_SHIPMENT_STATUS.ARRIVED')) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T11] 허용되지 않은 회수 상태 변경이에요 (DL-71)';
    END IF;
    SET NEW.status_changed_at = NOW(3);
    IF NEW.status = 'RETURN_SHIPMENT_STATUS.REGISTERED' AND NEW.registered_at IS NULL THEN SET NEW.registered_at = NOW(3); END IF;
    IF NEW.status = 'RETURN_SHIPMENT_STATUS.PICKED_UP' AND NEW.picked_up_at IS NULL THEN SET NEW.picked_up_at = NOW(3); END IF;
    IF NEW.status = 'RETURN_SHIPMENT_STATUS.ARRIVED' AND NEW.arrived_at IS NULL THEN SET NEW.arrived_at = NOW(3); END IF;
    IF NEW.status = 'RETURN_SHIPMENT_STATUS.FAILED' THEN SET NEW.pickup_fail_count = OLD.pickup_fail_count + 1; END IF;
    IF NEW.status = 'RETURN_SHIPMENT_STATUS.PICKED_UP' THEN SET NEW.entrance_access_encrypted = NULL; END IF;
  END IF;
END$$

CREATE TRIGGER trg_t11_return_shipment_au AFTER UPDATE ON return_shipment FOR EACH ROW
BEGIN
  IF NOT (NEW.status <=> OLD.status) AND NEW.status = 'RETURN_SHIPMENT_STATUS.PICKED_UP' THEN
    UPDATE shipment_item si JOIN claim_item ci ON ci.order_id = si.order_id AND ci.order_item_seq = si.order_item_seq
       SET si.status = 'SHIPMENT_ITEM_STATUS.RETURNING', si.updated_by = NEW.updated_by
     WHERE ci.return_shipment_id = NEW.return_shipment_id AND ci.status <> 'CLAIM_ITEM_STATUS.WITHDRAWN'
       AND si.status = 'SHIPMENT_ITEM_STATUS.SHIPPED';
  END IF;
END$$

-- 배송 T12: 사용 상태가 된 배송비 정책과 그 배송 구역은 고치지 않아요(새 버전을 만들어요) (DL-08, DL-20)
CREATE TRIGGER trg_t12_shipping_fee_policy_bu BEFORE UPDATE ON shipping_fee_policy FOR EACH ROW
BEGIN
  IF OLD.status = 'VERSION_STATUS.ACTIVE' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T12] 사용 중인 배송비 정책은 고칠 수 없어요. 새 버전을 만들어요';
  END IF;
END$$

CREATE TRIGGER trg_t12_shipping_fee_policy_bd BEFORE DELETE ON shipping_fee_policy FOR EACH ROW
BEGIN
  IF OLD.status = 'VERSION_STATUS.ACTIVE' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T12] 사용 중인 배송비 정책은 지울 수 없어요';
  END IF;
END$$

CREATE TRIGGER trg_t12_delivery_zone_bi BEFORE INSERT ON delivery_zone FOR EACH ROW
BEGIN
  IF (SELECT status FROM shipping_fee_policy WHERE start_at = NEW.policy_start_at) = 'VERSION_STATUS.ACTIVE' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T12] 사용 중인 배송비 정책의 구역은 바꿀 수 없어요';
  END IF;
END$$

CREATE TRIGGER trg_t12_delivery_zone_bu BEFORE UPDATE ON delivery_zone FOR EACH ROW
BEGIN
  IF (SELECT status FROM shipping_fee_policy WHERE start_at = OLD.policy_start_at) = 'VERSION_STATUS.ACTIVE' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T12] 사용 중인 배송비 정책의 구역은 바꿀 수 없어요';
  END IF;
END$$

CREATE TRIGGER trg_t12_delivery_zone_bd BEFORE DELETE ON delivery_zone FOR EACH ROW
BEGIN
  IF (SELECT status FROM shipping_fee_policy WHERE start_at = OLD.policy_start_at) = 'VERSION_STATUS.ACTIVE' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T12] 사용 중인 배송비 정책의 구역은 바꿀 수 없어요';
  END IF;
END$$
