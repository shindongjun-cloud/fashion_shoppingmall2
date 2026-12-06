-- =====================================================================
-- 공통 도우미 함수
--   생성자·수정자 칸(created_by, updated_by)은 '구분:ID' 모양으로 넣어요.
--   예) 'CUSTOMER:5', 'ADMIN:12', 'SYSTEM:ORDER_EXPIRE', 'AGENT:3'
--   트리거가 이력을 쓸 때 이 값에서 처리자 구분과 처리자ID를 꺼내요.
-- =====================================================================
DROP FUNCTION IF EXISTS fn_actor_type$$
CREATE FUNCTION fn_actor_type(p_by VARCHAR(50)) RETURNS VARCHAR(20)
  DETERMINISTIC NO SQL
  COMMENT '생성자·수정자 값에서 구분(CUSTOMER, ADMIN, SYSTEM, AGENT)을 꺼냄. 모르는 값은 SYSTEM'
BEGIN
  DECLARE v VARCHAR(20) DEFAULT UPPER(SUBSTRING_INDEX(IFNULL(p_by, 'SYSTEM'), ':', 1));
  RETURN IF(v IN ('CUSTOMER', 'ADMIN', 'SYSTEM', 'AGENT'), v, 'SYSTEM');
END$$

DROP FUNCTION IF EXISTS fn_actor_id$$
CREATE FUNCTION fn_actor_id(p_by VARCHAR(50)) RETURNS BIGINT UNSIGNED
  DETERMINISTIC NO SQL
  COMMENT '고객·관리자면 숫자 ID, 그 밖에는 NULL'
BEGIN
  DECLARE t VARCHAR(20) DEFAULT fn_actor_type(p_by);
  DECLARE s VARCHAR(50) DEFAULT SUBSTRING_INDEX(IFNULL(p_by, ''), ':', -1);
  RETURN IF(t IN ('CUSTOMER', 'ADMIN') AND s REGEXP '^[0-9]+$', CAST(s AS UNSIGNED), NULL);
END$$

DROP FUNCTION IF EXISTS fn_actor3$$
CREATE FUNCTION fn_actor3(p_by VARCHAR(50)) RETURNS VARCHAR(71)
  DETERMINISTIC NO SQL
  COMMENT '처리자 구분이 고객·관리자·시스템 3가지인 이력 칸용 코드값(에이전트는 시스템으로)'
BEGIN
  DECLARE t VARCHAR(20) DEFAULT fn_actor_type(p_by);
  RETURN CONCAT('ACTOR_TYPE.', IF(t IN ('CUSTOMER', 'ADMIN'), t, 'SYSTEM'));
END$$

DROP FUNCTION IF EXISTS fn_end_of_day$$
CREATE FUNCTION fn_end_of_day(p DATETIME(3)) RETURNS DATETIME(3)
  DETERMINISTIC NO SQL
  COMMENT '그날 23:59:59'
BEGIN
  RETURN TIMESTAMP(DATE(p), '23:59:59');
END$$

-- =====================================================================
-- 고객 C-04: 회원 상태는 "상태 이력"을 넣어야만 바뀌어요
--   ① 이력 BEFORE INSERT: 순번 자동, 회원의 지금 상태 = 이력의 변경 전인지 확인
--   ② 이력 AFTER INSERT: 회원 상태를 바꿈(이때만 회원 상태 수정 허용)
--   ③ 회원 BEFORE UPDATE: 이력 없이 상태를 바꾸면 거부
--   ④ 회원 AFTER UPDATE: 에이전트 위임 연쇄(정지 → 일시 정지, 정상 복귀 → 재개, 탈퇴 → 철회)
-- =====================================================================
CREATE TRIGGER trg_c04_member_status_history_bi BEFORE INSERT ON member_status_history FOR EACH ROW
BEGIN
  DECLARE v_now VARCHAR(71);
  DECLARE v_cnt INT;
  SELECT status INTO v_now FROM member WHERE member_id = NEW.member_id FOR UPDATE;
  SELECT COUNT(*) INTO v_cnt FROM member_status_history WHERE member_id = NEW.member_id;
  IF NEW.before_status IS NULL THEN
    IF v_cnt > 0 OR v_now <> 'MEMBER_STATUS.ACTIVE' OR NEW.after_status <> 'MEMBER_STATUS.ACTIVE' THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[C-04] 첫 이력은 가입(변경 전 없음 → 정상)만 가능해요';
    END IF;
  ELSEIF NEW.before_status <> v_now THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[C-04] 이력의 변경 전 상태가 회원의 지금 상태와 달라요';
  END IF;
  IF NEW.status_history_seq IS NULL OR NEW.status_history_seq = 0 THEN
    SET NEW.status_history_seq = v_cnt + 1;
  END IF;
