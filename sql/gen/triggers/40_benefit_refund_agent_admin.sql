-- =====================================================================
-- 혜택 T18: 포인트 원장 → 잔고·적립 건 남은 금액. 앱은 보유 포인트를 직접 쓰지 않아요
--   적립 건: 적립 예정이 생기면 잔고의 적립 예정 +, 예정에서 벗어나면 −
--   원장: 적립 확정 → 남은 금액 = 적립, 회수·소멸 → 남은 금액 −, 사용 환원 → 확정·사용 완료 건이면 남은 금액 +
--         만료·회수된 건으로 환원하는 "짝"(원래 원장 칸이 있는 소멸·회수)은 남은 금액을 바꾸지 않아요 (BN-76, BN-81)
--   사용 배분: 꺼낸 적립 건의 남은 금액 −, 0이면 사용 완료
-- =====================================================================
CREATE TRIGGER trg_t18_point_earning_ai AFTER INSERT ON point_earning FOR EACH ROW
BEGIN
  INSERT IGNORE INTO member_point_balance (member_id, created_by, updated_by) VALUES (NEW.member_id, NEW.created_by, NEW.created_by);
  IF NEW.status = 'POINT_EARNING_STATUS.PENDING' THEN
    UPDATE member_point_balance SET pending_point = pending_point + NEW.earn_amount, updated_by = NEW.created_by WHERE member_id = NEW.member_id;
  END IF;
END$$

CREATE TRIGGER trg_t18_point_earning_bu BEFORE UPDATE ON point_earning FOR EACH ROW
BEGIN
  IF NOT (NEW.earn_amount <=> OLD.earn_amount AND NEW.member_id <=> OLD.member_id AND NEW.earn_type <=> OLD.earn_type) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T18] 적립 금액·회원·구분은 바꿀 수 없어요';
  END IF;
  IF NOT (NEW.status <=> OLD.status) AND NOT (
       (OLD.status = 'POINT_EARNING_STATUS.PENDING'     AND NEW.status IN ('POINT_EARNING_STATUS.CONFIRMED', 'POINT_EARNING_STATUS.CANCELED'))
    OR (OLD.status = 'POINT_EARNING_STATUS.CONFIRMED'   AND NEW.status IN ('POINT_EARNING_STATUS.USED_UP', 'POINT_EARNING_STATUS.CLAWED_BACK', 'POINT_EARNING_STATUS.EXPIRED', 'POINT_EARNING_STATUS.VOIDED_WITHDRAW'))
    OR (OLD.status = 'POINT_EARNING_STATUS.USED_UP'     AND NEW.status IN ('POINT_EARNING_STATUS.CONFIRMED', 'POINT_EARNING_STATUS.CLAWED_BACK'))) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T18] 허용되지 않은 적립 건 상태 변경이에요 (BN-76)';
  END IF;
END$$

CREATE TRIGGER trg_t18_point_earning_au AFTER UPDATE ON point_earning FOR EACH ROW
BEGIN
  IF OLD.status = 'POINT_EARNING_STATUS.PENDING' AND NEW.status <> 'POINT_EARNING_STATUS.PENDING' THEN
    UPDATE member_point_balance SET pending_point = pending_point - OLD.earn_amount, updated_by = NEW.updated_by WHERE member_id = NEW.member_id;
  END IF;
END$$

CREATE TRIGGER trg_t18_point_ledger_bi BEFORE INSERT ON point_ledger FOR EACH ROW
BEGIN
  DECLARE v_balance BIGINT;
  INSERT IGNORE INTO member_point_balance (member_id, created_by, updated_by) VALUES (NEW.member_id, NEW.created_by, NEW.created_by);
  SELECT balance_point INTO v_balance FROM member_point_balance WHERE member_id = NEW.member_id FOR UPDATE;
  SET NEW.balance_after = v_balance + NEW.change_point;
END$$

CREATE TRIGGER trg_t18_point_ledger_ai AFTER INSERT ON point_ledger FOR EACH ROW
BEGIN
  DECLARE v_estatus VARCHAR(71);
  UPDATE member_point_balance SET balance_point = NEW.balance_after, last_ledger_id = NEW.point_ledger_id,
         last_changed_at = NEW.created_at, updated_by = NEW.created_by
   WHERE member_id = NEW.member_id;
  IF NEW.point_earning_id IS NOT NULL THEN
    SELECT status INTO v_estatus FROM point_earning WHERE point_earning_id = NEW.point_earning_id FOR UPDATE;
    IF NEW.tx_type = 'POINT_TX_TYPE.EARN_CONFIRM' THEN
      UPDATE point_earning SET remaining_amount = NEW.change_point, updated_by = NEW.created_by WHERE point_earning_id = NEW.point_earning_id;
    ELSEIF NEW.tx_type = 'POINT_TX_TYPE.USE_RESTORE' AND v_estatus IN ('POINT_EARNING_STATUS.CONFIRMED', 'POINT_EARNING_STATUS.USED_UP') THEN
      UPDATE point_earning SET remaining_amount = remaining_amount + NEW.change_point, status = 'POINT_EARNING_STATUS.CONFIRMED', updated_by = NEW.created_by
       WHERE point_earning_id = NEW.point_earning_id;
    ELSEIF NEW.tx_type IN ('POINT_TX_TYPE.CLAWBACK', 'POINT_TX_TYPE.EXPIRE', 'POINT_TX_TYPE.WITHDRAW_VOID', 'POINT_TX_TYPE.ADMIN_DEDUCT')
           AND NEW.original_ledger_id IS NULL THEN
      UPDATE point_earning SET remaining_amount = remaining_amount + NEW.change_point, updated_by = NEW.created_by
       WHERE point_earning_id = NEW.point_earning_id;
    END IF;
  END IF;
END$$

CREATE TRIGGER trg_t18_point_ledger_bu BEFORE UPDATE ON point_ledger FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T18] 포인트 원장은 고칠 수 없어요';
END$$

CREATE TRIGGER trg_t18_point_ledger_bd BEFORE DELETE ON point_ledger FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T18] 포인트 원장은 지울 수 없어요';
END$$

CREATE TRIGGER trg_t18_point_usage_allocation_bi BEFORE INSERT ON point_usage_allocation FOR EACH ROW
BEGIN
  DECLARE v_type VARCHAR(71);
  SELECT tx_type INTO v_type FROM point_ledger WHERE point_ledger_id = NEW.point_ledger_id;
  IF v_type <> 'POINT_TX_TYPE.USE' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T18] 사용 배분은 "사용" 원장에만 붙어요';
  END IF;
END$$

CREATE TRIGGER trg_t18_point_usage_allocation_ai AFTER INSERT ON point_usage_allocation FOR EACH ROW
BEGIN
  UPDATE point_earning
     SET remaining_amount = remaining_amount - NEW.allocated_amount,
         status = IF(remaining_amount = 0, 'POINT_EARNING_STATUS.USED_UP', status),
         updated_by = NEW.created_by
   WHERE point_earning_id = NEW.point_earning_id;
END$$