END$$

CREATE TRIGGER trg_c04_member_status_history_ai AFTER INSERT ON member_status_history FOR EACH ROW
BEGIN
  IF NEW.before_status IS NOT NULL THEN
    SET @trg_c04_allow = 1;
    UPDATE member SET status = NEW.after_status, updated_by = NEW.created_by WHERE member_id = NEW.member_id;
    SET @trg_c04_allow = NULL;
  END IF;
END$$

CREATE TRIGGER trg_c04_member_bu BEFORE UPDATE ON member FOR EACH ROW
BEGIN
  IF NOT (NEW.status <=> OLD.status) AND IFNULL(@trg_c04_allow, 0) <> 1 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[C-04] 회원 상태는 회원 상태 이력을 넣어서 바꿔요';
  END IF;
END$$

CREATE TRIGGER trg_c04_member_au AFTER UPDATE ON member FOR EACH ROW
BEGIN
  IF NOT (NEW.status <=> OLD.status) THEN
    SET @grant_reason = CONCAT('회원 상태 변경: ', OLD.status, ' → ', NEW.status);
    IF NEW.status = 'MEMBER_STATUS.SUSPENDED' THEN
      UPDATE member_agent_grant SET status = 'AGENT_GRANT_STATUS.PAUSED', updated_by = NEW.updated_by
       WHERE member_id = NEW.member_id AND status = 'AGENT_GRANT_STATUS.ACTIVE';
    ELSEIF NEW.status = 'MEMBER_STATUS.ACTIVE' THEN
      UPDATE member_agent_grant g JOIN agent_client c ON c.agent_client_id = g.agent_client_id
         SET g.status = 'AGENT_GRANT_STATUS.ACTIVE', g.updated_by = NEW.updated_by
       WHERE g.member_id = NEW.member_id AND g.status = 'AGENT_GRANT_STATUS.PAUSED'
         AND c.status = 'AGENT_CLIENT_STATUS.APPROVED' AND g.expires_at > NOW(3);
    ELSEIF NEW.status = 'MEMBER_STATUS.WITHDRAWN' THEN
      UPDATE member_agent_grant SET status = 'AGENT_GRANT_STATUS.REVOKED', revoked_at = NOW(3),
             revoke_type = 'AGENT_REVOKE_TYPE.MEMBER_WITHDRAW', updated_by = NEW.updated_by
       WHERE member_id = NEW.member_id AND status IN ('AGENT_GRANT_STATUS.ACTIVE', 'AGENT_GRANT_STATUS.PAUSED');
    END IF;
    SET @grant_reason = NULL;
  END IF;
END$$

-- 고객 C-08: 비회원을 회원이 가져가면(연결 회원ID) 그 값은 다시 바꿀 수 없어요
CREATE TRIGGER trg_c08_guest_bu BEFORE UPDATE ON guest FOR EACH ROW
BEGIN
  IF OLD.claimed_member_id IS NOT NULL AND NOT (NEW.claimed_member_id <=> OLD.claimed_member_id AND NEW.claimed_at <=> OLD.claimed_at) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[C-08] 이미 회원에 연결된 비회원은 연결을 바꿀 수 없어요';
  END IF;
END$$

-- 고객 C-28: 회원의 마지막 로그인 수단은 지울 수 없어요(탈퇴한 회원은 허용, K2)
CREATE TRIGGER trg_c28_login_method_bd BEFORE DELETE ON login_method FOR EACH ROW
BEGIN
  DECLARE v_status VARCHAR(71);
  DECLARE v_cnt INT;
  SELECT status INTO v_status FROM member WHERE member_id = OLD.member_id FOR UPDATE;
  SELECT COUNT(*) INTO v_cnt FROM login_method WHERE member_id = OLD.member_id;
  IF v_cnt <= 1 AND v_status <> 'MEMBER_STATUS.WITHDRAWN' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[C-28] 마지막 로그인 수단은 연결 해제할 수 없어요';
  END IF;
END$$

-- 고객 C-48: 탈퇴 흐름 (신청) → 보류·유예, 보류 → 유예, 유예 → 완료, 보류·유예 → 철회
CREATE TRIGGER trg_c48_member_withdrawal_bi BEFORE INSERT ON member_withdrawal FOR EACH ROW
BEGIN
  IF NEW.status NOT IN ('WITHDRAWAL_STATUS.HOLD', 'WITHDRAWAL_STATUS.GRACE') THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[C-48] 탈퇴는 보류 또는 유예로만 시작해요';
  END IF;
END$$

CREATE TRIGGER trg_c48_member_withdrawal_bu BEFORE UPDATE ON member_withdrawal FOR EACH ROW
BEGIN
  IF NOT (NEW.status <=> OLD.status) AND NOT (
       (OLD.status = 'WITHDRAWAL_STATUS.HOLD'  AND NEW.status IN ('WITHDRAWAL_STATUS.GRACE', 'WITHDRAWAL_STATUS.CANCELED'))
    OR (OLD.status = 'WITHDRAWAL_STATUS.GRACE' AND NEW.status IN ('WITHDRAWAL_STATUS.DONE', 'WITHDRAWAL_STATUS.CANCELED'))) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[C-48] 허용되지 않은 탈퇴 상태 변경이에요';
  END IF;
END$$

-- 고객 C-60: 확정된 약관은 본문·제목·버전·시행 시작을 고칠 수 없고 지울 수 없어요
CREATE TRIGGER trg_c60_terms_bu BEFORE UPDATE ON terms FOR EACH ROW
BEGIN
  IF OLD.status = 'TERMS_STATUS.FINAL' AND NOT (
       NEW.status <=> OLD.status AND NEW.terms_content <=> OLD.terms_content AND NEW.terms_title <=> OLD.terms_title
       AND NEW.terms_version <=> OLD.terms_version AND NEW.terms_type <=> OLD.terms_type
       AND NEW.start_at <=> OLD.start_at AND NEW.is_required <=> OLD.is_required) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[C-60] 확정된 약관은 고칠 수 없어요. 새 버전을 만들어요';
  END IF;
END$$

CREATE TRIGGER trg_c60_terms_bd BEFORE DELETE ON terms FOR EACH ROW
BEGIN
  IF OLD.status = 'TERMS_STATUS.FINAL' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[C-60] 확정된 약관은 지울 수 없어요';
  END IF;
END$$

-- =====================================================================
-- 상품 P-65: 확정된 가격은 정가·시작 일시를 고칠 수 없고, 취소는 시작 전에만, 행 삭제 금지
-- =====================================================================
CREATE TRIGGER trg_p65_product_price_bu BEFORE UPDATE ON product_price FOR EACH ROW
BEGIN
  IF OLD.status = 'PRICE_STATUS.CANCELED' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[P-65] 취소된 가격은 고칠 수 없어요';
  END IF;
  IF OLD.status = 'PRICE_STATUS.CONFIRMED' THEN
    IF NOT (NEW.list_price <=> OLD.list_price AND NEW.start_at <=> OLD.start_at AND NEW.product_id <=> OLD.product_id
            AND NEW.price_confirmed_by_id <=> OLD.price_confirmed_by_id) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[P-65] 확정된 가격의 정가·시작 일시는 고칠 수 없어요';
    END IF;
    IF NEW.status = 'PRICE_STATUS.DRAFT' OR (NEW.status = 'PRICE_STATUS.CANCELED' AND OLD.start_at <= NOW(3)) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[P-65] 확정 가격은 시작 전에만 취소할 수 있어요';
    END IF;
  END IF;