-- =====================================================================
-- 혜택 T19: 주문 쿠폰 사용 → 회원 쿠폰 상태 (앱은 회원 쿠폰을 사용 예정·완료로 직접 바꾸지 않아요)
--   사용 예정 → 사용 완료·복원, 사용 완료 → 복원 (BN-57)
--   복원: 다른 살아 있는 사용이 없을 때만 되돌리고(BN-112), 판매자 사유면 만료 + 7일(이미 연장된 쿠폰은 제외, BN-47)
-- =====================================================================
CREATE TRIGGER trg_t19_order_coupon_use_bi BEFORE INSERT ON order_coupon_use FOR EACH ROW
BEGIN
  DECLARE v_status VARCHAR(71); DECLARE v_kind VARCHAR(71); DECLARE v_member BIGINT UNSIGNED; DECLARE v_customer BIGINT UNSIGNED; DECLARE v_exp DATETIME(3);
  SELECT ci.status, cp.coupon_kind_type, ci.member_id, ci.expires_at INTO v_status, v_kind, v_member, v_exp
    FROM coupon_issue ci JOIN coupon_policy cp ON cp.coupon_policy_id = ci.coupon_policy_id
   WHERE ci.coupon_issue_id = NEW.coupon_issue_id FOR UPDATE;
  SELECT customer_id INTO v_customer FROM orders WHERE order_id = NEW.order_id;
  IF NEW.status <> 'COUPON_USE_STATUS.RESERVED' OR v_status <> 'COUPON_ISSUE_STATUS.AVAILABLE' OR v_exp <= NOW(3) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T19] 사용 가능한 쿠폰만 사용 예정으로 넣을 수 있어요';
  END IF;
  IF NOT (v_member <=> v_customer) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T19] 주문한 회원의 쿠폰이 아니에요';
  END IF;
  IF NOT (NEW.coupon_kind_type <=> v_kind) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T19] 쿠폰 종류가 정책과 달라요';
  END IF;
  IF NEW.coupon_use_seq IS NULL OR NEW.coupon_use_seq = 0 THEN
    SET NEW.coupon_use_seq = (SELECT IFNULL(MAX(coupon_use_seq), 0) + 1 FROM order_coupon_use WHERE order_id = NEW.order_id);
  END IF;
END$$

CREATE TRIGGER trg_t19_order_coupon_use_ai AFTER INSERT ON order_coupon_use FOR EACH ROW
BEGIN
  SET @trg_t19_allow = 1;
  UPDATE coupon_issue SET status = 'COUPON_ISSUE_STATUS.RESERVED', status_changed_at = NOW(3), updated_by = NEW.created_by
   WHERE coupon_issue_id = NEW.coupon_issue_id;
  SET @trg_t19_allow = NULL;
END$$

CREATE TRIGGER trg_t19_order_coupon_use_bu BEFORE UPDATE ON order_coupon_use FOR EACH ROW
BEGIN
  IF NOT (NEW.coupon_issue_id <=> OLD.coupon_issue_id AND NEW.discount_amount <=> OLD.discount_amount AND NEW.eligible_amount <=> OLD.eligible_amount) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T19] 쿠폰·금액은 바꿀 수 없어요';
  END IF;
  IF NOT (NEW.status <=> OLD.status) AND NOT (
       (OLD.status = 'COUPON_USE_STATUS.RESERVED' AND NEW.status IN ('COUPON_USE_STATUS.USED', 'COUPON_USE_STATUS.RESTORED'))
    OR (OLD.status = 'COUPON_USE_STATUS.USED'     AND NEW.status = 'COUPON_USE_STATUS.RESTORED')) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T19] 허용되지 않은 쿠폰 사용 상태 변경이에요 (BN-57)';
  END IF;
END$$

CREATE TRIGGER trg_t19_order_coupon_use_au AFTER UPDATE ON order_coupon_use FOR EACH ROW
BEGIN
  DECLARE v_live INT;
  IF NOT (NEW.status <=> OLD.status) THEN
    SET @trg_t19_allow = 1;
    IF NEW.status = 'COUPON_USE_STATUS.USED' THEN
      UPDATE coupon_issue SET status = 'COUPON_ISSUE_STATUS.USED', status_changed_at = NOW(3), updated_by = NEW.updated_by
       WHERE coupon_issue_id = NEW.coupon_issue_id;
    ELSEIF NEW.status = 'COUPON_USE_STATUS.RESTORED' THEN
      SELECT COUNT(*) INTO v_live FROM order_coupon_use
       WHERE coupon_issue_id = NEW.coupon_issue_id AND status IN ('COUPON_USE_STATUS.RESERVED', 'COUPON_USE_STATUS.USED');
      IF v_live = 0 THEN
        IF NEW.restore_reason_type = 'COUPON_RESTORE_REASON_TYPE.SELLER_FAULT' THEN
          UPDATE coupon_issue SET expires_at = expires_at + INTERVAL 7 DAY, expiry_change_reason = '판매자 사유 복원 + 7일 연장'
           WHERE coupon_issue_id = NEW.coupon_issue_id AND expires_at = original_expires_at;
        END IF;
        UPDATE coupon_issue
           SET status = IF(expires_at > NOW(3), 'COUPON_ISSUE_STATUS.AVAILABLE', 'COUPON_ISSUE_STATUS.EXPIRED'),
               status_changed_at = NOW(3), updated_by = NEW.updated_by
         WHERE coupon_issue_id = NEW.coupon_issue_id;
      END IF;
    END IF;
    SET @trg_t19_allow = NULL;
  END IF;
END$$

CREATE TRIGGER trg_t19_coupon_issue_bu BEFORE UPDATE ON coupon_issue FOR EACH ROW
BEGIN
  IF NOT (NEW.status <=> OLD.status) THEN
    IF (NEW.status IN ('COUPON_ISSUE_STATUS.RESERVED', 'COUPON_ISSUE_STATUS.USED') OR OLD.status IN ('COUPON_ISSUE_STATUS.RESERVED', 'COUPON_ISSUE_STATUS.USED'))
       AND IFNULL(@trg_t19_allow, 0) <> 1 THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T19] 사용 예정·사용 완료는 주문 쿠폰 사용으로만 바뀌어요';
    END IF;
    SET NEW.status_changed_at = NOW(3);
  END IF;
END$$

-- 혜택 T20: 발급 중 이후 쿠폰 정책은 상태 말고 고칠 수 없고, 대상도 바꿀 수 없어요 (BN-27)
CREATE TRIGGER trg_t20_coupon_policy_bu BEFORE UPDATE ON coupon_policy FOR EACH ROW
BEGIN
  IF OLD.status <> 'COUPON_POLICY_STATUS.DRAFT' AND NOT (
       NEW.coupon_purpose_type <=> OLD.coupon_purpose_type AND NEW.coupon_kind_type <=> OLD.coupon_kind_type
       AND NEW.discount_type <=> OLD.discount_type AND NEW.discount_value <=> OLD.discount_value
       AND NEW.max_discount_amount <=> OLD.max_discount_amount AND NEW.min_order_amount <=> OLD.min_order_amount
       AND NEW.is_sale_item_allowed <=> OLD.is_sale_item_allowed AND NEW.is_first_purchase_only <=> OLD.is_first_purchase_only
       AND NEW.target_scope_type <=> OLD.target_scope_type AND NEW.validity_type <=> OLD.validity_type
       AND NEW.valid_days <=> OLD.valid_days AND NEW.valid_from <=> OLD.valid_from AND NEW.valid_to <=> OLD.valid_to
       AND NEW.issue_limit_type <=> OLD.issue_limit_type AND NEW.promotion_id <=> OLD.promotion_id) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T20] 발급을 시작한 쿠폰 정책의 조건은 고칠 수 없어요';
  END IF;
  IF OLD.status = 'COUPON_POLICY_STATUS.ENDED' AND NOT (NEW.status <=> OLD.status) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T20] 종료된 쿠폰 정책은 다시 열 수 없어요';
  END IF;