END$$

CREATE TRIGGER trg_p65_product_price_bd BEFORE DELETE ON product_price FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[P-65] 상품 가격 행은 지울 수 없어요(정가 근거)';
END$$

-- =====================================================================
-- 주문 T1: 주문 상태(돈) 흐름 + 이력 + 연쇄(주문 상품·재고 예약·쿠폰)
--   앱이 넣어 주는 값: @order_reason_type(사유 코드값 끝부분, 예 'PAYMENT_APPROVED'), @order_reason(상세)
-- 주문 T2: 결제 완료 관문(금액 합계·쿠폰·포인트·배송지·정가 근거·완료된 결제)
-- =====================================================================
CREATE TRIGGER trg_t1_orders_ai AFTER INSERT ON orders FOR EACH ROW
BEGIN
  INSERT INTO order_status_history (order_id, status_history_seq, before_status, after_status, change_reason_type, change_reason, changed_by_type, changed_by_id, created_by, updated_by)
  VALUES (NEW.order_id, 1, NULL, NEW.status, 'ORDER_STATUS_REASON_TYPE.CREATED', NULL, fn_actor3(NEW.created_by), fn_actor_id(NEW.created_by), NEW.created_by, NEW.created_by);
END$$

CREATE TRIGGER trg_t1_orders_bu BEFORE UPDATE ON orders FOR EACH ROW
BEGIN
  DECLARE v_live INT DEFAULT 0;
  IF NOT (NEW.status <=> OLD.status) AND NOT (
       (OLD.status = 'ORDER_STATUS.PENDING' AND NEW.status IN ('ORDER_STATUS.PAID', 'ORDER_STATUS.CANCELED', 'ORDER_STATUS.EXPIRED'))
    OR (OLD.status = 'ORDER_STATUS.EXPIRED' AND NEW.status = 'ORDER_STATUS.PAID')) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T1] 허용되지 않은 주문 상태 변경이에요';
  END IF;
  IF NOT (NEW.customer_id <=> OLD.customer_id AND NEW.orderer_type <=> OLD.orderer_type AND NEW.order_no <=> OLD.order_no) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T1] 주문의 고객·주문번호는 바꿀 수 없어요';
  END IF;
  IF (NEW.status IN ('ORDER_STATUS.CANCELED', 'ORDER_STATUS.EXPIRED') AND NOT (NEW.status <=> OLD.status))
     OR NOT (NEW.final_payment_amount <=> OLD.final_payment_amount AND NEW.items_total_amount <=> OLD.items_total_amount
             AND NEW.coupon_discount_amount <=> OLD.coupon_discount_amount AND NEW.point_used_amount <=> OLD.point_used_amount) THEN
    SELECT COUNT(*) INTO v_live FROM payment
     WHERE order_id = OLD.order_id AND status IN ('PAYMENT_STATUS.IN_PROGRESS', 'PAYMENT_STATUS.UNKNOWN');
    IF v_live > 0 THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T1] 진행 중·확인 필요 결제가 있어서 취소·만료·금액 변경을 할 수 없어요 (O-128)';
    END IF;
  END IF;
  IF NOT (NEW.status <=> OLD.status) AND @order_reason_type IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T1] @order_reason_type(주문 상태 변경 사유)을 먼저 넣어 주세요';
  END IF;
END$$