END$$

CREATE TRIGGER trg_t20_coupon_policy_target_bi BEFORE INSERT ON coupon_policy_target FOR EACH ROW
BEGIN
  IF (SELECT status FROM coupon_policy WHERE coupon_policy_id = NEW.coupon_policy_id) <> 'COUPON_POLICY_STATUS.DRAFT' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T20] 발급을 시작한 쿠폰 정책의 대상은 바꿀 수 없어요';
  END IF;
END$$

CREATE TRIGGER trg_t20_coupon_policy_target_bu BEFORE UPDATE ON coupon_policy_target FOR EACH ROW
BEGIN
  IF (SELECT status FROM coupon_policy WHERE coupon_policy_id = OLD.coupon_policy_id) <> 'COUPON_POLICY_STATUS.DRAFT' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T20] 발급을 시작한 쿠폰 정책의 대상은 바꿀 수 없어요';
  END IF;
END$$

CREATE TRIGGER trg_t20_coupon_policy_target_bd BEFORE DELETE ON coupon_policy_target FOR EACH ROW
BEGIN
  IF (SELECT status FROM coupon_policy WHERE coupon_policy_id = OLD.coupon_policy_id) <> 'COUPON_POLICY_STATUS.DRAFT' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T20] 발급을 시작한 쿠폰 정책의 대상은 바꿀 수 없어요';
  END IF;
END$$

-- =====================================================================
-- 환불 T21: 클레임·클레임 상품 상태 흐름 + 상태 이력 + 판정 변경 + 주문 상품 결과 연쇄
--   앱이 넣어 주는 값: @claim_reason(상태 변경 사유. 판정 변경이면 필수)
-- =====================================================================
CREATE TRIGGER trg_t21_claim_ai AFTER INSERT ON claim FOR EACH ROW
BEGIN
  INSERT INTO claim_status_history (claim_id, history_seq, history_target_type, claim_item_seq, before_status, after_status, change_reason, changed_by_type, changed_by_id, created_by, updated_by)
  VALUES (NEW.claim_id, 1, 'CLAIM_HISTORY_TARGET_TYPE.CLAIM', NULL, NULL, NEW.status, NULL,
          CONCAT('CLAIM_ACTOR_TYPE.', IF(fn_actor_type(NEW.created_by) IN ('CUSTOMER', 'ADMIN'), fn_actor_type(NEW.created_by), 'SYSTEM')), fn_actor_id(NEW.created_by), NEW.created_by, NEW.created_by);
END$$

CREATE TRIGGER trg_t21_claim_bu BEFORE UPDATE ON claim FOR EACH ROW
BEGIN
  IF NOT (NEW.order_id <=> OLD.order_id AND NEW.claim_type <=> OLD.claim_type) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T21] 클레임의 주문·유형은 바꿀 수 없어요';
  END IF;
  IF NOT (NEW.status <=> OLD.status) AND OLD.status IN ('CLAIM_STATUS.COMPLETED', 'CLAIM_STATUS.WITHDRAWN') THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T21] 끝난 클레임의 상태는 바꿀 수 없어요';
  END IF;
END$$

CREATE TRIGGER trg_t21_claim_au AFTER UPDATE ON claim FOR EACH ROW
BEGIN
  IF NOT (NEW.status <=> OLD.status) THEN
    INSERT INTO claim_status_history (claim_id, history_seq, history_target_type, claim_item_seq, before_status, after_status, change_reason, changed_by_type, changed_by_id, created_by, updated_by)
    SELECT NEW.claim_id, IFNULL(MAX(history_seq), 0) + 1, 'CLAIM_HISTORY_TARGET_TYPE.CLAIM', NULL, OLD.status, NEW.status, @claim_reason,
           CONCAT('CLAIM_ACTOR_TYPE.', IF(fn_actor_type(NEW.updated_by) IN ('CUSTOMER', 'ADMIN'), fn_actor_type(NEW.updated_by), 'SYSTEM')), fn_actor_id(NEW.updated_by), NEW.updated_by, NEW.updated_by
      FROM claim_status_history WHERE claim_id = NEW.claim_id;
  END IF;
END$$

CREATE TRIGGER trg_t21_claim_item_bi BEFORE INSERT ON claim_item FOR EACH ROW
BEGIN
  IF NEW.claim_item_seq IS NULL OR NEW.claim_item_seq = 0 THEN
    SET NEW.claim_item_seq = (SELECT IFNULL(MAX(claim_item_seq), 0) + 1 FROM claim_item WHERE claim_id = NEW.claim_id);
  END IF;
  IF NEW.refunded_amount <> 0 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T21] 환불 완료 금액은 T22만 바꿔요';
  END IF;
END$$

CREATE TRIGGER trg_t21_claim_item_ai AFTER INSERT ON claim_item FOR EACH ROW
BEGIN
  INSERT INTO claim_status_history (claim_id, history_seq, history_target_type, claim_item_seq, before_status, after_status, change_reason, changed_by_type, changed_by_id, created_by, updated_by)
  SELECT NEW.claim_id, IFNULL(MAX(history_seq), 0) + 1, 'CLAIM_HISTORY_TARGET_TYPE.CLAIM_ITEM', NEW.claim_item_seq, NULL, NEW.status, NULL,
         CONCAT('CLAIM_ACTOR_TYPE.', IF(fn_actor_type(NEW.created_by) IN ('CUSTOMER', 'ADMIN'), fn_actor_type(NEW.created_by), 'SYSTEM')), fn_actor_id(NEW.created_by), NEW.created_by, NEW.created_by
    FROM claim_status_history WHERE claim_id = NEW.claim_id;
END$$

CREATE TRIGGER trg_t21_claim_item_bu BEFORE UPDATE ON claim_item FOR EACH ROW
BEGIN
  DECLARE v_picked DATETIME(3);
  IF NOT (NEW.refunded_amount <=> OLD.refunded_amount) AND IFNULL(@trg_t22_allow, 0) <> 1 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T21] 환불 완료 금액은 T22만 바꿔요';
  END IF;
  IF NOT (NEW.order_id <=> OLD.order_id AND NEW.order_item_seq <=> OLD.order_item_seq AND NEW.refundable_amount <=> OLD.refundable_amount) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T21] 클레임 상품의 주문 상품·환불 대상 금액은 바꿀 수 없어요';
  END IF;
  IF NOT (NEW.status <=> OLD.status) THEN
    IF NOT (
         (OLD.status = 'CLAIM_ITEM_STATUS.RECEIVED'              AND NEW.status IN ('CLAIM_ITEM_STATUS.CUSTOMER_CONFIRM_WAIT', 'CLAIM_ITEM_STATUS.PICKUP_WAIT', 'CLAIM_ITEM_STATUS.ARRIVED', 'CLAIM_ITEM_STATUS.INSPECTING', 'CLAIM_ITEM_STATUS.APPROVED', 'CLAIM_ITEM_STATUS.REJECTED', 'CLAIM_ITEM_STATUS.WITHDRAWN'))
      OR (OLD.status = 'CLAIM_ITEM_STATUS.CUSTOMER_CONFIRM_WAIT' AND NEW.status IN ('CLAIM_ITEM_STATUS.PICKUP_WAIT', 'CLAIM_ITEM_STATUS.APPROVED', 'CLAIM_ITEM_STATUS.WITHDRAWN'))
      OR (OLD.status = 'CLAIM_ITEM_STATUS.PICKUP_WAIT'           AND NEW.status IN ('CLAIM_ITEM_STATUS.ARRIVED', 'CLAIM_ITEM_STATUS.NOT_ARRIVED', 'CLAIM_ITEM_STATUS.WITHDRAWN', 'CLAIM_ITEM_STATUS.APPROVED'))
      OR (OLD.status = 'CLAIM_ITEM_STATUS.NOT_ARRIVED'           AND NEW.status IN ('CLAIM_ITEM_STATUS.ARRIVED', 'CLAIM_ITEM_STATUS.WITHDRAWN'))
      OR (OLD.status = 'CLAIM_ITEM_STATUS.ARRIVED'               AND NEW.status IN ('CLAIM_ITEM_STATUS.INSPECTING', 'CLAIM_ITEM_STATUS.APPROVED', 'CLAIM_ITEM_STATUS.REJECTED'))
      OR (OLD.status = 'CLAIM_ITEM_STATUS.INSPECTING'            AND NEW.status IN ('CLAIM_ITEM_STATUS.APPROVED', 'CLAIM_ITEM_STATUS.REJECTED'))
      OR (OLD.status = 'CLAIM_ITEM_STATUS.APPROVED'              AND NEW.status IN ('CLAIM_ITEM_STATUS.REFUNDED', 'CLAIM_ITEM_STATUS.EXCHANGE_SHIPPED'))
      OR (OLD.status = 'CLAIM_ITEM_STATUS.REJECTED'              AND NEW.status IN ('CLAIM_ITEM_STATUS.SENT_BACK', 'CLAIM_ITEM_STATUS.APPROVED'))
      OR (OLD.status = 'CLAIM_ITEM_STATUS.EXCHANGE_SHIPPED'      AND NEW.status = 'CLAIM_ITEM_STATUS.EXCHANGED')) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T21] 허용되지 않은 클레임 상품 상태 변경이에요 (RF-41)';
    END IF;
    IF OLD.status = 'CLAIM_ITEM_STATUS.REJECTED' AND NEW.status = 'CLAIM_ITEM_STATUS.APPROVED' AND @claim_reason IS NULL THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T21] 거절 → 승인은 판정 변경 사유(@claim_reason)와 함께만 해요 (RF-35)';
    END IF;
    IF NEW.status = 'CLAIM_ITEM_STATUS.WITHDRAWN' AND fn_actor_type(NEW.updated_by) = 'CUSTOMER' THEN
      SELECT picked_up_at INTO v_picked FROM return_shipment WHERE return_shipment_id = NEW.return_shipment_id;
      IF v_picked IS NOT NULL THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T21] 회수 집하 뒤에는 고객이 철회할 수 없어요 (RF-17)';
      END IF;
    END IF;
  END IF;
  IF NOT (NEW.confirmed_reason_id <=> OLD.confirmed_reason_id) AND OLD.confirmed_reason_id IS NOT NULL AND @claim_reason IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T21] 확정 사유를 바꾸려면 판정 변경 사유(@claim_reason)가 필요해요 (RF-35)';
  END IF;
END$$

CREATE TRIGGER trg_t21_claim_item_au AFTER UPDATE ON claim_item FOR EACH ROW
BEGIN
  DECLARE v_by VARCHAR(50) DEFAULT NEW.updated_by;
  DECLARE v_actor VARCHAR(71) DEFAULT CONCAT('CLAIM_ACTOR_TYPE.', IF(fn_actor_type(NEW.updated_by) IN ('CUSTOMER', 'ADMIN'), fn_actor_type(NEW.updated_by), 'SYSTEM'));
  DECLARE v_type VARCHAR(71);
  IF (NOT (NEW.confirmed_reason_id <=> OLD.confirmed_reason_id) AND OLD.confirmed_reason_id IS NOT NULL)
     OR (OLD.status = 'CLAIM_ITEM_STATUS.REJECTED' AND NEW.status = 'CLAIM_ITEM_STATUS.APPROVED') THEN
    INSERT INTO claim_status_history (claim_id, history_seq, history_target_type, claim_item_seq, before_status, after_status, before_reason_id, after_reason_id, change_reason, changed_by_type, changed_by_id, created_by, updated_by)
    SELECT NEW.claim_id, IFNULL(MAX(history_seq), 0) + 1, 'CLAIM_HISTORY_TARGET_TYPE.JUDGMENT_CHANGE', NEW.claim_item_seq, OLD.judgment_type, NEW.judgment_type,
           IFNULL(OLD.confirmed_reason_id, NEW.confirmed_reason_id), IFNULL(NEW.confirmed_reason_id, OLD.confirmed_reason_id), @claim_reason, v_actor, fn_actor_id(v_by), v_by, v_by
      FROM claim_status_history WHERE claim_id = NEW.claim_id;
  END IF;
  IF NOT (NEW.status <=> OLD.status) THEN
    INSERT INTO claim_status_history (claim_id, history_seq, history_target_type, claim_item_seq, before_status, after_status, change_reason, changed_by_type, changed_by_id, created_by, updated_by)
    SELECT NEW.claim_id, IFNULL(MAX(history_seq), 0) + 1, 'CLAIM_HISTORY_TARGET_TYPE.CLAIM_ITEM', NEW.claim_item_seq, OLD.status, NEW.status, @claim_reason, v_actor, fn_actor_id(v_by), v_by, v_by
      FROM claim_status_history WHERE claim_id = NEW.claim_id;
    -- 끝나면 주문 상품 결과 연쇄
    SELECT claim_type INTO v_type FROM claim WHERE claim_id = NEW.claim_id;
    IF NEW.status = 'CLAIM_ITEM_STATUS.REFUNDED' AND NEW.item_action_type = 'CLAIM_ITEM_ACTION_TYPE.CANCEL' THEN
      SET @item_reason_type = IF(v_type = 'CLAIM_TYPE.SOLD_OUT', 'SOLD_OUT_CANCEL', 'CLAIM_CANCEL');
      SET @item_reason = IFNULL(@claim_reason, (SELECT request_detail FROM claim WHERE claim_id = NEW.claim_id));
      UPDATE order_item SET status = 'ORDER_ITEM_STATUS.CANCELED', updated_by = v_by
       WHERE order_id = NEW.order_id AND order_item_seq = NEW.order_item_seq AND status IN ('ORDER_ITEM_STATUS.PAID', 'ORDER_ITEM_STATUS.PREPARING');
    ELSEIF NEW.status = 'CLAIM_ITEM_STATUS.REFUNDED' AND NEW.item_action_type = 'CLAIM_ITEM_ACTION_TYPE.RETURN' THEN
      SET @item_reason_type = CASE v_type WHEN 'CLAIM_TYPE.DELIVERY_ACCIDENT' THEN 'LOST_REFUND' WHEN 'CLAIM_TYPE.BOUNCE_REFUND' THEN 'BOUNCE_REFUND' ELSE 'RETURN_DONE' END;
      UPDATE order_item SET status = 'ORDER_ITEM_STATUS.RETURNED', updated_by = v_by
       WHERE order_id = NEW.order_id AND order_item_seq = NEW.order_item_seq
         AND status IN ('ORDER_ITEM_STATUS.SHIPPED', 'ORDER_ITEM_STATUS.DELIVERED', 'ORDER_ITEM_STATUS.EXCHANGED');
    ELSEIF NEW.status = 'CLAIM_ITEM_STATUS.EXCHANGED' THEN
      SET @item_reason_type = 'EXCHANGE_DONE';
      UPDATE order_item SET status = 'ORDER_ITEM_STATUS.EXCHANGED', updated_by = v_by
       WHERE order_id = NEW.order_id AND order_item_seq = NEW.order_item_seq AND status = 'ORDER_ITEM_STATUS.DELIVERED';
    END IF;
    SET @item_reason_type = NULL, @item_reason = NULL;
  END IF;
  SET @claim_reason = NULL;