CREATE TRIGGER trg_t2_orders_paid_gate BEFORE UPDATE ON orders FOR EACH ROW FOLLOWS trg_t1_orders_bu
BEGIN
  DECLARE v_n INT;
  DECLARE v_sum_sale BIGINT; DECLARE v_sum_coupon BIGINT; DECLARE v_sum_point BIGINT;
  DECLARE v_coupon_use BIGINT; DECLARE v_ledger_cnt INT; DECLARE v_ledger_sum BIGINT; DECLARE v_alloc BIGINT;
  IF NEW.status = 'ORDER_STATUS.PAID' AND NOT (OLD.status <=> 'ORDER_STATUS.PAID') THEN
    SELECT COUNT(*) INTO v_n FROM payment
     WHERE order_id = NEW.order_id AND status = 'PAYMENT_STATUS.DONE' AND request_amount = NEW.final_payment_amount;
    IF v_n = 0 THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T2] 같은 금액의 완료된 결제가 없어요';
    END IF;
    SELECT IFNULL(SUM(sale_price), 0), IFNULL(SUM(coupon_allocated_amount), 0), IFNULL(SUM(point_allocated_amount), 0)
      INTO v_sum_sale, v_sum_coupon, v_sum_point FROM order_item WHERE order_id = NEW.order_id;
    IF v_sum_sale <> NEW.items_total_amount OR v_sum_coupon <> NEW.coupon_discount_amount OR v_sum_point <> NEW.point_used_amount THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T2] 주문 상품 합계가 주문 금액과 달라요 (O-22)';
    END IF;
    SELECT COUNT(*) INTO v_n FROM order_shipping_address WHERE order_id = NEW.order_id AND is_current = 1;
    IF v_n = 0 THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T2] 현재 배송지가 없어요 (O-25)';
    END IF;
    SELECT IFNULL(SUM(discount_amount), 0) INTO v_coupon_use FROM order_coupon_use
     WHERE order_id = NEW.order_id AND status IN ('COUPON_USE_STATUS.RESERVED', 'COUPON_USE_STATUS.USED')
       AND coupon_kind_type = 'COUPON_KIND_TYPE.ORDER';
    IF v_coupon_use <> NEW.coupon_discount_amount THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T2] 쿠폰 사용 금액이 주문 쿠폰 할인과 달라요 (O-163)';
    END IF;
    SELECT IFNULL(SUM(discount_amount), 0) INTO v_coupon_use FROM order_coupon_use
     WHERE order_id = NEW.order_id AND status IN ('COUPON_USE_STATUS.RESERVED', 'COUPON_USE_STATUS.USED')
       AND coupon_kind_type = 'COUPON_KIND_TYPE.SHIPPING';
    IF v_coupon_use <> NEW.shipping_discount_amount THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T2] 배송비 쿠폰 사용 금액이 배송비 할인과 달라요 (O-163)';
    END IF;
    IF NEW.point_used_amount > 0 THEN
      SELECT COUNT(*), IFNULL(-SUM(change_point), 0) INTO v_ledger_cnt, v_ledger_sum FROM point_ledger
       WHERE order_id = NEW.order_id AND tx_type = 'POINT_TX_TYPE.USE';
      SELECT IFNULL(SUM(a.allocated_amount), 0) INTO v_alloc FROM point_usage_allocation a
        JOIN point_ledger l ON l.point_ledger_id = a.point_ledger_id
       WHERE l.order_id = NEW.order_id AND l.tx_type = 'POINT_TX_TYPE.USE';
      IF v_ledger_cnt <> 1 OR v_ledger_sum <> NEW.point_used_amount OR v_alloc <> NEW.point_used_amount THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T2] 포인트 사용 원장 1건·배분 합이 포인트 사용 금액과 달라요 (O-22)';
      END IF;
    END IF;
    SELECT COUNT(*) INTO v_n FROM order_item oi
     WHERE oi.order_id = NEW.order_id
       AND NOT (oi.price_start_at <=> (SELECT MAX(p.start_at) FROM product_price p
                                        WHERE p.product_id = oi.product_id AND p.status = 'PRICE_STATUS.CONFIRMED' AND p.start_at <= NEW.created_at));
    IF v_n > 0 THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T2] 정가 근거가 주문 시각의 확정 가격이 아니에요 (O-23)';
    END IF;
  END IF;