END$$

-- =====================================================================
-- 환불 T22: 환불 항목 → 환불 총액·클레임 상품 환불 완료 금액
--   결제 취소가 생긴 환불의 항목은 수정 금지(RF-88), 주문 상품별 "상품 금액" 합 ≤ 실결제(RF-118)
--   지연배상금 환불은 지연배상금 항목만, 클레임 환불에는 지연배상금 항목 없음(RF-65)
-- =====================================================================
DROP PROCEDURE IF EXISTS sp_t22_check$$
CREATE PROCEDURE sp_t22_check(IN p_refund_id BIGINT UNSIGNED)
  COMMENT 'T22 내부용: 결제 취소가 생긴 환불이면 거부'
BEGIN
  IF EXISTS (SELECT 1 FROM payment_cancel WHERE refund_id = p_refund_id) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T22] 결제 취소가 시작된 환불의 항목은 바꿀 수 없어요 (RF-88)';
  END IF;
END$$

DROP PROCEDURE IF EXISTS sp_t22_sync$$
CREATE PROCEDURE sp_t22_sync(IN p_refund_id BIGINT UNSIGNED, IN p_claim_id BIGINT UNSIGNED, IN p_claim_item_seq INT UNSIGNED, IN p_by VARCHAR(50))
  COMMENT 'T22 내부용: 환불 총액·클레임 상품 환불 완료 금액 다시 계산'
BEGIN
  DECLARE v_oid BIGINT UNSIGNED; DECLARE v_seq INT UNSIGNED; DECLARE v_sum BIGINT; DECLARE v_pay BIGINT;
  UPDATE refund SET refund_total_amount = (SELECT IFNULL(SUM(item_amount), 0) FROM refund_item WHERE refund_id = p_refund_id), updated_by = p_by
   WHERE refund_id = p_refund_id;
  IF p_claim_id IS NOT NULL THEN
    SET @trg_t22_allow = 1;
    UPDATE claim_item ci
       SET ci.refunded_amount = (SELECT IFNULL(SUM(ri.item_amount), 0) FROM refund_item ri JOIN refund r ON r.refund_id = ri.refund_id
                                  WHERE ri.claim_id = ci.claim_id AND ri.claim_item_seq = ci.claim_item_seq
                                    AND ri.refund_item_type = 'REFUND_ITEM_TYPE.PRODUCT' AND r.status <> 'REFUND_STATUS.CANCELED'),
           ci.updated_by = p_by
     WHERE ci.claim_id = p_claim_id AND ci.claim_item_seq = p_claim_item_seq;
    SET @trg_t22_allow = NULL;
    SELECT order_id, order_item_seq INTO v_oid, v_seq FROM claim_item WHERE claim_id = p_claim_id AND claim_item_seq = p_claim_item_seq;
    SELECT IFNULL(SUM(ri.item_amount), 0) INTO v_sum FROM refund_item ri
      JOIN claim_item ci ON ci.claim_id = ri.claim_id AND ci.claim_item_seq = ri.claim_item_seq
      JOIN refund r ON r.refund_id = ri.refund_id
     WHERE ci.order_id = v_oid AND ci.order_item_seq = v_seq AND ri.refund_item_type = 'REFUND_ITEM_TYPE.PRODUCT' AND r.status <> 'REFUND_STATUS.CANCELED';
    SELECT payment_amount INTO v_pay FROM order_item WHERE order_id = v_oid AND order_item_seq = v_seq;
    IF v_sum > v_pay THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T22] 이 주문 상품의 상품 금액 환불 합이 실결제 금액을 넘어요 (RF-118)';
    END IF;
  END IF;
END$$

CREATE TRIGGER trg_t22_refund_item_bi BEFORE INSERT ON refund_item FOR EACH ROW
BEGIN
  DECLARE v_type VARCHAR(71);
  CALL sp_t22_check(NEW.refund_id);
  SELECT refund_type INTO v_type FROM refund WHERE refund_id = NEW.refund_id;
  IF (v_type = 'REFUND_TYPE.DELAY_COMPENSATION') <> (NEW.refund_item_type = 'REFUND_ITEM_TYPE.DELAY_COMPENSATION') THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T22] 지연배상금은 지연배상금 환불에만, 그 환불에는 지연배상금 항목만 넣어요 (RF-65)';
  END IF;
  IF NEW.refund_item_seq IS NULL OR NEW.refund_item_seq = 0 THEN
    SET NEW.refund_item_seq = (SELECT IFNULL(MAX(refund_item_seq), 0) + 1 FROM refund_item WHERE refund_id = NEW.refund_id);
  END IF;
END$$

CREATE TRIGGER trg_t22_refund_item_ai AFTER INSERT ON refund_item FOR EACH ROW
BEGIN
  CALL sp_t22_sync(NEW.refund_id, NEW.claim_id, NEW.claim_item_seq, NEW.created_by);
END$$

CREATE TRIGGER trg_t22_refund_item_bu BEFORE UPDATE ON refund_item FOR EACH ROW
BEGIN
  CALL sp_t22_check(OLD.refund_id);
END$$

CREATE TRIGGER trg_t22_refund_item_au AFTER UPDATE ON refund_item FOR EACH ROW
BEGIN
  CALL sp_t22_sync(NEW.refund_id, NEW.claim_id, NEW.claim_item_seq, NEW.updated_by);
END$$

CREATE TRIGGER trg_t22_refund_item_bd BEFORE DELETE ON refund_item FOR EACH ROW
BEGIN
  CALL sp_t22_check(OLD.refund_id);
END$$

CREATE TRIGGER trg_t22_refund_item_ad AFTER DELETE ON refund_item FOR EACH ROW
BEGIN
  CALL sp_t22_sync(OLD.refund_id, OLD.claim_id, OLD.claim_item_seq, OLD.updated_by);
END$$

-- =====================================================================
-- 환불 T23: 환불 상태 흐름 + 상태 변경 일시 + 완료 관문 (RF-74, RF-75)
--   완료 = 총액 0원, 또는 완료된 결제 취소(이 환불ID) 합 = 총액, 또는 지연배상금 송금 4칸이 참
-- =====================================================================
CREATE TRIGGER trg_t23_refund_bi BEFORE INSERT ON refund FOR EACH ROW
BEGIN
  SET NEW.status_changed_at = NOW(3);
  IF NEW.status <> 'REFUND_STATUS.CALCULATING' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T23] 환불은 계산 중으로 시작해요';
  END IF;
END$$

CREATE TRIGGER trg_t23_refund_bu BEFORE UPDATE ON refund FOR EACH ROW
BEGIN
  DECLARE v_done BIGINT;
  IF NOT (NEW.status <=> OLD.status) THEN
    IF NOT (
         (OLD.status = 'REFUND_STATUS.CALCULATING'     AND NEW.status IN ('REFUND_STATUS.ACCOUNT_WAIT', 'REFUND_STATUS.EXECUTE_WAIT', 'REFUND_STATUS.COMPLETED', 'REFUND_STATUS.CANCELED'))
      OR (OLD.status = 'REFUND_STATUS.ACCOUNT_WAIT'    AND NEW.status IN ('REFUND_STATUS.EXECUTE_WAIT', 'REFUND_STATUS.CANCELED'))
      OR (OLD.status = 'REFUND_STATUS.EXECUTE_WAIT'    AND NEW.status IN ('REFUND_STATUS.EXECUTING', 'REFUND_STATUS.COMPLETED', 'REFUND_STATUS.CANCELED'))
      OR (OLD.status = 'REFUND_STATUS.EXECUTING'       AND NEW.status IN ('REFUND_STATUS.COMPLETED', 'REFUND_STATUS.PARTIAL_FAILED', 'REFUND_STATUS.FAILED'))
      OR (OLD.status = 'REFUND_STATUS.PARTIAL_FAILED'  AND NEW.status IN ('REFUND_STATUS.EXECUTING', 'REFUND_STATUS.COMPLETED'))
      OR (OLD.status = 'REFUND_STATUS.FAILED'          AND NEW.status IN ('REFUND_STATUS.EXECUTING', 'REFUND_STATUS.CANCELED'))) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T23] 허용되지 않은 환불 상태 변경이에요 (RF-74)';
    END IF;
    IF NEW.status = 'REFUND_STATUS.COMPLETED' THEN
      SELECT IFNULL(SUM(cancel_amount), 0) INTO v_done FROM payment_cancel WHERE refund_id = NEW.refund_id AND status = 'CANCEL_STATUS.DONE';
      IF NOT (NEW.refund_total_amount = 0
              OR v_done = NEW.refund_total_amount
              OR (NEW.refund_type = 'REFUND_TYPE.DELAY_COMPENSATION' AND NEW.transferred_at IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T23] 완료된 결제 취소 합이 환불 총액과 같아야 완료할 수 있어요 (RF-75)';
      END IF;
      IF NEW.completed_at IS NULL THEN SET NEW.completed_at = IFNULL(NEW.transferred_at, NOW(3)); END IF;
    END IF;
    SET NEW.status_changed_at = NOW(3);
  END IF;
END$$

-- =====================================================================
-- 에이전트 T24: 위임 단계 ≤ 클라이언트 허용 단계, 상태 흐름, 변경 이력 자동 기록
--   클라이언트 허용 단계를 낮추면 위에 있는 위임을 낮추거나(단계 변경) 조회만이면 철회(허용 단계 축소)
--   클라이언트 정지 → 위임 일시 정지, 해지 → 위임 철회
--   앱이 넣어 주는 값: @grant_reason(변경 사유)
-- =====================================================================
DROP FUNCTION IF EXISTS fn_agent_level$$
CREATE FUNCTION fn_agent_level(p_code VARCHAR(71)) RETURNS INT
  READS SQL DATA
  COMMENT '에이전트 단계 코드 → 단계 순서(공통 코드 설정 값)'
BEGIN
  RETURN (SELECT CAST(setting_value AS SIGNED) FROM common_code WHERE code_id = p_code);
END$$

CREATE TRIGGER trg_t24_member_agent_grant_bi BEFORE INSERT ON member_agent_grant FOR EACH ROW
BEGIN
  DECLARE v_allowed VARCHAR(71); DECLARE v_cstatus VARCHAR(71);
  SELECT allowed_level_type, status INTO v_allowed, v_cstatus FROM agent_client WHERE agent_client_id = NEW.agent_client_id;
  IF v_cstatus <> 'AGENT_CLIENT_STATUS.APPROVED' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T24] 승인된 에이전트에만 위임할 수 있어요';
  END IF;
  IF fn_agent_level(NEW.grant_level_type) > fn_agent_level(v_allowed) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T24] 위임 단계가 에이전트 허용 단계보다 높아요 (AG-32)';
  END IF;
  IF NEW.status <> 'AGENT_GRANT_STATUS.ACTIVE' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T24] 위임은 사용 상태로 시작해요';
  END IF;
END$$

CREATE TRIGGER trg_t24_member_agent_grant_ai AFTER INSERT ON member_agent_grant FOR EACH ROW
BEGIN
  INSERT INTO member_agent_grant_history (agent_grant_id, history_seq, change_type, before_level_type, after_level_type, before_expires_at, after_expires_at, consent_text_snapshot, change_reason, changed_by_type, changed_by_id, created_by, updated_by)
  VALUES (NEW.agent_grant_id, 1, 'AGENT_GRANT_CHANGE_TYPE.CONSENT', NULL, NEW.grant_level_type, NULL, NEW.expires_at, NEW.consent_text_snapshot, @grant_reason,
          fn_actor3(NEW.created_by), fn_actor_id(NEW.created_by), NEW.created_by, NEW.created_by);
END$$

CREATE TRIGGER trg_t24_member_agent_grant_bu BEFORE UPDATE ON member_agent_grant FOR EACH ROW
BEGIN
  DECLARE v_allowed VARCHAR(71);
  IF NOT (NEW.member_id <=> OLD.member_id AND NEW.agent_client_id <=> OLD.agent_client_id) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T24] 위임의 회원·에이전트는 바꿀 수 없어요';
  END IF;
  IF NOT (NEW.grant_level_type <=> OLD.grant_level_type) THEN
    SELECT allowed_level_type INTO v_allowed FROM agent_client WHERE agent_client_id = NEW.agent_client_id;
    IF fn_agent_level(NEW.grant_level_type) > fn_agent_level(v_allowed) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T24] 위임 단계가 에이전트 허용 단계보다 높아요 (AG-32)';
    END IF;
    IF fn_agent_level(NEW.grant_level_type) > fn_agent_level(OLD.grant_level_type)
       AND (NEW.level_consented_at <=> OLD.level_consented_at OR NEW.consent_text_snapshot <=> OLD.consent_text_snapshot) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T24] 위임 단계를 올리려면 회원 재동의(동의 일시·문구)가 필요해요 (AG-68)';
    END IF;
  END IF;
  IF NOT (NEW.status <=> OLD.status) THEN
    IF NOT (
         (OLD.status = 'AGENT_GRANT_STATUS.ACTIVE' AND NEW.status IN ('AGENT_GRANT_STATUS.PAUSED', 'AGENT_GRANT_STATUS.EXPIRED', 'AGENT_GRANT_STATUS.REVOKED'))
      OR (OLD.status = 'AGENT_GRANT_STATUS.PAUSED' AND NEW.status IN ('AGENT_GRANT_STATUS.ACTIVE', 'AGENT_GRANT_STATUS.EXPIRED', 'AGENT_GRANT_STATUS.REVOKED'))) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T24] 허용되지 않은 위임 상태 변경이에요 (AG-27)';
    END IF;
    IF NEW.status IN ('AGENT_GRANT_STATUS.PAUSED', 'AGENT_GRANT_STATUS.REVOKED', 'AGENT_GRANT_STATUS.EXPIRED') THEN
      SET NEW.tokens_invalid_before_at = NOW(3);
    END IF;
  END IF;
END$$