END$$

CREATE TRIGGER trg_t1_orders_au AFTER UPDATE ON orders FOR EACH ROW
BEGIN
  DECLARE v_by VARCHAR(50) DEFAULT NEW.updated_by;
  IF NOT (NEW.status <=> OLD.status) THEN
    INSERT INTO order_status_history (order_id, status_history_seq, before_status, after_status, change_reason_type, change_reason, changed_by_type, changed_by_id, created_by, updated_by)
    SELECT NEW.order_id, IFNULL(MAX(status_history_seq), 0) + 1, OLD.status, NEW.status,
           CONCAT('ORDER_STATUS_REASON_TYPE.', @order_reason_type), @order_reason, fn_actor3(v_by), fn_actor_id(v_by), v_by, v_by
      FROM order_status_history WHERE order_id = NEW.order_id;

    IF NEW.status = 'ORDER_STATUS.PAID' THEN
      SET @item_reason_type = 'PAID';
      UPDATE order_item SET status = 'ORDER_ITEM_STATUS.PAID', updated_by = v_by
       WHERE order_id = NEW.order_id AND status IN ('ORDER_ITEM_STATUS.AWAITING_PAYMENT', 'ORDER_ITEM_STATUS.CANCELED');
      SET @item_reason_type = NULL;
      UPDATE stock_reservation SET expires_at = NULL, updated_by = v_by
       WHERE order_id = NEW.order_id AND status = 'RESERVATION_STATUS.RESERVED';
      UPDATE order_coupon_use SET status = 'COUPON_USE_STATUS.USED', updated_by = v_by
       WHERE order_id = NEW.order_id AND status = 'COUPON_USE_STATUS.RESERVED';
    ELSEIF NEW.status IN ('ORDER_STATUS.CANCELED', 'ORDER_STATUS.EXPIRED') THEN
      SET @item_reason_type = 'UNPAID_CANCEL';
      UPDATE order_item SET status = 'ORDER_ITEM_STATUS.CANCELED', updated_by = v_by
       WHERE order_id = NEW.order_id AND status = 'ORDER_ITEM_STATUS.AWAITING_PAYMENT';
      SET @item_reason_type = NULL;
      UPDATE stock_reservation
         SET status = IF(NEW.status = 'ORDER_STATUS.EXPIRED', 'RESERVATION_STATUS.EXPIRED', 'RESERVATION_STATUS.RELEASED'),
             release_reason_type = IF(NEW.status = 'ORDER_STATUS.EXPIRED', 'RESERVATION_RELEASE_REASON_TYPE.PAYMENT_EXPIRED', 'RESERVATION_RELEASE_REASON_TYPE.ORDER_CANCELED'),
             updated_by = v_by
       WHERE order_id = NEW.order_id AND status = 'RESERVATION_STATUS.RESERVED';
      UPDATE order_coupon_use SET status = 'COUPON_USE_STATUS.RESTORED', restored_at = NOW(3),
             restore_reason_type = 'COUPON_RESTORE_REASON_TYPE.PAYMENT_FAILED', updated_by = v_by
       WHERE order_id = NEW.order_id AND status = 'COUPON_USE_STATUS.RESERVED';
    END IF;
  ELSEIF NEW.status = 'ORDER_STATUS.PENDING' AND NOT (NEW.payment_expires_at <=> OLD.payment_expires_at) THEN
    -- 결제를 시작해 만료가 늘어나면 재고 예약 만료도 따라가요 (PM-25)
    UPDATE stock_reservation SET expires_at = NEW.payment_expires_at, updated_by = v_by
     WHERE order_id = NEW.order_id AND status = 'RESERVATION_STATUS.RESERVED' AND reservation_purpose_type = 'RESERVATION_PURPOSE_TYPE.ORDER';
  END IF;
  SET @order_reason_type = NULL, @order_reason = NULL;