CREATE TRIGGER trg_t24_member_agent_grant_au AFTER UPDATE ON member_agent_grant FOR EACH ROW
BEGIN
  DECLARE v_by VARCHAR(50) DEFAULT NEW.updated_by;
  DECLARE v_change VARCHAR(30) DEFAULT NULL;
  IF NOT (NEW.status <=> OLD.status) THEN
    SET v_change = CASE NEW.status WHEN 'AGENT_GRANT_STATUS.PAUSED' THEN 'PAUSE' WHEN 'AGENT_GRANT_STATUS.ACTIVE' THEN 'RESUME'
                                   WHEN 'AGENT_GRANT_STATUS.REVOKED' THEN 'REVOKE' ELSE 'EXPIRE' END;
    INSERT INTO member_agent_grant_history (agent_grant_id, history_seq, change_type, before_level_type, after_level_type, before_expires_at, after_expires_at, consent_text_snapshot, change_reason, changed_by_type, changed_by_id, created_by, updated_by)
    SELECT NEW.agent_grant_id, IFNULL(MAX(history_seq), 0) + 1, CONCAT('AGENT_GRANT_CHANGE_TYPE.', v_change), NULL, NULL, NULL, NULL, NULL, @grant_reason, fn_actor3(v_by), fn_actor_id(v_by), v_by, v_by
      FROM member_agent_grant_history WHERE agent_grant_id = NEW.agent_grant_id;
  END IF;
  IF NOT (NEW.grant_level_type <=> OLD.grant_level_type) THEN
    INSERT INTO member_agent_grant_history (agent_grant_id, history_seq, change_type, before_level_type, after_level_type, before_expires_at, after_expires_at, consent_text_snapshot, change_reason, changed_by_type, changed_by_id, created_by, updated_by)
    SELECT NEW.agent_grant_id, IFNULL(MAX(history_seq), 0) + 1, 'AGENT_GRANT_CHANGE_TYPE.LEVEL_CHANGE', OLD.grant_level_type, NEW.grant_level_type, NULL, NULL,
           IF(NEW.consent_text_snapshot <=> OLD.consent_text_snapshot, NULL, NEW.consent_text_snapshot), @grant_reason, fn_actor3(v_by), fn_actor_id(v_by), v_by, v_by
      FROM member_agent_grant_history WHERE agent_grant_id = NEW.agent_grant_id;
  END IF;
  IF NOT (NEW.expires_at <=> OLD.expires_at) THEN
    INSERT INTO member_agent_grant_history (agent_grant_id, history_seq, change_type, before_level_type, after_level_type, before_expires_at, after_expires_at, consent_text_snapshot, change_reason, changed_by_type, changed_by_id, created_by, updated_by)
    SELECT NEW.agent_grant_id, IFNULL(MAX(history_seq), 0) + 1, 'AGENT_GRANT_CHANGE_TYPE.EXTEND', NULL, NULL, OLD.expires_at, NEW.expires_at, NULL, @grant_reason, fn_actor3(v_by), fn_actor_id(v_by), v_by, v_by
      FROM member_agent_grant_history WHERE agent_grant_id = NEW.agent_grant_id;
  END IF;
END$$

CREATE TRIGGER trg_t24_agent_client_au AFTER UPDATE ON agent_client FOR EACH ROW
BEGIN
  DECLARE v_by VARCHAR(50) DEFAULT NEW.updated_by;
  IF NOT (NEW.allowed_level_type <=> OLD.allowed_level_type) AND fn_agent_level(NEW.allowed_level_type) < fn_agent_level(OLD.allowed_level_type) THEN
    SET @grant_reason = '허용 단계 축소';
    IF fn_agent_level(NEW.allowed_level_type) < fn_agent_level('AGENT_LEVEL.VIEW_CART') THEN
      UPDATE member_agent_grant SET status = 'AGENT_GRANT_STATUS.REVOKED', revoked_at = NOW(3), revoke_type = 'AGENT_REVOKE_TYPE.LEVEL_REDUCED', updated_by = v_by
       WHERE agent_client_id = NEW.agent_client_id AND status IN ('AGENT_GRANT_STATUS.ACTIVE', 'AGENT_GRANT_STATUS.PAUSED');
    ELSE
      UPDATE member_agent_grant SET grant_level_type = NEW.allowed_level_type, updated_by = v_by
       WHERE agent_client_id = NEW.agent_client_id AND status IN ('AGENT_GRANT_STATUS.ACTIVE', 'AGENT_GRANT_STATUS.PAUSED')
         AND fn_agent_level(grant_level_type) > fn_agent_level(NEW.allowed_level_type);
    END IF;
    SET @grant_reason = NULL;
  END IF;
  IF NOT (NEW.status <=> OLD.status) THEN
    SET @grant_reason = CONCAT('에이전트 상태 변경: ', NEW.status);
    IF NEW.status = 'AGENT_CLIENT_STATUS.SUSPENDED' THEN
      UPDATE member_agent_grant SET status = 'AGENT_GRANT_STATUS.PAUSED', updated_by = v_by
       WHERE agent_client_id = NEW.agent_client_id AND status = 'AGENT_GRANT_STATUS.ACTIVE';
    ELSEIF NEW.status = 'AGENT_CLIENT_STATUS.TERMINATED' THEN
      UPDATE member_agent_grant SET status = 'AGENT_GRANT_STATUS.REVOKED', revoked_at = NOW(3), revoke_type = 'AGENT_REVOKE_TYPE.AGENT_TERMINATED', updated_by = v_by
       WHERE agent_client_id = NEW.agent_client_id AND status IN ('AGENT_GRANT_STATUS.ACTIVE', 'AGENT_GRANT_STATUS.PAUSED');
    ELSEIF NEW.status = 'AGENT_CLIENT_STATUS.APPROVED' AND OLD.status = 'AGENT_CLIENT_STATUS.SUSPENDED' THEN
      UPDATE member_agent_grant g JOIN member m ON m.member_id = g.member_id
         SET g.status = 'AGENT_GRANT_STATUS.ACTIVE', g.updated_by = v_by
       WHERE g.agent_client_id = NEW.agent_client_id AND g.status = 'AGENT_GRANT_STATUS.PAUSED'
         AND m.status = 'MEMBER_STATUS.ACTIVE' AND g.expires_at > NOW(3);
    END IF;
    SET @grant_reason = NULL;
  END IF;
END$$

-- =====================================================================
-- 관리자 T26: 관리자 역할ID는 그 시각 최고 관리자가, 본인이 아닐 때만 바꿀 수 있어요 (AD-35)
--   앱이 넣어 주는 값: @admin_id(지금 처리하는 관리자ID). 최고 관리자가 아직 없으면(처음 설치) 허용
-- =====================================================================
DROP PROCEDURE IF EXISTS sp_t26_check$$
CREATE PROCEDURE sp_t26_check(IN p_target_admin_id BIGINT UNSIGNED)
  COMMENT 'T26 내부용: 역할 변경 권한 확인'
BEGIN
  DECLARE v_supers INT; DECLARE v_ok INT;
  SELECT COUNT(*) INTO v_supers FROM admin a JOIN admin_role r ON r.role_id = a.role_id
   WHERE a.status = 'ADMIN_STATUS.ACTIVE' AND r.is_super_admin = 1 AND r.status = 'USE_STATUS.ACTIVE';
  IF v_supers > 0 THEN
    SELECT COUNT(*) INTO v_ok FROM admin a JOIN admin_role r ON r.role_id = a.role_id
     WHERE a.admin_id = @admin_id AND a.status = 'ADMIN_STATUS.ACTIVE' AND r.is_super_admin = 1 AND r.status = 'USE_STATUS.ACTIVE';
    IF v_ok = 0 OR @admin_id <=> p_target_admin_id THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T26] 역할은 다른 최고 관리자만 바꿀 수 있어요 (AD-35)';
    END IF;
  END IF;
END$$

CREATE TRIGGER trg_t26_admin_bi BEFORE INSERT ON admin FOR EACH ROW
BEGIN
  IF NEW.role_id IS NOT NULL THEN CALL sp_t26_check(NULL); END IF;
END$$

CREATE TRIGGER trg_t26_admin_bu BEFORE UPDATE ON admin FOR EACH ROW
BEGIN
  IF NOT (NEW.role_id <=> OLD.role_id) AND NEW.role_id IS NOT NULL THEN CALL sp_t26_check(OLD.admin_id); END IF;
END$$

-- =====================================================================
-- 혜택 T20 보강 (V37, 2026-12-17): 할인 행사 고정·상태 흐름·상품당 확정 행사 1개. 아래는 V37과 같은 글자예요
-- =====================================================================

-- 이 행사(기간)와 겹치는 다른 확정 행사가 이 상품에 있으면 1
DROP FUNCTION IF EXISTS fn_t20_promotion_overlap$$
CREATE FUNCTION fn_t20_promotion_overlap(p_promotion_id BIGINT UNSIGNED, p_product_id BIGINT UNSIGNED, p_start DATETIME(3), p_end DATETIME(3))
  RETURNS INT READS SQL DATA
  COMMENT 'T20 내부용: 같은 상품·겹치는 기간의 다른 확정 할인 행사가 있나'
BEGIN
  RETURN EXISTS (SELECT 1 FROM promotion_product x JOIN promotion o ON o.promotion_id = x.promotion_id
                  WHERE x.product_id = p_product_id AND x.promotion_id <> p_promotion_id
                    AND x.status = 'PROMOTION_PRODUCT_STATUS.APPLIED' AND o.status = 'PROMOTION_STATUS.CONFIRMED'
                    AND o.start_at < p_end AND p_start < o.end_at);
END$$

CREATE TRIGGER trg_t20_promotion_bu BEFORE UPDATE ON promotion FOR EACH ROW
BEGIN
  IF NOT (NEW.status <=> OLD.status) AND NOT (
       (OLD.status = 'PROMOTION_STATUS.DRAFT' AND NEW.status IN ('PROMOTION_STATUS.PENDING_APPROVAL', 'PROMOTION_STATUS.CONFIRMED', 'PROMOTION_STATUS.CANCELED'))
    OR (OLD.status = 'PROMOTION_STATUS.PENDING_APPROVAL' AND NEW.status IN ('PROMOTION_STATUS.DRAFT', 'PROMOTION_STATUS.CONFIRMED', 'PROMOTION_STATUS.CANCELED'))
    OR (OLD.status = 'PROMOTION_STATUS.CONFIRMED' AND NEW.status IN ('PROMOTION_STATUS.EARLY_ENDED', 'PROMOTION_STATUS.CANCELED'))) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T20] 허용되지 않은 할인 행사 상태 변경이에요';
  END IF;
  IF OLD.status IN ('PROMOTION_STATUS.CONFIRMED', 'PROMOTION_STATUS.EARLY_ENDED', 'PROMOTION_STATUS.CANCELED') AND NOT (
       NEW.promotion_code <=> OLD.promotion_code AND NEW.promotion_name <=> OLD.promotion_name
       AND NEW.target_customer_type <=> OLD.target_customer_type AND NEW.discount_type <=> OLD.discount_type
       AND NEW.discount_value <=> OLD.discount_value AND NEW.start_at <=> OLD.start_at AND NEW.display_text <=> OLD.display_text
       AND NEW.approved_by_id <=> OLD.approved_by_id AND NEW.approved_at <=> OLD.approved_at) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T20] 확정한 할인 행사의 조건은 고칠 수 없어요';
  END IF;
  IF OLD.status <> 'PROMOTION_STATUS.DRAFT' AND OLD.status <> 'PROMOTION_STATUS.PENDING_APPROVAL' AND NEW.end_at > OLD.end_at THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T20] 확정한 할인 행사의 끝 시각은 앞당기기만 돼요';
  END IF;
  IF NEW.status = 'PROMOTION_STATUS.CONFIRMED' AND OLD.status <> 'PROMOTION_STATUS.CONFIRMED' AND EXISTS (
       SELECT 1 FROM promotion_product x
        WHERE x.promotion_id = NEW.promotion_id AND x.status = 'PROMOTION_PRODUCT_STATUS.APPLIED'
          AND fn_t20_promotion_overlap(NEW.promotion_id, x.product_id, NEW.start_at, NEW.end_at)) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T20] 같은 기간에 이미 확정된 할인 행사가 걸린 상품이 있어요';
  END IF;
END$$

CREATE TRIGGER trg_t20_promotion_product_bi BEFORE INSERT ON promotion_product FOR EACH ROW
BEGIN
  DECLARE v_status VARCHAR(71);
  DECLARE v_start DATETIME(3);
  DECLARE v_end DATETIME(3);
  SELECT status, start_at, end_at INTO v_status, v_start, v_end FROM promotion WHERE promotion_id = NEW.promotion_id;
  IF v_status IN ('PROMOTION_STATUS.EARLY_ENDED', 'PROMOTION_STATUS.CANCELED') THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T20] 끝난 할인 행사에는 상품을 더할 수 없어요';
  END IF;
  IF v_status = 'PROMOTION_STATUS.CONFIRMED' AND NEW.status = 'PROMOTION_PRODUCT_STATUS.APPLIED'
     AND fn_t20_promotion_overlap(NEW.promotion_id, NEW.product_id, v_start, v_end) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T20] 같은 기간에 이미 확정된 할인 행사가 걸린 상품이 있어요';
  END IF;
END$$

CREATE TRIGGER trg_t20_promotion_product_bu BEFORE UPDATE ON promotion_product FOR EACH ROW
BEGIN
  IF NOT (NEW.promotion_id <=> OLD.promotion_id AND NEW.product_id <=> OLD.product_id) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T20] 할인 행사 대상의 행사·상품은 바꿀 수 없어요';
  END IF;
  IF (SELECT status FROM promotion WHERE promotion_id = OLD.promotion_id) NOT IN ('PROMOTION_STATUS.DRAFT', 'PROMOTION_STATUS.PENDING_APPROVAL')
     AND NOT (NEW.status <=> OLD.status) AND NOT (OLD.status = 'PROMOTION_PRODUCT_STATUS.APPLIED' AND NEW.status = 'PROMOTION_PRODUCT_STATUS.EXCLUDED') THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T20] 확정한 할인 행사의 대상은 제외만 할 수 있어요';
  END IF;
END$$

CREATE TRIGGER trg_t20_promotion_product_bd BEFORE DELETE ON promotion_product FOR EACH ROW
BEGIN
  IF (SELECT status FROM promotion WHERE promotion_id = OLD.promotion_id) NOT IN ('PROMOTION_STATUS.DRAFT', 'PROMOTION_STATUS.PENDING_APPROVAL') THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T20] 확정한 할인 행사의 대상은 지우지 않고 제외해요';
  END IF;
END$$