END$$

-- =====================================================================
-- 주문 T3: 주문 상품 상태(물건) 흐름 + 이력 + 적립 연쇄(O-164, O-167)
--   앱이 넣어 주는 값: @item_reason_type(예 'CUSTOMER_CONFIRM'), @item_reason(상세)
-- =====================================================================
CREATE TRIGGER trg_t3_order_item_ai AFTER INSERT ON order_item FOR EACH ROW
BEGIN
  INSERT INTO order_item_status_history (order_id, order_item_seq, status_history_seq, before_status, after_status, change_reason_type, change_reason, changed_by_type, changed_by_id, created_by, updated_by)
  VALUES (NEW.order_id, NEW.order_item_seq, 1, NULL, NEW.status, 'ORDER_ITEM_STATUS_REASON_TYPE.CREATED', NULL,
          fn_actor3(NEW.created_by), fn_actor_id(NEW.created_by), NEW.created_by, NEW.created_by);
END$$

CREATE TRIGGER trg_t3_order_item_bu BEFORE UPDATE ON order_item FOR EACH ROW
BEGIN
  IF NOT (NEW.sku_id <=> OLD.sku_id AND NEW.product_id <=> OLD.product_id AND NEW.price_start_at <=> OLD.price_start_at
          AND NEW.list_price <=> OLD.list_price AND NEW.sale_price <=> OLD.sale_price AND NEW.payment_amount <=> OLD.payment_amount
          AND NEW.coupon_allocated_amount <=> OLD.coupon_allocated_amount AND NEW.point_allocated_amount <=> OLD.point_allocated_amount
          AND NEW.is_returnable <=> OLD.is_returnable AND NEW.product_name <=> OLD.product_name AND NEW.sku_code <=> OLD.sku_code) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T3] 주문 상품의 SKU·금액·스냅샷은 바꿀 수 없어요 (O-41)';
  END IF;
  IF NOT (NEW.status <=> OLD.status) THEN
    IF NOT (
         (OLD.status = 'ORDER_ITEM_STATUS.AWAITING_PAYMENT' AND NEW.status IN ('ORDER_ITEM_STATUS.PAID', 'ORDER_ITEM_STATUS.CANCELED'))
      OR (OLD.status = 'ORDER_ITEM_STATUS.PAID'      AND NEW.status IN ('ORDER_ITEM_STATUS.PREPARING', 'ORDER_ITEM_STATUS.CANCELED'))
      OR (OLD.status = 'ORDER_ITEM_STATUS.PREPARING' AND NEW.status IN ('ORDER_ITEM_STATUS.SHIPPED', 'ORDER_ITEM_STATUS.PAID', 'ORDER_ITEM_STATUS.CANCELED'))
      OR (OLD.status = 'ORDER_ITEM_STATUS.SHIPPED'   AND NEW.status IN ('ORDER_ITEM_STATUS.DELIVERED', 'ORDER_ITEM_STATUS.RETURNED'))
      OR (OLD.status = 'ORDER_ITEM_STATUS.DELIVERED' AND NEW.status IN ('ORDER_ITEM_STATUS.CONFIRMED', 'ORDER_ITEM_STATUS.RETURNED', 'ORDER_ITEM_STATUS.EXCHANGED'))
      OR (OLD.status = 'ORDER_ITEM_STATUS.EXCHANGED' AND NEW.status IN ('ORDER_ITEM_STATUS.CONFIRMED', 'ORDER_ITEM_STATUS.RETURNED'))
      OR (OLD.status = 'ORDER_ITEM_STATUS.CANCELED'  AND NEW.status = 'ORDER_ITEM_STATUS.PAID' AND @item_reason_type = 'PAID')) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T3] 허용되지 않은 주문 상품 상태 변경이에요 (O-42)';
    END IF;
    IF @item_reason_type IS NULL THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T3] @item_reason_type(주문 상품 상태 변경 사유)을 먼저 넣어 주세요';
    END IF;
  END IF;
END$$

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
