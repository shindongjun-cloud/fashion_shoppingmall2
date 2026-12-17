-- =====================================================================
-- 91_triggers.sql : 축소 설계 트리거 28개 (MySQL 8.4)
--   고객 5 (C-04, C-08, C-28, C-48, C-60) · 상품 1 (P-65)
--   주문 T1~T3 · 결제 T6~T8 · 배송 T10~T12 · 재고 T14~T17 · 혜택 T18~T20
--   환불 T21~T23 · 에이전트 T24 · 관리자 T25(감사 로그), T26(역할 변경)
-- 트리거 하나(예: T1)가 MySQL 트리거 여러 개(삽입 전·수정 후 등)로 나뉘어 있어요. 이름 = trg_<번호>_<테이블>_<시점>
-- 만드는 법: node sql/gen/build-triggers.js (손으로 쓴 부분은 sql/gen/triggers/*.sql)
-- 실행 순서: 00 → 01~11 → 90_foreign_keys → 이 파일 → data
-- =====================================================================
SET NAMES utf8mb4;
DELIMITER $$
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

-- =====================================================================
-- 재고 T14: 원장 → 잔고. 앱은 잔고 숫자를 직접 쓰지 않아요
--   원장을 넣으면 잔고 줄을 잠그고 변동 후 실재고를 채운 뒤 잔고에 더해요. 원장은 고치거나 지우지 않아요
-- =====================================================================
CREATE TRIGGER trg_t14_stock_ledger_bi BEFORE INSERT ON stock_ledger FOR EACH ROW
BEGIN
  DECLARE v_on_hand INT;
  INSERT IGNORE INTO stock_balance (sku_id, stock_location_id, grade_type, created_by, updated_by)
  VALUES (NEW.sku_id, NEW.stock_location_id, NEW.grade_type, NEW.created_by, NEW.created_by);
  SELECT on_hand_quantity INTO v_on_hand FROM stock_balance
   WHERE sku_id = NEW.sku_id AND stock_location_id = NEW.stock_location_id AND grade_type = NEW.grade_type FOR UPDATE;
  SET NEW.balance_after_quantity = v_on_hand + NEW.change_quantity;
END$$

CREATE TRIGGER trg_t14_stock_ledger_ai AFTER INSERT ON stock_ledger FOR EACH ROW
BEGIN
  UPDATE stock_balance
     SET on_hand_quantity = NEW.balance_after_quantity, last_ledger_id = NEW.stock_ledger_id,
         last_changed_at = NEW.occurred_at, updated_by = NEW.created_by
   WHERE sku_id = NEW.sku_id AND stock_location_id = NEW.stock_location_id AND grade_type = NEW.grade_type;
END$$

CREATE TRIGGER trg_t14_stock_ledger_bu BEFORE UPDATE ON stock_ledger FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T14] 재고 원장은 고칠 수 없어요. 조정으로 바로잡아요';
END$$

CREATE TRIGGER trg_t14_stock_ledger_bd BEFORE DELETE ON stock_ledger FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T14] 재고 원장은 지울 수 없어요';
END$$

CREATE TRIGGER trg_t14_stock_balance_bu BEFORE UPDATE ON stock_balance FOR EACH ROW
BEGIN
  IF NOT (NEW.sku_id <=> OLD.sku_id AND NEW.stock_location_id <=> OLD.stock_location_id AND NEW.grade_type <=> OLD.grade_type) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T14] 잔고 줄의 SKU·위치·등급은 바꿀 수 없어요';
  END IF;
END$$

-- =====================================================================
-- 재고 T15: 재고 예약 → 잔고 예약 수량
--   마지막 1개 동시 결제: 잔고 줄을 잠그고 "판매 가능(실재고 − 예약 − 안전 재고) ≥ 1"을 확인 (IV-161)
--   잔고 CHECK(예약 ≤ 실재고)가 두 번째 방어선이에요 (IV-12)
-- =====================================================================
CREATE TRIGGER trg_t15_stock_reservation_bi BEFORE INSERT ON stock_reservation FOR EACH ROW
BEGIN
  DECLARE v_on_hand INT DEFAULT 0; DECLARE v_reserved INT DEFAULT 0; DECLARE v_safety INT DEFAULT 0;
  DECLARE v_sellable TINYINT DEFAULT 0; DECLARE v_order_status VARCHAR(71);
  IF NEW.status <> 'RESERVATION_STATUS.RESERVED' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T15] 예약은 예약 중으로만 넣어요';
  END IF;
  SELECT is_sellable INTO v_sellable FROM stock_location WHERE stock_location_id = NEW.stock_location_id;
  IF v_sellable <> 1 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T15] 판매 위치의 재고만 예약할 수 있어요 (IV-13)';
  END IF;
  SELECT on_hand_quantity, reserved_quantity INTO v_on_hand, v_reserved FROM stock_balance
   WHERE sku_id = NEW.sku_id AND stock_location_id = NEW.stock_location_id AND grade_type = NEW.grade_type FOR UPDATE;
  IF NEW.reservation_purpose_type = 'RESERVATION_PURPOSE_TYPE.ORDER' THEN
    SELECT status INTO v_order_status FROM orders WHERE order_id = NEW.order_id;
    IF v_order_status <> 'ORDER_STATUS.PENDING' THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T15] 주문 예약은 결제 대기 주문에만 넣어요';
    END IF;
    SELECT IFNULL(MAX(CAST(setting_value AS SIGNED)), 0) INTO v_safety FROM common_code WHERE code_id = 'INVENTORY_SETTING.SAFETY_STOCK';
  END IF;
  IF IFNULL(v_on_hand, 0) - IFNULL(v_reserved, 0) - v_safety < 1 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T15] 재고가 부족해요 (IV-161)';
  END IF;
  SET NEW.status_changed_at = NOW(3);
END$$

CREATE TRIGGER trg_t15_stock_reservation_ai AFTER INSERT ON stock_reservation FOR EACH ROW
BEGIN
  UPDATE stock_balance SET reserved_quantity = reserved_quantity + 1, updated_by = NEW.created_by
   WHERE sku_id = NEW.sku_id AND stock_location_id = NEW.stock_location_id AND grade_type = NEW.grade_type;
END$$

CREATE TRIGGER trg_t15_stock_reservation_bu BEFORE UPDATE ON stock_reservation FOR EACH ROW
BEGIN
  IF NOT (NEW.sku_id <=> OLD.sku_id AND NEW.stock_location_id <=> OLD.stock_location_id AND NEW.grade_type <=> OLD.grade_type
          AND NEW.order_id <=> OLD.order_id AND NEW.order_item_seq <=> OLD.order_item_seq) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T15] 예약의 SKU·위치·주문 상품은 바꿀 수 없어요';
  END IF;
  IF NOT (NEW.status <=> OLD.status) THEN
    IF OLD.status <> 'RESERVATION_STATUS.RESERVED' THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T15] 예약 중인 예약만 확정·해제·만료할 수 있어요 (IV-39)';
    END IF;
    SET NEW.status_changed_at = NOW(3);
    IF NEW.status <> 'RESERVATION_STATUS.CONFIRMED' THEN SET NEW.expires_at = NULL; END IF;
  END IF;
END$$

CREATE TRIGGER trg_t15_stock_reservation_au AFTER UPDATE ON stock_reservation FOR EACH ROW
BEGIN
  IF NOT (NEW.status <=> OLD.status) THEN
    UPDATE stock_balance SET reserved_quantity = reserved_quantity - 1, updated_by = NEW.updated_by
     WHERE sku_id = NEW.sku_id AND stock_location_id = NEW.stock_location_id AND grade_type = NEW.grade_type;
  END IF;
END$$

-- =====================================================================
-- 재고 T16: 입고 확정 — 확정 뒤 수정 금지, 원장(앱이 넣음) = 입고 품목 수량인지 확인,
--           발주 품목 입고 누계·상태와 발주 상태를 자동으로 맞춰요 (IV-68, IV-162)
-- =====================================================================
CREATE TRIGGER trg_t16_receipt_bu BEFORE UPDATE ON receipt FOR EACH ROW
BEGIN
  DECLARE v_bad INT;
  IF OLD.status IN ('RECEIPT_STATUS.CONFIRMED', 'RECEIPT_STATUS.CANCELED') THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T16] 확정·취소된 입고는 고칠 수 없어요';
  END IF;
  IF NEW.status = 'RECEIPT_STATUS.CONFIRMED' THEN
    SELECT COUNT(*) INTO v_bad FROM receipt_item ri
     WHERE ri.receipt_id = NEW.receipt_id
       AND (ri.normal_quantity <> IFNULL((SELECT SUM(l.change_quantity) FROM stock_ledger l WHERE l.receipt_id = ri.receipt_id AND l.receipt_item_seq = ri.receipt_item_seq AND l.grade_type = 'STOCK_GRADE.NORMAL'), 0)
         OR ri.defect_quantity <> IFNULL((SELECT SUM(l.change_quantity) FROM stock_ledger l WHERE l.receipt_id = ri.receipt_id AND l.receipt_item_seq = ri.receipt_item_seq AND l.grade_type = 'STOCK_GRADE.DEFECT'), 0));
    IF v_bad > 0 THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T16] 입고 원장(정상·불량)이 입고 품목 수량과 달라요';
    END IF;
  END IF;
END$$

CREATE TRIGGER trg_t16_receipt_au AFTER UPDATE ON receipt FOR EACH ROW
BEGIN
  IF NEW.status = 'RECEIPT_STATUS.CONFIRMED' AND NOT (OLD.status <=> NEW.status) AND NEW.purchase_order_id IS NOT NULL THEN
    SET @trg_t16_allow = 1;
    UPDATE purchase_order_item poi
      JOIN (SELECT purchase_order_item_seq, SUM(received_quantity) q FROM receipt_item
             WHERE receipt_id = NEW.receipt_id GROUP BY purchase_order_item_seq) r
        ON r.purchase_order_item_seq = poi.purchase_order_item_seq
       SET poi.received_quantity = poi.received_quantity + r.q, poi.updated_by = NEW.updated_by
     WHERE poi.purchase_order_id = NEW.purchase_order_id;
    UPDATE purchase_order_item
       SET status = IF(received_quantity >= order_quantity, 'PURCHASE_ORDER_ITEM_STATUS.RECEIVED', 'PURCHASE_ORDER_ITEM_STATUS.PARTIAL_RECEIVED')
     WHERE purchase_order_id = NEW.purchase_order_id AND received_quantity > 0 AND status IN ('PURCHASE_ORDER_ITEM_STATUS.WAITING', 'PURCHASE_ORDER_ITEM_STATUS.PARTIAL_RECEIVED');
    SET @trg_t16_allow = NULL;
    UPDATE purchase_order po
       SET po.status = IF(NOT EXISTS (SELECT 1 FROM purchase_order_item x WHERE x.purchase_order_id = po.purchase_order_id AND x.received_quantity < x.order_quantity),
                          'PURCHASE_ORDER_STATUS.RECEIVED', 'PURCHASE_ORDER_STATUS.PARTIAL_RECEIVED'),
           po.updated_by = NEW.updated_by
     WHERE po.purchase_order_id = NEW.purchase_order_id
       AND po.status IN ('PURCHASE_ORDER_STATUS.CONFIRMED', 'PURCHASE_ORDER_STATUS.PARTIAL_RECEIVED');
  END IF;
END$$

CREATE TRIGGER trg_t16_purchase_order_item_bu BEFORE UPDATE ON purchase_order_item FOR EACH ROW
BEGIN
  IF NOT (NEW.received_quantity <=> OLD.received_quantity) AND IFNULL(@trg_t16_allow, 0) <> 1 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T16] 입고 누계는 입고 확정으로만 바뀌어요';
  END IF;
END$$

-- =====================================================================
-- 재고 T17: 출고 상태 흐름
--   출고 완료(= 배송 집하, T10이 바꿈) → 예약 확정 → 원장 출고(재고 차감) → 출고 상품 "출고됨"
--   → 일반 출고만 주문 상품 "출고 완료". 반품 반송은 원장 "반품 반송"
--   실제 출고 SKU ≠ 기준 SKU(주문 SKU 또는 교환 SKU)면 출고 완료 불가 (오배송 차단, IV-179)
--   재포장(포장 완료 → 피킹 중)은 출고 완료 전만 (IV-167)
-- =====================================================================
CREATE TRIGGER trg_t17_shipment_bu BEFORE UPDATE ON shipment FOR EACH ROW
BEGIN
  DECLARE v_bad INT;
  IF NOT (NEW.shipment_type <=> OLD.shipment_type AND NEW.order_id <=> OLD.order_id) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T17] 출고 구분·주문은 바꿀 수 없어요';
  END IF;
  IF NOT (NEW.status <=> OLD.status) THEN
    IF NOT (
         (OLD.status = 'SHIPMENT_STATUS.INSTRUCTED' AND NEW.status IN ('SHIPMENT_STATUS.PICKING', 'SHIPMENT_STATUS.CANCELED'))
      OR (OLD.status = 'SHIPMENT_STATUS.PICKING'    AND NEW.status IN ('SHIPMENT_STATUS.PACKED', 'SHIPMENT_STATUS.CANCELED'))
      OR (OLD.status = 'SHIPMENT_STATUS.PACKED'     AND NEW.status IN ('SHIPMENT_STATUS.SHIPPED', 'SHIPMENT_STATUS.PICKING', 'SHIPMENT_STATUS.CANCELED'))) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T17] 허용되지 않은 출고 상태 변경이에요';
    END IF;
    IF NEW.status = 'SHIPMENT_STATUS.PICKING' AND OLD.status = 'SHIPMENT_STATUS.PACKED' THEN
      SET NEW.packed_at = NULL, NEW.packing_photo_url = NULL;
    END IF;
    -- IV-86: 포장 완료 전 모든 출고 상품의 피킹 일시·위치 필수 (V21 추가)
    IF NEW.status = 'SHIPMENT_STATUS.PACKED' THEN
      SELECT COUNT(*) INTO v_bad FROM shipment_item si
       WHERE si.shipment_id = NEW.shipment_id AND si.status = 'SHIPMENT_ITEM_STATUS.WAITING'
         AND (si.picked_at IS NULL OR si.pick_confirm_type IS NULL);
      IF v_bad > 0 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T17] 피킹하지 않은 상품이 있어서 포장 완료할 수 없어요 (IV-86)';
      END IF;
    END IF;
    IF NEW.status = 'SHIPMENT_STATUS.SHIPPED' THEN
      SELECT COUNT(*) INTO v_bad FROM shipment_item si
        LEFT JOIN order_item oi ON oi.order_id = si.order_id AND oi.order_item_seq = si.order_item_seq
        LEFT JOIN claim_item ci ON ci.claim_id = si.claim_id AND ci.claim_item_seq = si.claim_item_seq
        LEFT JOIN return_receipt_item rr ON rr.return_receipt_id = si.return_target_receipt_id AND rr.return_receipt_item_seq = si.return_target_receipt_item_seq
       WHERE si.shipment_id = NEW.shipment_id AND si.status = 'SHIPMENT_ITEM_STATUS.WAITING'
         AND NOT (si.shipped_sku_id <=> CASE
                    WHEN NEW.shipment_type = 'DELIVERY_TYPE.RETURN_BOUNCE' THEN rr.received_sku_id
                    WHEN NEW.shipment_type = 'DELIVERY_TYPE.EXCHANGE' THEN ci.exchange_sku_id
                    ELSE oi.sku_id END);
      IF v_bad > 0 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T17] 실제 출고 SKU가 기준 SKU와 달라요(오배송 차단)';
      END IF;
      SELECT COUNT(*) INTO v_bad FROM shipment_item si
       WHERE si.shipment_id = NEW.shipment_id AND si.status = 'SHIPMENT_ITEM_STATUS.WAITING'
         AND ((NEW.shipment_type <> 'DELIVERY_TYPE.RETURN_BOUNCE' AND si.stock_reservation_id IS NULL)
           OR (NEW.shipment_type = 'DELIVERY_TYPE.EXCHANGE' AND si.claim_id IS NULL)
           OR (NEW.shipment_type = 'DELIVERY_TYPE.RETURN_BOUNCE' AND si.return_target_receipt_id IS NULL));
      IF v_bad > 0 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T17] 출고 상품의 예약·클레임·반송 대상 연결이 빠졌어요 (IV-84, IV-165, IV-179)';
      END IF;
      IF NEW.shipped_at IS NULL THEN SET NEW.shipped_at = NOW(3); END IF;
    END IF;
  END IF;
END$$

CREATE TRIGGER trg_t17_shipment_au AFTER UPDATE ON shipment FOR EACH ROW
BEGIN
  DECLARE v_by VARCHAR(50) DEFAULT NEW.updated_by;
  IF NOT (NEW.status <=> OLD.status) THEN
    IF NEW.status = 'SHIPMENT_STATUS.SHIPPED' THEN
      -- ① 예약 확정(잔고 예약 −1) → ② 원장 출고(실재고 −1). 순서가 바뀌면 "예약 ≤ 실재고"에 걸려요
      UPDATE stock_reservation r JOIN shipment_item si ON si.stock_reservation_id = r.stock_reservation_id
         SET r.status = 'RESERVATION_STATUS.CONFIRMED', r.confirmed_shipment_id = si.shipment_id,
             r.confirmed_shipment_item_seq = si.shipment_item_seq, r.updated_by = v_by
       WHERE si.shipment_id = NEW.shipment_id AND si.status = 'SHIPMENT_ITEM_STATUS.WAITING';
      INSERT INTO stock_ledger (sku_id, stock_location_id, grade_type, movement_type, change_quantity, occurred_at, shipment_id, shipment_item_seq, created_by, updated_by)
      SELECT si.shipped_sku_id, si.pick_location_id,
             IF(NEW.shipment_type = 'DELIVERY_TYPE.RETURN_BOUNCE', rr.after_grade_type, 'STOCK_GRADE.NORMAL'),
             IF(NEW.shipment_type = 'DELIVERY_TYPE.RETURN_BOUNCE', 'STOCK_MOVEMENT_TYPE.RETURN_BACK', 'STOCK_MOVEMENT_TYPE.SHIPMENT'),
             -1, NEW.shipped_at, si.shipment_id, si.shipment_item_seq, v_by, v_by
        FROM shipment_item si
        LEFT JOIN return_receipt_item rr ON rr.return_receipt_id = si.return_target_receipt_id AND rr.return_receipt_item_seq = si.return_target_receipt_item_seq
       WHERE si.shipment_id = NEW.shipment_id AND si.status = 'SHIPMENT_ITEM_STATUS.WAITING'
         AND (NEW.shipment_type <> 'DELIVERY_TYPE.RETURN_BOUNCE' OR rr.after_grade_type IS NOT NULL);
      IF NEW.shipment_type = 'DELIVERY_TYPE.RETURN_BOUNCE' THEN
        UPDATE return_receipt_item rr JOIN shipment_item si
            ON rr.return_receipt_id = si.return_target_receipt_id AND rr.return_receipt_item_seq = si.return_target_receipt_item_seq
           SET rr.status = 'RETURN_RECEIPT_ITEM_STATUS.SENT_BACK', rr.updated_by = v_by
         WHERE si.shipment_id = NEW.shipment_id AND si.status = 'SHIPMENT_ITEM_STATUS.WAITING';
      END IF;
      IF NEW.shipment_type = 'DELIVERY_TYPE.NORMAL' THEN
        SET @item_reason_type = 'SHIPPED';
        UPDATE order_item oi JOIN shipment_item si ON si.order_id = oi.order_id AND si.order_item_seq = oi.order_item_seq
           SET oi.status = 'ORDER_ITEM_STATUS.SHIPPED', oi.updated_by = v_by
         WHERE si.shipment_id = NEW.shipment_id AND si.status = 'SHIPMENT_ITEM_STATUS.WAITING' AND oi.status = 'ORDER_ITEM_STATUS.PREPARING';
        SET @item_reason_type = NULL;
      END IF;
      UPDATE shipment_item SET status = 'SHIPMENT_ITEM_STATUS.SHIPPED', updated_by = v_by
       WHERE shipment_id = NEW.shipment_id AND status = 'SHIPMENT_ITEM_STATUS.WAITING';
    ELSEIF NEW.status = 'SHIPMENT_STATUS.CANCELED' THEN
      UPDATE shipment_item SET status = 'SHIPMENT_ITEM_STATUS.CANCELED', updated_by = v_by
       WHERE shipment_id = NEW.shipment_id AND status = 'SHIPMENT_ITEM_STATUS.WAITING';
    END IF;
  END IF;
END$$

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

-- =====================================================================
-- 관리자 T25: 감사 로그 (build-triggers.js가 칸 목록으로 만들어요. 손으로 고치지 마세요)
--   고정 목록 18개 테이블이 바뀌면 반드시 1행을 남겨요(앱이 빠뜨릴 수 없음, AD-57·AD-64)
--   앱이 넣어 주는 값: @admin_id(필수, 시스템 작업은 시스템 계정), @admin_session_id, @admin_ip_masked, @audit_reason
--   수정은 바뀐 칸만, 생성·삭제는 행 전체. 암호문·해시 칸은 '***'로 가려요
-- =====================================================================
CREATE TRIGGER trg_t25_common_code_au AFTER UPDATE ON common_code FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.code_id <=> OLD.code_id) AND (NEW.code_group_id <=> OLD.code_group_id) AND (NEW.code_location_type <=> OLD.code_location_type) AND (NEW.code_value <=> OLD.code_value) AND (NEW.admin_code_name <=> OLD.admin_code_name) AND (NEW.customer_code_name <=> OLD.customer_code_name) AND (NEW.code_description <=> OLD.code_description) AND (NEW.display_order <=> OLD.display_order) AND (NEW.setting_value <=> OLD.setting_value) AND (NEW.status <=> OLD.status)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.code_id <=> OLD.code_id) THEN SET v_before = JSON_SET(v_before, '$.code_id', OLD.code_id), v_after = JSON_SET(v_after, '$.code_id', NEW.code_id); END IF;
  IF NOT (NEW.code_group_id <=> OLD.code_group_id) THEN SET v_before = JSON_SET(v_before, '$.code_group_id', OLD.code_group_id), v_after = JSON_SET(v_after, '$.code_group_id', NEW.code_group_id); END IF;
  IF NOT (NEW.code_location_type <=> OLD.code_location_type) THEN SET v_before = JSON_SET(v_before, '$.code_location_type', OLD.code_location_type), v_after = JSON_SET(v_after, '$.code_location_type', NEW.code_location_type); END IF;
  IF NOT (NEW.code_value <=> OLD.code_value) THEN SET v_before = JSON_SET(v_before, '$.code_value', OLD.code_value), v_after = JSON_SET(v_after, '$.code_value', NEW.code_value); END IF;
  IF NOT (NEW.admin_code_name <=> OLD.admin_code_name) THEN SET v_before = JSON_SET(v_before, '$.admin_code_name', OLD.admin_code_name), v_after = JSON_SET(v_after, '$.admin_code_name', NEW.admin_code_name); END IF;
  IF NOT (NEW.customer_code_name <=> OLD.customer_code_name) THEN SET v_before = JSON_SET(v_before, '$.customer_code_name', OLD.customer_code_name), v_after = JSON_SET(v_after, '$.customer_code_name', NEW.customer_code_name); END IF;
  IF NOT (NEW.code_description <=> OLD.code_description) THEN SET v_before = JSON_SET(v_before, '$.code_description', OLD.code_description), v_after = JSON_SET(v_after, '$.code_description', NEW.code_description); END IF;
  IF NOT (NEW.display_order <=> OLD.display_order) THEN SET v_before = JSON_SET(v_before, '$.display_order', OLD.display_order), v_after = JSON_SET(v_after, '$.display_order', NEW.display_order); END IF;
  IF NOT (NEW.setting_value <=> OLD.setting_value) THEN SET v_before = JSON_SET(v_before, '$.setting_value', OLD.setting_value), v_after = JSON_SET(v_after, '$.setting_value', NEW.setting_value); END IF;
  IF NOT (NEW.status <=> OLD.status) THEN SET v_before = JSON_SET(v_before, '$.status', OLD.status), v_after = JSON_SET(v_after, '$.status', NEW.status); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 공통 코드을(를) 바꿀 수 없어요';
  END IF;
  IF NOT (NEW.setting_value <=> OLD.setting_value) AND @audit_reason IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] 이 변경은 @audit_reason(변경 사유)이 필요해요 (AD-37, X-41)';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.COMMON_CODE', CONCAT_WS(', ', CONCAT('code_id=', NEW.code_id)), IF(NOT (NEW.status <=> OLD.status), 'AUDIT_ACTION_TYPE.STATUS_CHANGE', 'AUDIT_ACTION_TYPE.UPDATE'), v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_common_code_ad AFTER DELETE ON common_code FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('code_id', OLD.code_id, 'code_group_id', OLD.code_group_id, 'code_location_type', OLD.code_location_type, 'code_value', OLD.code_value, 'admin_code_name', OLD.admin_code_name, 'customer_code_name', OLD.customer_code_name, 'code_description', OLD.code_description, 'display_order', OLD.display_order, 'setting_value', OLD.setting_value, 'status', OLD.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 공통 코드을(를) 바꿀 수 없어요';
  END IF;
  IF @audit_reason IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] 이 변경은 @audit_reason(변경 사유)이 필요해요 (AD-37, X-41)';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.COMMON_CODE', CONCAT_WS(', ', CONCAT('code_id=', OLD.code_id)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_terms_ai AFTER INSERT ON terms FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_after = JSON_OBJECT('terms_id', NEW.terms_id, 'terms_type', NEW.terms_type, 'terms_version', NEW.terms_version, 'terms_title', NEW.terms_title, 'terms_content', NEW.terms_content, 'is_required', NEW.is_required, 'start_at', NEW.start_at, 'status', NEW.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 약관을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.TERMS', CONCAT_WS(', ', CONCAT('terms_id=', NEW.terms_id)), 'AUDIT_ACTION_TYPE.CREATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_terms_au AFTER UPDATE ON terms FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.terms_id <=> OLD.terms_id) AND (NEW.terms_type <=> OLD.terms_type) AND (NEW.terms_version <=> OLD.terms_version) AND (NEW.terms_title <=> OLD.terms_title) AND (NEW.terms_content <=> OLD.terms_content) AND (NEW.is_required <=> OLD.is_required) AND (NEW.start_at <=> OLD.start_at) AND (NEW.status <=> OLD.status)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.terms_id <=> OLD.terms_id) THEN SET v_before = JSON_SET(v_before, '$.terms_id', OLD.terms_id), v_after = JSON_SET(v_after, '$.terms_id', NEW.terms_id); END IF;
  IF NOT (NEW.terms_type <=> OLD.terms_type) THEN SET v_before = JSON_SET(v_before, '$.terms_type', OLD.terms_type), v_after = JSON_SET(v_after, '$.terms_type', NEW.terms_type); END IF;
  IF NOT (NEW.terms_version <=> OLD.terms_version) THEN SET v_before = JSON_SET(v_before, '$.terms_version', OLD.terms_version), v_after = JSON_SET(v_after, '$.terms_version', NEW.terms_version); END IF;
  IF NOT (NEW.terms_title <=> OLD.terms_title) THEN SET v_before = JSON_SET(v_before, '$.terms_title', OLD.terms_title), v_after = JSON_SET(v_after, '$.terms_title', NEW.terms_title); END IF;
  IF NOT (NEW.terms_content <=> OLD.terms_content) THEN SET v_before = JSON_SET(v_before, '$.terms_content', OLD.terms_content), v_after = JSON_SET(v_after, '$.terms_content', NEW.terms_content); END IF;
  IF NOT (NEW.is_required <=> OLD.is_required) THEN SET v_before = JSON_SET(v_before, '$.is_required', OLD.is_required), v_after = JSON_SET(v_after, '$.is_required', NEW.is_required); END IF;
  IF NOT (NEW.start_at <=> OLD.start_at) THEN SET v_before = JSON_SET(v_before, '$.start_at', OLD.start_at), v_after = JSON_SET(v_after, '$.start_at', NEW.start_at); END IF;
  IF NOT (NEW.status <=> OLD.status) THEN SET v_before = JSON_SET(v_before, '$.status', OLD.status), v_after = JSON_SET(v_after, '$.status', NEW.status); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 약관을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.TERMS', CONCAT_WS(', ', CONCAT('terms_id=', NEW.terms_id)), IF(NOT (NEW.status <=> OLD.status), 'AUDIT_ACTION_TYPE.STATUS_CHANGE', 'AUDIT_ACTION_TYPE.UPDATE'), v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_terms_ad AFTER DELETE ON terms FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('terms_id', OLD.terms_id, 'terms_type', OLD.terms_type, 'terms_version', OLD.terms_version, 'terms_title', OLD.terms_title, 'terms_content', OLD.terms_content, 'is_required', OLD.is_required, 'start_at', OLD.start_at, 'status', OLD.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 약관을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.TERMS', CONCAT_WS(', ', CONCAT('terms_id=', OLD.terms_id)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_category_ai AFTER INSERT ON category FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_after = JSON_OBJECT('category_id', NEW.category_id, 'parent_category_id', NEW.parent_category_id, 'category_code', NEW.category_code, 'category_name', NEW.category_name, 'display_order', NEW.display_order, 'status', NEW.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 카테고리을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.CATEGORY', CONCAT_WS(', ', CONCAT('category_id=', NEW.category_id)), 'AUDIT_ACTION_TYPE.CREATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_category_au AFTER UPDATE ON category FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.category_id <=> OLD.category_id) AND (NEW.parent_category_id <=> OLD.parent_category_id) AND (NEW.category_code <=> OLD.category_code) AND (NEW.category_name <=> OLD.category_name) AND (NEW.display_order <=> OLD.display_order) AND (NEW.status <=> OLD.status)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.category_id <=> OLD.category_id) THEN SET v_before = JSON_SET(v_before, '$.category_id', OLD.category_id), v_after = JSON_SET(v_after, '$.category_id', NEW.category_id); END IF;
  IF NOT (NEW.parent_category_id <=> OLD.parent_category_id) THEN SET v_before = JSON_SET(v_before, '$.parent_category_id', OLD.parent_category_id), v_after = JSON_SET(v_after, '$.parent_category_id', NEW.parent_category_id); END IF;
  IF NOT (NEW.category_code <=> OLD.category_code) THEN SET v_before = JSON_SET(v_before, '$.category_code', OLD.category_code), v_after = JSON_SET(v_after, '$.category_code', NEW.category_code); END IF;
  IF NOT (NEW.category_name <=> OLD.category_name) THEN SET v_before = JSON_SET(v_before, '$.category_name', OLD.category_name), v_after = JSON_SET(v_after, '$.category_name', NEW.category_name); END IF;
  IF NOT (NEW.display_order <=> OLD.display_order) THEN SET v_before = JSON_SET(v_before, '$.display_order', OLD.display_order), v_after = JSON_SET(v_after, '$.display_order', NEW.display_order); END IF;
  IF NOT (NEW.status <=> OLD.status) THEN SET v_before = JSON_SET(v_before, '$.status', OLD.status), v_after = JSON_SET(v_after, '$.status', NEW.status); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 카테고리을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.CATEGORY', CONCAT_WS(', ', CONCAT('category_id=', NEW.category_id)), IF(NOT (NEW.status <=> OLD.status), 'AUDIT_ACTION_TYPE.STATUS_CHANGE', 'AUDIT_ACTION_TYPE.UPDATE'), v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_category_ad AFTER DELETE ON category FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('category_id', OLD.category_id, 'parent_category_id', OLD.parent_category_id, 'category_code', OLD.category_code, 'category_name', OLD.category_name, 'display_order', OLD.display_order, 'status', OLD.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 카테고리을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.CATEGORY', CONCAT_WS(', ', CONCAT('category_id=', OLD.category_id)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_shop_business_info_ai AFTER INSERT ON shop_business_info FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_after = JSON_OBJECT('shop_business_info_id', NEW.shop_business_info_id, 'company_name', NEW.company_name, 'representative_name', NEW.representative_name, 'business_address', NEW.business_address, 'complaint_address', NEW.complaint_address, 'main_phone', NEW.main_phone, 'main_email', NEW.main_email, 'business_no', NEW.business_no, 'mail_order_report_no', NEW.mail_order_report_no, 'report_agency_name', NEW.report_agency_name, 'hosting_provider_name', NEW.hosting_provider_name, 'privacy_officer_name', NEW.privacy_officer_name, 'privacy_officer_contact', NEW.privacy_officer_contact, 'escrow_provider_name', NEW.escrow_provider_name, 'escrow_confirm_no', NEW.escrow_confirm_no, 'start_at', NEW.start_at, 'status', NEW.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 쇼핑몰 사업자 정보을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.SHOP_BUSINESS_INFO', CONCAT_WS(', ', CONCAT('shop_business_info_id=', NEW.shop_business_info_id)), 'AUDIT_ACTION_TYPE.CREATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_shop_business_info_au AFTER UPDATE ON shop_business_info FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.shop_business_info_id <=> OLD.shop_business_info_id) AND (NEW.company_name <=> OLD.company_name) AND (NEW.representative_name <=> OLD.representative_name) AND (NEW.business_address <=> OLD.business_address) AND (NEW.complaint_address <=> OLD.complaint_address) AND (NEW.main_phone <=> OLD.main_phone) AND (NEW.main_email <=> OLD.main_email) AND (NEW.business_no <=> OLD.business_no) AND (NEW.mail_order_report_no <=> OLD.mail_order_report_no) AND (NEW.report_agency_name <=> OLD.report_agency_name) AND (NEW.hosting_provider_name <=> OLD.hosting_provider_name) AND (NEW.privacy_officer_name <=> OLD.privacy_officer_name) AND (NEW.privacy_officer_contact <=> OLD.privacy_officer_contact) AND (NEW.escrow_provider_name <=> OLD.escrow_provider_name) AND (NEW.escrow_confirm_no <=> OLD.escrow_confirm_no) AND (NEW.start_at <=> OLD.start_at) AND (NEW.status <=> OLD.status)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.shop_business_info_id <=> OLD.shop_business_info_id) THEN SET v_before = JSON_SET(v_before, '$.shop_business_info_id', OLD.shop_business_info_id), v_after = JSON_SET(v_after, '$.shop_business_info_id', NEW.shop_business_info_id); END IF;
  IF NOT (NEW.company_name <=> OLD.company_name) THEN SET v_before = JSON_SET(v_before, '$.company_name', OLD.company_name), v_after = JSON_SET(v_after, '$.company_name', NEW.company_name); END IF;
  IF NOT (NEW.representative_name <=> OLD.representative_name) THEN SET v_before = JSON_SET(v_before, '$.representative_name', OLD.representative_name), v_after = JSON_SET(v_after, '$.representative_name', NEW.representative_name); END IF;
  IF NOT (NEW.business_address <=> OLD.business_address) THEN SET v_before = JSON_SET(v_before, '$.business_address', OLD.business_address), v_after = JSON_SET(v_after, '$.business_address', NEW.business_address); END IF;
  IF NOT (NEW.complaint_address <=> OLD.complaint_address) THEN SET v_before = JSON_SET(v_before, '$.complaint_address', OLD.complaint_address), v_after = JSON_SET(v_after, '$.complaint_address', NEW.complaint_address); END IF;
  IF NOT (NEW.main_phone <=> OLD.main_phone) THEN SET v_before = JSON_SET(v_before, '$.main_phone', OLD.main_phone), v_after = JSON_SET(v_after, '$.main_phone', NEW.main_phone); END IF;
  IF NOT (NEW.main_email <=> OLD.main_email) THEN SET v_before = JSON_SET(v_before, '$.main_email', OLD.main_email), v_after = JSON_SET(v_after, '$.main_email', NEW.main_email); END IF;
  IF NOT (NEW.business_no <=> OLD.business_no) THEN SET v_before = JSON_SET(v_before, '$.business_no', OLD.business_no), v_after = JSON_SET(v_after, '$.business_no', NEW.business_no); END IF;
  IF NOT (NEW.mail_order_report_no <=> OLD.mail_order_report_no) THEN SET v_before = JSON_SET(v_before, '$.mail_order_report_no', OLD.mail_order_report_no), v_after = JSON_SET(v_after, '$.mail_order_report_no', NEW.mail_order_report_no); END IF;
  IF NOT (NEW.report_agency_name <=> OLD.report_agency_name) THEN SET v_before = JSON_SET(v_before, '$.report_agency_name', OLD.report_agency_name), v_after = JSON_SET(v_after, '$.report_agency_name', NEW.report_agency_name); END IF;
  IF NOT (NEW.hosting_provider_name <=> OLD.hosting_provider_name) THEN SET v_before = JSON_SET(v_before, '$.hosting_provider_name', OLD.hosting_provider_name), v_after = JSON_SET(v_after, '$.hosting_provider_name', NEW.hosting_provider_name); END IF;
  IF NOT (NEW.privacy_officer_name <=> OLD.privacy_officer_name) THEN SET v_before = JSON_SET(v_before, '$.privacy_officer_name', OLD.privacy_officer_name), v_after = JSON_SET(v_after, '$.privacy_officer_name', NEW.privacy_officer_name); END IF;
  IF NOT (NEW.privacy_officer_contact <=> OLD.privacy_officer_contact) THEN SET v_before = JSON_SET(v_before, '$.privacy_officer_contact', OLD.privacy_officer_contact), v_after = JSON_SET(v_after, '$.privacy_officer_contact', NEW.privacy_officer_contact); END IF;
  IF NOT (NEW.escrow_provider_name <=> OLD.escrow_provider_name) THEN SET v_before = JSON_SET(v_before, '$.escrow_provider_name', OLD.escrow_provider_name), v_after = JSON_SET(v_after, '$.escrow_provider_name', NEW.escrow_provider_name); END IF;
  IF NOT (NEW.escrow_confirm_no <=> OLD.escrow_confirm_no) THEN SET v_before = JSON_SET(v_before, '$.escrow_confirm_no', OLD.escrow_confirm_no), v_after = JSON_SET(v_after, '$.escrow_confirm_no', NEW.escrow_confirm_no); END IF;
  IF NOT (NEW.start_at <=> OLD.start_at) THEN SET v_before = JSON_SET(v_before, '$.start_at', OLD.start_at), v_after = JSON_SET(v_after, '$.start_at', NEW.start_at); END IF;
  IF NOT (NEW.status <=> OLD.status) THEN SET v_before = JSON_SET(v_before, '$.status', OLD.status), v_after = JSON_SET(v_after, '$.status', NEW.status); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 쇼핑몰 사업자 정보을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.SHOP_BUSINESS_INFO', CONCAT_WS(', ', CONCAT('shop_business_info_id=', NEW.shop_business_info_id)), IF(NOT (NEW.status <=> OLD.status), 'AUDIT_ACTION_TYPE.STATUS_CHANGE', 'AUDIT_ACTION_TYPE.UPDATE'), v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_shop_business_info_ad AFTER DELETE ON shop_business_info FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('shop_business_info_id', OLD.shop_business_info_id, 'company_name', OLD.company_name, 'representative_name', OLD.representative_name, 'business_address', OLD.business_address, 'complaint_address', OLD.complaint_address, 'main_phone', OLD.main_phone, 'main_email', OLD.main_email, 'business_no', OLD.business_no, 'mail_order_report_no', OLD.mail_order_report_no, 'report_agency_name', OLD.report_agency_name, 'hosting_provider_name', OLD.hosting_provider_name, 'privacy_officer_name', OLD.privacy_officer_name, 'privacy_officer_contact', OLD.privacy_officer_contact, 'escrow_provider_name', OLD.escrow_provider_name, 'escrow_confirm_no', OLD.escrow_confirm_no, 'start_at', OLD.start_at, 'status', OLD.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 쇼핑몰 사업자 정보을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.SHOP_BUSINESS_INFO', CONCAT_WS(', ', CONCAT('shop_business_info_id=', OLD.shop_business_info_id)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_business_calendar_ai AFTER INSERT ON business_calendar FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_after = JSON_OBJECT('calendar_date', NEW.calendar_date, 'is_legal_business_day', NEW.is_legal_business_day, 'legal_business_day_seq', NEW.legal_business_day_seq, 'is_shipping_day', NEW.is_shipping_day, 'is_courier_pickup_day', NEW.is_courier_pickup_day, 'holiday_type', NEW.holiday_type, 'holiday_name', NEW.holiday_name, 'change_reason', NEW.change_reason, 'status', NEW.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 영업일 달력을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.BUSINESS_CALENDAR', CONCAT_WS(', ', CONCAT('calendar_date=', NEW.calendar_date)), 'AUDIT_ACTION_TYPE.CREATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_business_calendar_au AFTER UPDATE ON business_calendar FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.calendar_date <=> OLD.calendar_date) AND (NEW.is_legal_business_day <=> OLD.is_legal_business_day) AND (NEW.legal_business_day_seq <=> OLD.legal_business_day_seq) AND (NEW.is_shipping_day <=> OLD.is_shipping_day) AND (NEW.is_courier_pickup_day <=> OLD.is_courier_pickup_day) AND (NEW.holiday_type <=> OLD.holiday_type) AND (NEW.holiday_name <=> OLD.holiday_name) AND (NEW.change_reason <=> OLD.change_reason) AND (NEW.status <=> OLD.status)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.calendar_date <=> OLD.calendar_date) THEN SET v_before = JSON_SET(v_before, '$.calendar_date', OLD.calendar_date), v_after = JSON_SET(v_after, '$.calendar_date', NEW.calendar_date); END IF;
  IF NOT (NEW.is_legal_business_day <=> OLD.is_legal_business_day) THEN SET v_before = JSON_SET(v_before, '$.is_legal_business_day', OLD.is_legal_business_day), v_after = JSON_SET(v_after, '$.is_legal_business_day', NEW.is_legal_business_day); END IF;
  IF NOT (NEW.legal_business_day_seq <=> OLD.legal_business_day_seq) THEN SET v_before = JSON_SET(v_before, '$.legal_business_day_seq', OLD.legal_business_day_seq), v_after = JSON_SET(v_after, '$.legal_business_day_seq', NEW.legal_business_day_seq); END IF;
  IF NOT (NEW.is_shipping_day <=> OLD.is_shipping_day) THEN SET v_before = JSON_SET(v_before, '$.is_shipping_day', OLD.is_shipping_day), v_after = JSON_SET(v_after, '$.is_shipping_day', NEW.is_shipping_day); END IF;
  IF NOT (NEW.is_courier_pickup_day <=> OLD.is_courier_pickup_day) THEN SET v_before = JSON_SET(v_before, '$.is_courier_pickup_day', OLD.is_courier_pickup_day), v_after = JSON_SET(v_after, '$.is_courier_pickup_day', NEW.is_courier_pickup_day); END IF;
  IF NOT (NEW.holiday_type <=> OLD.holiday_type) THEN SET v_before = JSON_SET(v_before, '$.holiday_type', OLD.holiday_type), v_after = JSON_SET(v_after, '$.holiday_type', NEW.holiday_type); END IF;
  IF NOT (NEW.holiday_name <=> OLD.holiday_name) THEN SET v_before = JSON_SET(v_before, '$.holiday_name', OLD.holiday_name), v_after = JSON_SET(v_after, '$.holiday_name', NEW.holiday_name); END IF;
  IF NOT (NEW.change_reason <=> OLD.change_reason) THEN SET v_before = JSON_SET(v_before, '$.change_reason', OLD.change_reason), v_after = JSON_SET(v_after, '$.change_reason', NEW.change_reason); END IF;
  IF NOT (NEW.status <=> OLD.status) THEN SET v_before = JSON_SET(v_before, '$.status', OLD.status), v_after = JSON_SET(v_after, '$.status', NEW.status); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 영업일 달력을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.BUSINESS_CALENDAR', CONCAT_WS(', ', CONCAT('calendar_date=', NEW.calendar_date)), IF(NOT (NEW.status <=> OLD.status), 'AUDIT_ACTION_TYPE.STATUS_CHANGE', 'AUDIT_ACTION_TYPE.UPDATE'), v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_business_calendar_ad AFTER DELETE ON business_calendar FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('calendar_date', OLD.calendar_date, 'is_legal_business_day', OLD.is_legal_business_day, 'legal_business_day_seq', OLD.legal_business_day_seq, 'is_shipping_day', OLD.is_shipping_day, 'is_courier_pickup_day', OLD.is_courier_pickup_day, 'holiday_type', OLD.holiday_type, 'holiday_name', OLD.holiday_name, 'change_reason', OLD.change_reason, 'status', OLD.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 영업일 달력을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.BUSINESS_CALENDAR', CONCAT_WS(', ', CONCAT('calendar_date=', OLD.calendar_date)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_shipping_fee_policy_ai AFTER INSERT ON shipping_fee_policy FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_after = JSON_OBJECT('start_at', NEW.start_at, 'base_shipping_fee', NEW.base_shipping_fee, 'free_shipping_threshold_amount', NEW.free_shipping_threshold_amount, 'jeju_surcharge_fee', NEW.jeju_surcharge_fee, 'remote_surcharge_fee', NEW.remote_surcharge_fee, 'return_one_way_fee', NEW.return_one_way_fee, 'exchange_round_trip_fee', NEW.exchange_round_trip_fee, 'bounce_back_fee', NEW.bounce_back_fee, 'size_exchange_free_count', NEW.size_exchange_free_count, 'change_reason', NEW.change_reason, 'status', NEW.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 배송비 정책을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.SHIPPING_FEE_POLICY', CONCAT_WS(', ', CONCAT('start_at=', NEW.start_at)), 'AUDIT_ACTION_TYPE.CREATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_shipping_fee_policy_au AFTER UPDATE ON shipping_fee_policy FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.start_at <=> OLD.start_at) AND (NEW.base_shipping_fee <=> OLD.base_shipping_fee) AND (NEW.free_shipping_threshold_amount <=> OLD.free_shipping_threshold_amount) AND (NEW.jeju_surcharge_fee <=> OLD.jeju_surcharge_fee) AND (NEW.remote_surcharge_fee <=> OLD.remote_surcharge_fee) AND (NEW.return_one_way_fee <=> OLD.return_one_way_fee) AND (NEW.exchange_round_trip_fee <=> OLD.exchange_round_trip_fee) AND (NEW.bounce_back_fee <=> OLD.bounce_back_fee) AND (NEW.size_exchange_free_count <=> OLD.size_exchange_free_count) AND (NEW.change_reason <=> OLD.change_reason) AND (NEW.status <=> OLD.status)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.start_at <=> OLD.start_at) THEN SET v_before = JSON_SET(v_before, '$.start_at', OLD.start_at), v_after = JSON_SET(v_after, '$.start_at', NEW.start_at); END IF;
  IF NOT (NEW.base_shipping_fee <=> OLD.base_shipping_fee) THEN SET v_before = JSON_SET(v_before, '$.base_shipping_fee', OLD.base_shipping_fee), v_after = JSON_SET(v_after, '$.base_shipping_fee', NEW.base_shipping_fee); END IF;
  IF NOT (NEW.free_shipping_threshold_amount <=> OLD.free_shipping_threshold_amount) THEN SET v_before = JSON_SET(v_before, '$.free_shipping_threshold_amount', OLD.free_shipping_threshold_amount), v_after = JSON_SET(v_after, '$.free_shipping_threshold_amount', NEW.free_shipping_threshold_amount); END IF;
  IF NOT (NEW.jeju_surcharge_fee <=> OLD.jeju_surcharge_fee) THEN SET v_before = JSON_SET(v_before, '$.jeju_surcharge_fee', OLD.jeju_surcharge_fee), v_after = JSON_SET(v_after, '$.jeju_surcharge_fee', NEW.jeju_surcharge_fee); END IF;
  IF NOT (NEW.remote_surcharge_fee <=> OLD.remote_surcharge_fee) THEN SET v_before = JSON_SET(v_before, '$.remote_surcharge_fee', OLD.remote_surcharge_fee), v_after = JSON_SET(v_after, '$.remote_surcharge_fee', NEW.remote_surcharge_fee); END IF;
  IF NOT (NEW.return_one_way_fee <=> OLD.return_one_way_fee) THEN SET v_before = JSON_SET(v_before, '$.return_one_way_fee', OLD.return_one_way_fee), v_after = JSON_SET(v_after, '$.return_one_way_fee', NEW.return_one_way_fee); END IF;
  IF NOT (NEW.exchange_round_trip_fee <=> OLD.exchange_round_trip_fee) THEN SET v_before = JSON_SET(v_before, '$.exchange_round_trip_fee', OLD.exchange_round_trip_fee), v_after = JSON_SET(v_after, '$.exchange_round_trip_fee', NEW.exchange_round_trip_fee); END IF;
  IF NOT (NEW.bounce_back_fee <=> OLD.bounce_back_fee) THEN SET v_before = JSON_SET(v_before, '$.bounce_back_fee', OLD.bounce_back_fee), v_after = JSON_SET(v_after, '$.bounce_back_fee', NEW.bounce_back_fee); END IF;
  IF NOT (NEW.size_exchange_free_count <=> OLD.size_exchange_free_count) THEN SET v_before = JSON_SET(v_before, '$.size_exchange_free_count', OLD.size_exchange_free_count), v_after = JSON_SET(v_after, '$.size_exchange_free_count', NEW.size_exchange_free_count); END IF;
  IF NOT (NEW.change_reason <=> OLD.change_reason) THEN SET v_before = JSON_SET(v_before, '$.change_reason', OLD.change_reason), v_after = JSON_SET(v_after, '$.change_reason', NEW.change_reason); END IF;
  IF NOT (NEW.status <=> OLD.status) THEN SET v_before = JSON_SET(v_before, '$.status', OLD.status), v_after = JSON_SET(v_after, '$.status', NEW.status); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 배송비 정책을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.SHIPPING_FEE_POLICY', CONCAT_WS(', ', CONCAT('start_at=', NEW.start_at)), IF(NOT (NEW.status <=> OLD.status), 'AUDIT_ACTION_TYPE.STATUS_CHANGE', 'AUDIT_ACTION_TYPE.UPDATE'), v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_shipping_fee_policy_ad AFTER DELETE ON shipping_fee_policy FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('start_at', OLD.start_at, 'base_shipping_fee', OLD.base_shipping_fee, 'free_shipping_threshold_amount', OLD.free_shipping_threshold_amount, 'jeju_surcharge_fee', OLD.jeju_surcharge_fee, 'remote_surcharge_fee', OLD.remote_surcharge_fee, 'return_one_way_fee', OLD.return_one_way_fee, 'exchange_round_trip_fee', OLD.exchange_round_trip_fee, 'bounce_back_fee', OLD.bounce_back_fee, 'size_exchange_free_count', OLD.size_exchange_free_count, 'change_reason', OLD.change_reason, 'status', OLD.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 배송비 정책을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.SHIPPING_FEE_POLICY', CONCAT_WS(', ', CONCAT('start_at=', OLD.start_at)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_delivery_zone_ai AFTER INSERT ON delivery_zone FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_after = JSON_OBJECT('policy_start_at', NEW.policy_start_at, 'zone_seq', NEW.zone_seq, 'zone_type', NEW.zone_type, 'zip_code_from', NEW.zip_code_from, 'zip_code_to', NEW.zip_code_to, 'zone_name', NEW.zone_name);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 배송 구역을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.DELIVERY_ZONE', CONCAT_WS(', ', CONCAT('policy_start_at=', NEW.policy_start_at), CONCAT('zone_seq=', NEW.zone_seq)), 'AUDIT_ACTION_TYPE.CREATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_delivery_zone_au AFTER UPDATE ON delivery_zone FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.policy_start_at <=> OLD.policy_start_at) AND (NEW.zone_seq <=> OLD.zone_seq) AND (NEW.zone_type <=> OLD.zone_type) AND (NEW.zip_code_from <=> OLD.zip_code_from) AND (NEW.zip_code_to <=> OLD.zip_code_to) AND (NEW.zone_name <=> OLD.zone_name)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.policy_start_at <=> OLD.policy_start_at) THEN SET v_before = JSON_SET(v_before, '$.policy_start_at', OLD.policy_start_at), v_after = JSON_SET(v_after, '$.policy_start_at', NEW.policy_start_at); END IF;
  IF NOT (NEW.zone_seq <=> OLD.zone_seq) THEN SET v_before = JSON_SET(v_before, '$.zone_seq', OLD.zone_seq), v_after = JSON_SET(v_after, '$.zone_seq', NEW.zone_seq); END IF;
  IF NOT (NEW.zone_type <=> OLD.zone_type) THEN SET v_before = JSON_SET(v_before, '$.zone_type', OLD.zone_type), v_after = JSON_SET(v_after, '$.zone_type', NEW.zone_type); END IF;
  IF NOT (NEW.zip_code_from <=> OLD.zip_code_from) THEN SET v_before = JSON_SET(v_before, '$.zip_code_from', OLD.zip_code_from), v_after = JSON_SET(v_after, '$.zip_code_from', NEW.zip_code_from); END IF;
  IF NOT (NEW.zip_code_to <=> OLD.zip_code_to) THEN SET v_before = JSON_SET(v_before, '$.zip_code_to', OLD.zip_code_to), v_after = JSON_SET(v_after, '$.zip_code_to', NEW.zip_code_to); END IF;
  IF NOT (NEW.zone_name <=> OLD.zone_name) THEN SET v_before = JSON_SET(v_before, '$.zone_name', OLD.zone_name), v_after = JSON_SET(v_after, '$.zone_name', NEW.zone_name); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 배송 구역을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.DELIVERY_ZONE', CONCAT_WS(', ', CONCAT('policy_start_at=', NEW.policy_start_at), CONCAT('zone_seq=', NEW.zone_seq)), 'AUDIT_ACTION_TYPE.UPDATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_delivery_zone_ad AFTER DELETE ON delivery_zone FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('policy_start_at', OLD.policy_start_at, 'zone_seq', OLD.zone_seq, 'zone_type', OLD.zone_type, 'zip_code_from', OLD.zip_code_from, 'zip_code_to', OLD.zip_code_to, 'zone_name', OLD.zone_name);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 배송 구역을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.DELIVERY_ZONE', CONCAT_WS(', ', CONCAT('policy_start_at=', OLD.policy_start_at), CONCAT('zone_seq=', OLD.zone_seq)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_promotion_ai AFTER INSERT ON promotion FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_after = JSON_OBJECT('promotion_id', NEW.promotion_id, 'promotion_code', NEW.promotion_code, 'promotion_name', NEW.promotion_name, 'target_customer_type', NEW.target_customer_type, 'discount_type', NEW.discount_type, 'discount_value', NEW.discount_value, 'start_at', NEW.start_at, 'end_at', NEW.end_at, 'display_text', NEW.display_text, 'approved_by_id', NEW.approved_by_id, 'approved_at', NEW.approved_at, 'status', NEW.status, 'end_reason_type', NEW.end_reason_type, 'end_reason', NEW.end_reason);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 할인 행사을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.PROMOTION', CONCAT_WS(', ', CONCAT('promotion_id=', NEW.promotion_id)), 'AUDIT_ACTION_TYPE.CREATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_promotion_au AFTER UPDATE ON promotion FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.promotion_id <=> OLD.promotion_id) AND (NEW.promotion_code <=> OLD.promotion_code) AND (NEW.promotion_name <=> OLD.promotion_name) AND (NEW.target_customer_type <=> OLD.target_customer_type) AND (NEW.discount_type <=> OLD.discount_type) AND (NEW.discount_value <=> OLD.discount_value) AND (NEW.start_at <=> OLD.start_at) AND (NEW.end_at <=> OLD.end_at) AND (NEW.display_text <=> OLD.display_text) AND (NEW.approved_by_id <=> OLD.approved_by_id) AND (NEW.approved_at <=> OLD.approved_at) AND (NEW.status <=> OLD.status) AND (NEW.end_reason_type <=> OLD.end_reason_type) AND (NEW.end_reason <=> OLD.end_reason)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.promotion_id <=> OLD.promotion_id) THEN SET v_before = JSON_SET(v_before, '$.promotion_id', OLD.promotion_id), v_after = JSON_SET(v_after, '$.promotion_id', NEW.promotion_id); END IF;
  IF NOT (NEW.promotion_code <=> OLD.promotion_code) THEN SET v_before = JSON_SET(v_before, '$.promotion_code', OLD.promotion_code), v_after = JSON_SET(v_after, '$.promotion_code', NEW.promotion_code); END IF;
  IF NOT (NEW.promotion_name <=> OLD.promotion_name) THEN SET v_before = JSON_SET(v_before, '$.promotion_name', OLD.promotion_name), v_after = JSON_SET(v_after, '$.promotion_name', NEW.promotion_name); END IF;
  IF NOT (NEW.target_customer_type <=> OLD.target_customer_type) THEN SET v_before = JSON_SET(v_before, '$.target_customer_type', OLD.target_customer_type), v_after = JSON_SET(v_after, '$.target_customer_type', NEW.target_customer_type); END IF;
  IF NOT (NEW.discount_type <=> OLD.discount_type) THEN SET v_before = JSON_SET(v_before, '$.discount_type', OLD.discount_type), v_after = JSON_SET(v_after, '$.discount_type', NEW.discount_type); END IF;
  IF NOT (NEW.discount_value <=> OLD.discount_value) THEN SET v_before = JSON_SET(v_before, '$.discount_value', OLD.discount_value), v_after = JSON_SET(v_after, '$.discount_value', NEW.discount_value); END IF;
  IF NOT (NEW.start_at <=> OLD.start_at) THEN SET v_before = JSON_SET(v_before, '$.start_at', OLD.start_at), v_after = JSON_SET(v_after, '$.start_at', NEW.start_at); END IF;
  IF NOT (NEW.end_at <=> OLD.end_at) THEN SET v_before = JSON_SET(v_before, '$.end_at', OLD.end_at), v_after = JSON_SET(v_after, '$.end_at', NEW.end_at); END IF;
  IF NOT (NEW.display_text <=> OLD.display_text) THEN SET v_before = JSON_SET(v_before, '$.display_text', OLD.display_text), v_after = JSON_SET(v_after, '$.display_text', NEW.display_text); END IF;
  IF NOT (NEW.approved_by_id <=> OLD.approved_by_id) THEN SET v_before = JSON_SET(v_before, '$.approved_by_id', OLD.approved_by_id), v_after = JSON_SET(v_after, '$.approved_by_id', NEW.approved_by_id); END IF;
  IF NOT (NEW.approved_at <=> OLD.approved_at) THEN SET v_before = JSON_SET(v_before, '$.approved_at', OLD.approved_at), v_after = JSON_SET(v_after, '$.approved_at', NEW.approved_at); END IF;
  IF NOT (NEW.status <=> OLD.status) THEN SET v_before = JSON_SET(v_before, '$.status', OLD.status), v_after = JSON_SET(v_after, '$.status', NEW.status); END IF;
  IF NOT (NEW.end_reason_type <=> OLD.end_reason_type) THEN SET v_before = JSON_SET(v_before, '$.end_reason_type', OLD.end_reason_type), v_after = JSON_SET(v_after, '$.end_reason_type', NEW.end_reason_type); END IF;
  IF NOT (NEW.end_reason <=> OLD.end_reason) THEN SET v_before = JSON_SET(v_before, '$.end_reason', OLD.end_reason), v_after = JSON_SET(v_after, '$.end_reason', NEW.end_reason); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 할인 행사을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.PROMOTION', CONCAT_WS(', ', CONCAT('promotion_id=', NEW.promotion_id)), IF(NOT (NEW.status <=> OLD.status), 'AUDIT_ACTION_TYPE.STATUS_CHANGE', 'AUDIT_ACTION_TYPE.UPDATE'), v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_promotion_ad AFTER DELETE ON promotion FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('promotion_id', OLD.promotion_id, 'promotion_code', OLD.promotion_code, 'promotion_name', OLD.promotion_name, 'target_customer_type', OLD.target_customer_type, 'discount_type', OLD.discount_type, 'discount_value', OLD.discount_value, 'start_at', OLD.start_at, 'end_at', OLD.end_at, 'display_text', OLD.display_text, 'approved_by_id', OLD.approved_by_id, 'approved_at', OLD.approved_at, 'status', OLD.status, 'end_reason_type', OLD.end_reason_type, 'end_reason', OLD.end_reason);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 할인 행사을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.PROMOTION', CONCAT_WS(', ', CONCAT('promotion_id=', OLD.promotion_id)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_coupon_policy_ai AFTER INSERT ON coupon_policy FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_after = JSON_OBJECT('coupon_policy_id', NEW.coupon_policy_id, 'coupon_policy_code', NEW.coupon_policy_code, 'coupon_name', NEW.coupon_name, 'coupon_purpose_type', NEW.coupon_purpose_type, 'coupon_kind_type', NEW.coupon_kind_type, 'discount_type', NEW.discount_type, 'discount_value', NEW.discount_value, 'max_discount_amount', NEW.max_discount_amount, 'min_order_amount', NEW.min_order_amount, 'is_sale_item_allowed', NEW.is_sale_item_allowed, 'is_first_purchase_only', NEW.is_first_purchase_only, 'target_scope_type', NEW.target_scope_type, 'validity_type', NEW.validity_type, 'valid_days', NEW.valid_days, 'valid_from', NEW.valid_from, 'valid_to', NEW.valid_to, 'issue_start_at', NEW.issue_start_at, 'issue_end_at', NEW.issue_end_at, 'issue_limit_type', NEW.issue_limit_type, 'promotion_id', NEW.promotion_id, 'live_issue_purpose_key', NEW.live_issue_purpose_key, 'display_text', NEW.display_text, 'status', NEW.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 쿠폰 정책을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.COUPON_POLICY', CONCAT_WS(', ', CONCAT('coupon_policy_id=', NEW.coupon_policy_id)), 'AUDIT_ACTION_TYPE.CREATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_coupon_policy_au AFTER UPDATE ON coupon_policy FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.coupon_policy_id <=> OLD.coupon_policy_id) AND (NEW.coupon_policy_code <=> OLD.coupon_policy_code) AND (NEW.coupon_name <=> OLD.coupon_name) AND (NEW.coupon_purpose_type <=> OLD.coupon_purpose_type) AND (NEW.coupon_kind_type <=> OLD.coupon_kind_type) AND (NEW.discount_type <=> OLD.discount_type) AND (NEW.discount_value <=> OLD.discount_value) AND (NEW.max_discount_amount <=> OLD.max_discount_amount) AND (NEW.min_order_amount <=> OLD.min_order_amount) AND (NEW.is_sale_item_allowed <=> OLD.is_sale_item_allowed) AND (NEW.is_first_purchase_only <=> OLD.is_first_purchase_only) AND (NEW.target_scope_type <=> OLD.target_scope_type) AND (NEW.validity_type <=> OLD.validity_type) AND (NEW.valid_days <=> OLD.valid_days) AND (NEW.valid_from <=> OLD.valid_from) AND (NEW.valid_to <=> OLD.valid_to) AND (NEW.issue_start_at <=> OLD.issue_start_at) AND (NEW.issue_end_at <=> OLD.issue_end_at) AND (NEW.issue_limit_type <=> OLD.issue_limit_type) AND (NEW.promotion_id <=> OLD.promotion_id) AND (NEW.display_text <=> OLD.display_text) AND (NEW.status <=> OLD.status)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.coupon_policy_id <=> OLD.coupon_policy_id) THEN SET v_before = JSON_SET(v_before, '$.coupon_policy_id', OLD.coupon_policy_id), v_after = JSON_SET(v_after, '$.coupon_policy_id', NEW.coupon_policy_id); END IF;
  IF NOT (NEW.coupon_policy_code <=> OLD.coupon_policy_code) THEN SET v_before = JSON_SET(v_before, '$.coupon_policy_code', OLD.coupon_policy_code), v_after = JSON_SET(v_after, '$.coupon_policy_code', NEW.coupon_policy_code); END IF;
  IF NOT (NEW.coupon_name <=> OLD.coupon_name) THEN SET v_before = JSON_SET(v_before, '$.coupon_name', OLD.coupon_name), v_after = JSON_SET(v_after, '$.coupon_name', NEW.coupon_name); END IF;
  IF NOT (NEW.coupon_purpose_type <=> OLD.coupon_purpose_type) THEN SET v_before = JSON_SET(v_before, '$.coupon_purpose_type', OLD.coupon_purpose_type), v_after = JSON_SET(v_after, '$.coupon_purpose_type', NEW.coupon_purpose_type); END IF;
  IF NOT (NEW.coupon_kind_type <=> OLD.coupon_kind_type) THEN SET v_before = JSON_SET(v_before, '$.coupon_kind_type', OLD.coupon_kind_type), v_after = JSON_SET(v_after, '$.coupon_kind_type', NEW.coupon_kind_type); END IF;
  IF NOT (NEW.discount_type <=> OLD.discount_type) THEN SET v_before = JSON_SET(v_before, '$.discount_type', OLD.discount_type), v_after = JSON_SET(v_after, '$.discount_type', NEW.discount_type); END IF;
  IF NOT (NEW.discount_value <=> OLD.discount_value) THEN SET v_before = JSON_SET(v_before, '$.discount_value', OLD.discount_value), v_after = JSON_SET(v_after, '$.discount_value', NEW.discount_value); END IF;
  IF NOT (NEW.max_discount_amount <=> OLD.max_discount_amount) THEN SET v_before = JSON_SET(v_before, '$.max_discount_amount', OLD.max_discount_amount), v_after = JSON_SET(v_after, '$.max_discount_amount', NEW.max_discount_amount); END IF;
  IF NOT (NEW.min_order_amount <=> OLD.min_order_amount) THEN SET v_before = JSON_SET(v_before, '$.min_order_amount', OLD.min_order_amount), v_after = JSON_SET(v_after, '$.min_order_amount', NEW.min_order_amount); END IF;
  IF NOT (NEW.is_sale_item_allowed <=> OLD.is_sale_item_allowed) THEN SET v_before = JSON_SET(v_before, '$.is_sale_item_allowed', OLD.is_sale_item_allowed), v_after = JSON_SET(v_after, '$.is_sale_item_allowed', NEW.is_sale_item_allowed); END IF;
  IF NOT (NEW.is_first_purchase_only <=> OLD.is_first_purchase_only) THEN SET v_before = JSON_SET(v_before, '$.is_first_purchase_only', OLD.is_first_purchase_only), v_after = JSON_SET(v_after, '$.is_first_purchase_only', NEW.is_first_purchase_only); END IF;
  IF NOT (NEW.target_scope_type <=> OLD.target_scope_type) THEN SET v_before = JSON_SET(v_before, '$.target_scope_type', OLD.target_scope_type), v_after = JSON_SET(v_after, '$.target_scope_type', NEW.target_scope_type); END IF;
  IF NOT (NEW.validity_type <=> OLD.validity_type) THEN SET v_before = JSON_SET(v_before, '$.validity_type', OLD.validity_type), v_after = JSON_SET(v_after, '$.validity_type', NEW.validity_type); END IF;
  IF NOT (NEW.valid_days <=> OLD.valid_days) THEN SET v_before = JSON_SET(v_before, '$.valid_days', OLD.valid_days), v_after = JSON_SET(v_after, '$.valid_days', NEW.valid_days); END IF;
  IF NOT (NEW.valid_from <=> OLD.valid_from) THEN SET v_before = JSON_SET(v_before, '$.valid_from', OLD.valid_from), v_after = JSON_SET(v_after, '$.valid_from', NEW.valid_from); END IF;
  IF NOT (NEW.valid_to <=> OLD.valid_to) THEN SET v_before = JSON_SET(v_before, '$.valid_to', OLD.valid_to), v_after = JSON_SET(v_after, '$.valid_to', NEW.valid_to); END IF;
  IF NOT (NEW.issue_start_at <=> OLD.issue_start_at) THEN SET v_before = JSON_SET(v_before, '$.issue_start_at', OLD.issue_start_at), v_after = JSON_SET(v_after, '$.issue_start_at', NEW.issue_start_at); END IF;
  IF NOT (NEW.issue_end_at <=> OLD.issue_end_at) THEN SET v_before = JSON_SET(v_before, '$.issue_end_at', OLD.issue_end_at), v_after = JSON_SET(v_after, '$.issue_end_at', NEW.issue_end_at); END IF;
  IF NOT (NEW.issue_limit_type <=> OLD.issue_limit_type) THEN SET v_before = JSON_SET(v_before, '$.issue_limit_type', OLD.issue_limit_type), v_after = JSON_SET(v_after, '$.issue_limit_type', NEW.issue_limit_type); END IF;
  IF NOT (NEW.promotion_id <=> OLD.promotion_id) THEN SET v_before = JSON_SET(v_before, '$.promotion_id', OLD.promotion_id), v_after = JSON_SET(v_after, '$.promotion_id', NEW.promotion_id); END IF;
  IF NOT (NEW.live_issue_purpose_key <=> OLD.live_issue_purpose_key) THEN SET v_before = JSON_SET(v_before, '$.live_issue_purpose_key', OLD.live_issue_purpose_key), v_after = JSON_SET(v_after, '$.live_issue_purpose_key', NEW.live_issue_purpose_key); END IF;
  IF NOT (NEW.display_text <=> OLD.display_text) THEN SET v_before = JSON_SET(v_before, '$.display_text', OLD.display_text), v_after = JSON_SET(v_after, '$.display_text', NEW.display_text); END IF;
  IF NOT (NEW.status <=> OLD.status) THEN SET v_before = JSON_SET(v_before, '$.status', OLD.status), v_after = JSON_SET(v_after, '$.status', NEW.status); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 쿠폰 정책을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.COUPON_POLICY', CONCAT_WS(', ', CONCAT('coupon_policy_id=', NEW.coupon_policy_id)), IF(NOT (NEW.status <=> OLD.status), 'AUDIT_ACTION_TYPE.STATUS_CHANGE', 'AUDIT_ACTION_TYPE.UPDATE'), v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_coupon_policy_ad AFTER DELETE ON coupon_policy FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('coupon_policy_id', OLD.coupon_policy_id, 'coupon_policy_code', OLD.coupon_policy_code, 'coupon_name', OLD.coupon_name, 'coupon_purpose_type', OLD.coupon_purpose_type, 'coupon_kind_type', OLD.coupon_kind_type, 'discount_type', OLD.discount_type, 'discount_value', OLD.discount_value, 'max_discount_amount', OLD.max_discount_amount, 'min_order_amount', OLD.min_order_amount, 'is_sale_item_allowed', OLD.is_sale_item_allowed, 'is_first_purchase_only', OLD.is_first_purchase_only, 'target_scope_type', OLD.target_scope_type, 'validity_type', OLD.validity_type, 'valid_days', OLD.valid_days, 'valid_from', OLD.valid_from, 'valid_to', OLD.valid_to, 'issue_start_at', OLD.issue_start_at, 'issue_end_at', OLD.issue_end_at, 'issue_limit_type', OLD.issue_limit_type, 'promotion_id', OLD.promotion_id, 'live_issue_purpose_key', OLD.live_issue_purpose_key, 'display_text', OLD.display_text, 'status', OLD.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 쿠폰 정책을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.COUPON_POLICY', CONCAT_WS(', ', CONCAT('coupon_policy_id=', OLD.coupon_policy_id)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_claim_reason_ai AFTER INSERT ON claim_reason FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_after = JSON_OBJECT('claim_reason_id', NEW.claim_reason_id, 'claim_reason_code', NEW.claim_reason_code, 'claim_reason_name', NEW.claim_reason_name, 'applicable_action_type', NEW.applicable_action_type, 'fault_type', NEW.fault_type, 'deadline_type', NEW.deadline_type, 'return_fee_bearer_type', NEW.return_fee_bearer_type, 'is_photo_required', NEW.is_photo_required, 'is_customer_selectable', NEW.is_customer_selectable, 'display_order', NEW.display_order, 'status', NEW.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 클레임 사유 기준을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.CLAIM_REASON', CONCAT_WS(', ', CONCAT('claim_reason_id=', NEW.claim_reason_id)), 'AUDIT_ACTION_TYPE.CREATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_claim_reason_au AFTER UPDATE ON claim_reason FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.claim_reason_id <=> OLD.claim_reason_id) AND (NEW.claim_reason_code <=> OLD.claim_reason_code) AND (NEW.claim_reason_name <=> OLD.claim_reason_name) AND (NEW.applicable_action_type <=> OLD.applicable_action_type) AND (NEW.fault_type <=> OLD.fault_type) AND (NEW.deadline_type <=> OLD.deadline_type) AND (NEW.return_fee_bearer_type <=> OLD.return_fee_bearer_type) AND (NEW.is_photo_required <=> OLD.is_photo_required) AND (NEW.is_customer_selectable <=> OLD.is_customer_selectable) AND (NEW.display_order <=> OLD.display_order) AND (NEW.status <=> OLD.status)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.claim_reason_id <=> OLD.claim_reason_id) THEN SET v_before = JSON_SET(v_before, '$.claim_reason_id', OLD.claim_reason_id), v_after = JSON_SET(v_after, '$.claim_reason_id', NEW.claim_reason_id); END IF;
  IF NOT (NEW.claim_reason_code <=> OLD.claim_reason_code) THEN SET v_before = JSON_SET(v_before, '$.claim_reason_code', OLD.claim_reason_code), v_after = JSON_SET(v_after, '$.claim_reason_code', NEW.claim_reason_code); END IF;
  IF NOT (NEW.claim_reason_name <=> OLD.claim_reason_name) THEN SET v_before = JSON_SET(v_before, '$.claim_reason_name', OLD.claim_reason_name), v_after = JSON_SET(v_after, '$.claim_reason_name', NEW.claim_reason_name); END IF;
  IF NOT (NEW.applicable_action_type <=> OLD.applicable_action_type) THEN SET v_before = JSON_SET(v_before, '$.applicable_action_type', OLD.applicable_action_type), v_after = JSON_SET(v_after, '$.applicable_action_type', NEW.applicable_action_type); END IF;
  IF NOT (NEW.fault_type <=> OLD.fault_type) THEN SET v_before = JSON_SET(v_before, '$.fault_type', OLD.fault_type), v_after = JSON_SET(v_after, '$.fault_type', NEW.fault_type); END IF;
  IF NOT (NEW.deadline_type <=> OLD.deadline_type) THEN SET v_before = JSON_SET(v_before, '$.deadline_type', OLD.deadline_type), v_after = JSON_SET(v_after, '$.deadline_type', NEW.deadline_type); END IF;
  IF NOT (NEW.return_fee_bearer_type <=> OLD.return_fee_bearer_type) THEN SET v_before = JSON_SET(v_before, '$.return_fee_bearer_type', OLD.return_fee_bearer_type), v_after = JSON_SET(v_after, '$.return_fee_bearer_type', NEW.return_fee_bearer_type); END IF;
  IF NOT (NEW.is_photo_required <=> OLD.is_photo_required) THEN SET v_before = JSON_SET(v_before, '$.is_photo_required', OLD.is_photo_required), v_after = JSON_SET(v_after, '$.is_photo_required', NEW.is_photo_required); END IF;
  IF NOT (NEW.is_customer_selectable <=> OLD.is_customer_selectable) THEN SET v_before = JSON_SET(v_before, '$.is_customer_selectable', OLD.is_customer_selectable), v_after = JSON_SET(v_after, '$.is_customer_selectable', NEW.is_customer_selectable); END IF;
  IF NOT (NEW.display_order <=> OLD.display_order) THEN SET v_before = JSON_SET(v_before, '$.display_order', OLD.display_order), v_after = JSON_SET(v_after, '$.display_order', NEW.display_order); END IF;
  IF NOT (NEW.status <=> OLD.status) THEN SET v_before = JSON_SET(v_before, '$.status', OLD.status), v_after = JSON_SET(v_after, '$.status', NEW.status); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 클레임 사유 기준을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.CLAIM_REASON', CONCAT_WS(', ', CONCAT('claim_reason_id=', NEW.claim_reason_id)), IF(NOT (NEW.status <=> OLD.status), 'AUDIT_ACTION_TYPE.STATUS_CHANGE', 'AUDIT_ACTION_TYPE.UPDATE'), v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_claim_reason_ad AFTER DELETE ON claim_reason FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('claim_reason_id', OLD.claim_reason_id, 'claim_reason_code', OLD.claim_reason_code, 'claim_reason_name', OLD.claim_reason_name, 'applicable_action_type', OLD.applicable_action_type, 'fault_type', OLD.fault_type, 'deadline_type', OLD.deadline_type, 'return_fee_bearer_type', OLD.return_fee_bearer_type, 'is_photo_required', OLD.is_photo_required, 'is_customer_selectable', OLD.is_customer_selectable, 'display_order', OLD.display_order, 'status', OLD.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 클레임 사유 기준을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.CLAIM_REASON', CONCAT_WS(', ', CONCAT('claim_reason_id=', OLD.claim_reason_id)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_agent_client_ai AFTER INSERT ON agent_client FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_after = JSON_OBJECT('agent_client_id', NEW.agent_client_id, 'client_code', NEW.client_code, 'service_name', NEW.service_name, 'operator_name', NEW.operator_name, 'operator_contact_email', NEW.operator_contact_email, 'rate_tier_type', NEW.rate_tier_type, 'redirect_uri', NEW.redirect_uri, 'terms_id', NEW.terms_id, 'terms_agreed_at', NEW.terms_agreed_at, 'approved_by_id', NEW.approved_by_id, 'approved_at', NEW.approved_at, 'allowed_level_type', NEW.allowed_level_type, 'tokens_invalid_before_at', NEW.tokens_invalid_before_at, 'blocked_until_at', NEW.blocked_until_at, 'block_count', NEW.block_count, 'block_reason', NEW.block_reason, 'status', NEW.status, 'suspend_reason', NEW.suspend_reason);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 에이전트 클라이언트을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.AGENT_CLIENT', CONCAT_WS(', ', CONCAT('agent_client_id=', NEW.agent_client_id)), 'AUDIT_ACTION_TYPE.CREATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_agent_client_au AFTER UPDATE ON agent_client FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.agent_client_id <=> OLD.agent_client_id) AND (NEW.client_code <=> OLD.client_code) AND (NEW.service_name <=> OLD.service_name) AND (NEW.operator_name <=> OLD.operator_name) AND (NEW.operator_contact_email <=> OLD.operator_contact_email) AND (NEW.rate_tier_type <=> OLD.rate_tier_type) AND (NEW.redirect_uri <=> OLD.redirect_uri) AND (NEW.terms_id <=> OLD.terms_id) AND (NEW.terms_agreed_at <=> OLD.terms_agreed_at) AND (NEW.approved_by_id <=> OLD.approved_by_id) AND (NEW.approved_at <=> OLD.approved_at) AND (NEW.allowed_level_type <=> OLD.allowed_level_type) AND (NEW.tokens_invalid_before_at <=> OLD.tokens_invalid_before_at) AND (NEW.blocked_until_at <=> OLD.blocked_until_at) AND (NEW.block_count <=> OLD.block_count) AND (NEW.block_reason <=> OLD.block_reason) AND (NEW.status <=> OLD.status) AND (NEW.suspend_reason <=> OLD.suspend_reason)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.agent_client_id <=> OLD.agent_client_id) THEN SET v_before = JSON_SET(v_before, '$.agent_client_id', OLD.agent_client_id), v_after = JSON_SET(v_after, '$.agent_client_id', NEW.agent_client_id); END IF;
  IF NOT (NEW.client_code <=> OLD.client_code) THEN SET v_before = JSON_SET(v_before, '$.client_code', OLD.client_code), v_after = JSON_SET(v_after, '$.client_code', NEW.client_code); END IF;
  IF NOT (NEW.service_name <=> OLD.service_name) THEN SET v_before = JSON_SET(v_before, '$.service_name', OLD.service_name), v_after = JSON_SET(v_after, '$.service_name', NEW.service_name); END IF;
  IF NOT (NEW.operator_name <=> OLD.operator_name) THEN SET v_before = JSON_SET(v_before, '$.operator_name', OLD.operator_name), v_after = JSON_SET(v_after, '$.operator_name', NEW.operator_name); END IF;
  IF NOT (NEW.operator_contact_email <=> OLD.operator_contact_email) THEN SET v_before = JSON_SET(v_before, '$.operator_contact_email', OLD.operator_contact_email), v_after = JSON_SET(v_after, '$.operator_contact_email', NEW.operator_contact_email); END IF;
  IF NOT (NEW.rate_tier_type <=> OLD.rate_tier_type) THEN SET v_before = JSON_SET(v_before, '$.rate_tier_type', OLD.rate_tier_type), v_after = JSON_SET(v_after, '$.rate_tier_type', NEW.rate_tier_type); END IF;
  IF NOT (NEW.redirect_uri <=> OLD.redirect_uri) THEN SET v_before = JSON_SET(v_before, '$.redirect_uri', OLD.redirect_uri), v_after = JSON_SET(v_after, '$.redirect_uri', NEW.redirect_uri); END IF;
  IF NOT (NEW.terms_id <=> OLD.terms_id) THEN SET v_before = JSON_SET(v_before, '$.terms_id', OLD.terms_id), v_after = JSON_SET(v_after, '$.terms_id', NEW.terms_id); END IF;
  IF NOT (NEW.terms_agreed_at <=> OLD.terms_agreed_at) THEN SET v_before = JSON_SET(v_before, '$.terms_agreed_at', OLD.terms_agreed_at), v_after = JSON_SET(v_after, '$.terms_agreed_at', NEW.terms_agreed_at); END IF;
  IF NOT (NEW.approved_by_id <=> OLD.approved_by_id) THEN SET v_before = JSON_SET(v_before, '$.approved_by_id', OLD.approved_by_id), v_after = JSON_SET(v_after, '$.approved_by_id', NEW.approved_by_id); END IF;
  IF NOT (NEW.approved_at <=> OLD.approved_at) THEN SET v_before = JSON_SET(v_before, '$.approved_at', OLD.approved_at), v_after = JSON_SET(v_after, '$.approved_at', NEW.approved_at); END IF;
  IF NOT (NEW.allowed_level_type <=> OLD.allowed_level_type) THEN SET v_before = JSON_SET(v_before, '$.allowed_level_type', OLD.allowed_level_type), v_after = JSON_SET(v_after, '$.allowed_level_type', NEW.allowed_level_type); END IF;
  IF NOT (NEW.tokens_invalid_before_at <=> OLD.tokens_invalid_before_at) THEN SET v_before = JSON_SET(v_before, '$.tokens_invalid_before_at', OLD.tokens_invalid_before_at), v_after = JSON_SET(v_after, '$.tokens_invalid_before_at', NEW.tokens_invalid_before_at); END IF;
  IF NOT (NEW.blocked_until_at <=> OLD.blocked_until_at) THEN SET v_before = JSON_SET(v_before, '$.blocked_until_at', OLD.blocked_until_at), v_after = JSON_SET(v_after, '$.blocked_until_at', NEW.blocked_until_at); END IF;
  IF NOT (NEW.block_count <=> OLD.block_count) THEN SET v_before = JSON_SET(v_before, '$.block_count', OLD.block_count), v_after = JSON_SET(v_after, '$.block_count', NEW.block_count); END IF;
  IF NOT (NEW.block_reason <=> OLD.block_reason) THEN SET v_before = JSON_SET(v_before, '$.block_reason', OLD.block_reason), v_after = JSON_SET(v_after, '$.block_reason', NEW.block_reason); END IF;
  IF NOT (NEW.status <=> OLD.status) THEN SET v_before = JSON_SET(v_before, '$.status', OLD.status), v_after = JSON_SET(v_after, '$.status', NEW.status); END IF;
  IF NOT (NEW.suspend_reason <=> OLD.suspend_reason) THEN SET v_before = JSON_SET(v_before, '$.suspend_reason', OLD.suspend_reason), v_after = JSON_SET(v_after, '$.suspend_reason', NEW.suspend_reason); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 에이전트 클라이언트을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.AGENT_CLIENT', CONCAT_WS(', ', CONCAT('agent_client_id=', NEW.agent_client_id)), IF(NOT (NEW.status <=> OLD.status), 'AUDIT_ACTION_TYPE.STATUS_CHANGE', 'AUDIT_ACTION_TYPE.UPDATE'), v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_agent_client_ad AFTER DELETE ON agent_client FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('agent_client_id', OLD.agent_client_id, 'client_code', OLD.client_code, 'service_name', OLD.service_name, 'operator_name', OLD.operator_name, 'operator_contact_email', OLD.operator_contact_email, 'rate_tier_type', OLD.rate_tier_type, 'redirect_uri', OLD.redirect_uri, 'terms_id', OLD.terms_id, 'terms_agreed_at', OLD.terms_agreed_at, 'approved_by_id', OLD.approved_by_id, 'approved_at', OLD.approved_at, 'allowed_level_type', OLD.allowed_level_type, 'tokens_invalid_before_at', OLD.tokens_invalid_before_at, 'blocked_until_at', OLD.blocked_until_at, 'block_count', OLD.block_count, 'block_reason', OLD.block_reason, 'status', OLD.status, 'suspend_reason', OLD.suspend_reason);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 에이전트 클라이언트을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.AGENT_CLIENT', CONCAT_WS(', ', CONCAT('agent_client_id=', OLD.agent_client_id)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_admin_ai AFTER INSERT ON admin FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_after = JSON_OBJECT('admin_id', NEW.admin_id, 'admin_type', NEW.admin_type, 'system_job_code', NEW.system_job_code, 'login_email', NEW.login_email, 'admin_name', NEW.admin_name, 'department_name', NEW.department_name, 'role_id', NEW.role_id, 'password_hash', IF(NEW.password_hash IS NULL, NULL, '***'), 'password_changed_at', NEW.password_changed_at, 'is_password_reset_required', NEW.is_password_reset_required, 'temp_password_expires_at', NEW.temp_password_expires_at, 'fail_count', NEW.fail_count, 'locked_at', NEW.locked_at, 'last_login_at', NEW.last_login_at, 'otp_secret_encrypted', IF(NEW.otp_secret_encrypted IS NULL, NULL, '***'), 'otp_registered_at', NEW.otp_registered_at, 'security_pledge_terms_id', NEW.security_pledge_terms_id, 'security_pledge_agreed_at', NEW.security_pledge_agreed_at, 'status', NEW.status, 'suspend_reason', NEW.suspend_reason, 'left_at', NEW.left_at);
  IF v_admin IS NULL AND (SELECT COUNT(*) FROM admin) = 1 THEN SET v_admin = NEW.admin_id; END IF; -- 처음 설치: 첫 관리자 행
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 관리자을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.ADMIN', CONCAT_WS(', ', CONCAT('admin_id=', NEW.admin_id)), 'AUDIT_ACTION_TYPE.CREATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_admin_au AFTER UPDATE ON admin FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.admin_id <=> OLD.admin_id) AND (NEW.admin_type <=> OLD.admin_type) AND (NEW.system_job_code <=> OLD.system_job_code) AND (NEW.login_email <=> OLD.login_email) AND (NEW.admin_name <=> OLD.admin_name) AND (NEW.department_name <=> OLD.department_name) AND (NEW.role_id <=> OLD.role_id) AND (NEW.password_hash <=> OLD.password_hash) AND (NEW.password_changed_at <=> OLD.password_changed_at) AND (NEW.is_password_reset_required <=> OLD.is_password_reset_required) AND (NEW.temp_password_expires_at <=> OLD.temp_password_expires_at) AND (NEW.otp_secret_encrypted <=> OLD.otp_secret_encrypted) AND (NEW.otp_registered_at <=> OLD.otp_registered_at) AND (NEW.security_pledge_terms_id <=> OLD.security_pledge_terms_id) AND (NEW.security_pledge_agreed_at <=> OLD.security_pledge_agreed_at) AND (NEW.status <=> OLD.status) AND (NEW.suspend_reason <=> OLD.suspend_reason) AND (NEW.left_at <=> OLD.left_at)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.admin_id <=> OLD.admin_id) THEN SET v_before = JSON_SET(v_before, '$.admin_id', OLD.admin_id), v_after = JSON_SET(v_after, '$.admin_id', NEW.admin_id); END IF;
  IF NOT (NEW.admin_type <=> OLD.admin_type) THEN SET v_before = JSON_SET(v_before, '$.admin_type', OLD.admin_type), v_after = JSON_SET(v_after, '$.admin_type', NEW.admin_type); END IF;
  IF NOT (NEW.system_job_code <=> OLD.system_job_code) THEN SET v_before = JSON_SET(v_before, '$.system_job_code', OLD.system_job_code), v_after = JSON_SET(v_after, '$.system_job_code', NEW.system_job_code); END IF;
  IF NOT (NEW.login_email <=> OLD.login_email) THEN SET v_before = JSON_SET(v_before, '$.login_email', OLD.login_email), v_after = JSON_SET(v_after, '$.login_email', NEW.login_email); END IF;
  IF NOT (NEW.admin_name <=> OLD.admin_name) THEN SET v_before = JSON_SET(v_before, '$.admin_name', OLD.admin_name), v_after = JSON_SET(v_after, '$.admin_name', NEW.admin_name); END IF;
  IF NOT (NEW.department_name <=> OLD.department_name) THEN SET v_before = JSON_SET(v_before, '$.department_name', OLD.department_name), v_after = JSON_SET(v_after, '$.department_name', NEW.department_name); END IF;
  IF NOT (NEW.role_id <=> OLD.role_id) THEN SET v_before = JSON_SET(v_before, '$.role_id', OLD.role_id), v_after = JSON_SET(v_after, '$.role_id', NEW.role_id); END IF;
  IF NOT (NEW.password_hash <=> OLD.password_hash) THEN SET v_before = JSON_SET(v_before, '$.password_hash', IF(OLD.password_hash IS NULL, NULL, '***')), v_after = JSON_SET(v_after, '$.password_hash', IF(NEW.password_hash IS NULL, NULL, '***')); END IF;
  IF NOT (NEW.password_changed_at <=> OLD.password_changed_at) THEN SET v_before = JSON_SET(v_before, '$.password_changed_at', OLD.password_changed_at), v_after = JSON_SET(v_after, '$.password_changed_at', NEW.password_changed_at); END IF;
  IF NOT (NEW.is_password_reset_required <=> OLD.is_password_reset_required) THEN SET v_before = JSON_SET(v_before, '$.is_password_reset_required', OLD.is_password_reset_required), v_after = JSON_SET(v_after, '$.is_password_reset_required', NEW.is_password_reset_required); END IF;
  IF NOT (NEW.temp_password_expires_at <=> OLD.temp_password_expires_at) THEN SET v_before = JSON_SET(v_before, '$.temp_password_expires_at', OLD.temp_password_expires_at), v_after = JSON_SET(v_after, '$.temp_password_expires_at', NEW.temp_password_expires_at); END IF;
  IF NOT (NEW.fail_count <=> OLD.fail_count) THEN SET v_before = JSON_SET(v_before, '$.fail_count', OLD.fail_count), v_after = JSON_SET(v_after, '$.fail_count', NEW.fail_count); END IF;
  IF NOT (NEW.locked_at <=> OLD.locked_at) THEN SET v_before = JSON_SET(v_before, '$.locked_at', OLD.locked_at), v_after = JSON_SET(v_after, '$.locked_at', NEW.locked_at); END IF;
  IF NOT (NEW.last_login_at <=> OLD.last_login_at) THEN SET v_before = JSON_SET(v_before, '$.last_login_at', OLD.last_login_at), v_after = JSON_SET(v_after, '$.last_login_at', NEW.last_login_at); END IF;
  IF NOT (NEW.otp_secret_encrypted <=> OLD.otp_secret_encrypted) THEN SET v_before = JSON_SET(v_before, '$.otp_secret_encrypted', IF(OLD.otp_secret_encrypted IS NULL, NULL, '***')), v_after = JSON_SET(v_after, '$.otp_secret_encrypted', IF(NEW.otp_secret_encrypted IS NULL, NULL, '***')); END IF;
  IF NOT (NEW.otp_registered_at <=> OLD.otp_registered_at) THEN SET v_before = JSON_SET(v_before, '$.otp_registered_at', OLD.otp_registered_at), v_after = JSON_SET(v_after, '$.otp_registered_at', NEW.otp_registered_at); END IF;
  IF NOT (NEW.security_pledge_terms_id <=> OLD.security_pledge_terms_id) THEN SET v_before = JSON_SET(v_before, '$.security_pledge_terms_id', OLD.security_pledge_terms_id), v_after = JSON_SET(v_after, '$.security_pledge_terms_id', NEW.security_pledge_terms_id); END IF;
  IF NOT (NEW.security_pledge_agreed_at <=> OLD.security_pledge_agreed_at) THEN SET v_before = JSON_SET(v_before, '$.security_pledge_agreed_at', OLD.security_pledge_agreed_at), v_after = JSON_SET(v_after, '$.security_pledge_agreed_at', NEW.security_pledge_agreed_at); END IF;
  IF NOT (NEW.status <=> OLD.status) THEN SET v_before = JSON_SET(v_before, '$.status', OLD.status), v_after = JSON_SET(v_after, '$.status', NEW.status); END IF;
  IF NOT (NEW.suspend_reason <=> OLD.suspend_reason) THEN SET v_before = JSON_SET(v_before, '$.suspend_reason', OLD.suspend_reason), v_after = JSON_SET(v_after, '$.suspend_reason', NEW.suspend_reason); END IF;
  IF NOT (NEW.left_at <=> OLD.left_at) THEN SET v_before = JSON_SET(v_before, '$.left_at', OLD.left_at), v_after = JSON_SET(v_after, '$.left_at', NEW.left_at); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 관리자을(를) 바꿀 수 없어요';
  END IF;
  IF NOT (NEW.role_id <=> OLD.role_id) AND @audit_reason IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] 이 변경은 @audit_reason(변경 사유)이 필요해요 (AD-37, X-41)';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.ADMIN', CONCAT_WS(', ', CONCAT('admin_id=', NEW.admin_id)), IF(NOT (NEW.status <=> OLD.status), 'AUDIT_ACTION_TYPE.STATUS_CHANGE', 'AUDIT_ACTION_TYPE.UPDATE'), v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_admin_ad AFTER DELETE ON admin FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('admin_id', OLD.admin_id, 'admin_type', OLD.admin_type, 'system_job_code', OLD.system_job_code, 'login_email', OLD.login_email, 'admin_name', OLD.admin_name, 'department_name', OLD.department_name, 'role_id', OLD.role_id, 'password_hash', IF(OLD.password_hash IS NULL, NULL, '***'), 'password_changed_at', OLD.password_changed_at, 'is_password_reset_required', OLD.is_password_reset_required, 'temp_password_expires_at', OLD.temp_password_expires_at, 'fail_count', OLD.fail_count, 'locked_at', OLD.locked_at, 'last_login_at', OLD.last_login_at, 'otp_secret_encrypted', IF(OLD.otp_secret_encrypted IS NULL, NULL, '***'), 'otp_registered_at', OLD.otp_registered_at, 'security_pledge_terms_id', OLD.security_pledge_terms_id, 'security_pledge_agreed_at', OLD.security_pledge_agreed_at, 'status', OLD.status, 'suspend_reason', OLD.suspend_reason, 'left_at', OLD.left_at);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 관리자을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.ADMIN', CONCAT_WS(', ', CONCAT('admin_id=', OLD.admin_id)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_admin_role_ai AFTER INSERT ON admin_role FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_after = JSON_OBJECT('role_id', NEW.role_id, 'role_code', NEW.role_code, 'role_name', NEW.role_name, 'role_description', NEW.role_description, 'is_super_admin', NEW.is_super_admin, 'is_system_role', NEW.is_system_role, 'status', NEW.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 관리자 역할을(를) 바꿀 수 없어요';
  END IF;
  IF @audit_reason IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] 이 변경은 @audit_reason(변경 사유)이 필요해요 (AD-37, X-41)';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.ADMIN_ROLE', CONCAT_WS(', ', CONCAT('role_id=', NEW.role_id)), 'AUDIT_ACTION_TYPE.CREATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_admin_role_au AFTER UPDATE ON admin_role FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.role_id <=> OLD.role_id) AND (NEW.role_code <=> OLD.role_code) AND (NEW.role_name <=> OLD.role_name) AND (NEW.role_description <=> OLD.role_description) AND (NEW.is_super_admin <=> OLD.is_super_admin) AND (NEW.is_system_role <=> OLD.is_system_role) AND (NEW.status <=> OLD.status)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.role_id <=> OLD.role_id) THEN SET v_before = JSON_SET(v_before, '$.role_id', OLD.role_id), v_after = JSON_SET(v_after, '$.role_id', NEW.role_id); END IF;
  IF NOT (NEW.role_code <=> OLD.role_code) THEN SET v_before = JSON_SET(v_before, '$.role_code', OLD.role_code), v_after = JSON_SET(v_after, '$.role_code', NEW.role_code); END IF;
  IF NOT (NEW.role_name <=> OLD.role_name) THEN SET v_before = JSON_SET(v_before, '$.role_name', OLD.role_name), v_after = JSON_SET(v_after, '$.role_name', NEW.role_name); END IF;
  IF NOT (NEW.role_description <=> OLD.role_description) THEN SET v_before = JSON_SET(v_before, '$.role_description', OLD.role_description), v_after = JSON_SET(v_after, '$.role_description', NEW.role_description); END IF;
  IF NOT (NEW.is_super_admin <=> OLD.is_super_admin) THEN SET v_before = JSON_SET(v_before, '$.is_super_admin', OLD.is_super_admin), v_after = JSON_SET(v_after, '$.is_super_admin', NEW.is_super_admin); END IF;
  IF NOT (NEW.is_system_role <=> OLD.is_system_role) THEN SET v_before = JSON_SET(v_before, '$.is_system_role', OLD.is_system_role), v_after = JSON_SET(v_after, '$.is_system_role', NEW.is_system_role); END IF;
  IF NOT (NEW.status <=> OLD.status) THEN SET v_before = JSON_SET(v_before, '$.status', OLD.status), v_after = JSON_SET(v_after, '$.status', NEW.status); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 관리자 역할을(를) 바꿀 수 없어요';
  END IF;
  IF @audit_reason IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] 이 변경은 @audit_reason(변경 사유)이 필요해요 (AD-37, X-41)';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.ADMIN_ROLE', CONCAT_WS(', ', CONCAT('role_id=', NEW.role_id)), IF(NOT (NEW.status <=> OLD.status), 'AUDIT_ACTION_TYPE.STATUS_CHANGE', 'AUDIT_ACTION_TYPE.UPDATE'), v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_admin_role_ad AFTER DELETE ON admin_role FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('role_id', OLD.role_id, 'role_code', OLD.role_code, 'role_name', OLD.role_name, 'role_description', OLD.role_description, 'is_super_admin', OLD.is_super_admin, 'is_system_role', OLD.is_system_role, 'status', OLD.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 관리자 역할을(를) 바꿀 수 없어요';
  END IF;
  IF @audit_reason IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] 이 변경은 @audit_reason(변경 사유)이 필요해요 (AD-37, X-41)';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.ADMIN_ROLE', CONCAT_WS(', ', CONCAT('role_id=', OLD.role_id)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_admin_role_permission_ai AFTER INSERT ON admin_role_permission FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_after = JSON_OBJECT('role_id', NEW.role_id, 'permission_id', NEW.permission_id, 'start_at', NEW.start_at, 'limit_value', NEW.limit_value, 'status', NEW.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 역할 권한을(를) 바꿀 수 없어요';
  END IF;
  IF @audit_reason IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] 이 변경은 @audit_reason(변경 사유)이 필요해요 (AD-37, X-41)';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.ADMIN_ROLE_PERMISSION', CONCAT_WS(', ', CONCAT('role_id=', NEW.role_id), CONCAT('permission_id=', NEW.permission_id), CONCAT('start_at=', NEW.start_at)), 'AUDIT_ACTION_TYPE.CREATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_admin_role_permission_au AFTER UPDATE ON admin_role_permission FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.role_id <=> OLD.role_id) AND (NEW.permission_id <=> OLD.permission_id) AND (NEW.start_at <=> OLD.start_at) AND (NEW.limit_value <=> OLD.limit_value) AND (NEW.status <=> OLD.status)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.role_id <=> OLD.role_id) THEN SET v_before = JSON_SET(v_before, '$.role_id', OLD.role_id), v_after = JSON_SET(v_after, '$.role_id', NEW.role_id); END IF;
  IF NOT (NEW.permission_id <=> OLD.permission_id) THEN SET v_before = JSON_SET(v_before, '$.permission_id', OLD.permission_id), v_after = JSON_SET(v_after, '$.permission_id', NEW.permission_id); END IF;
  IF NOT (NEW.start_at <=> OLD.start_at) THEN SET v_before = JSON_SET(v_before, '$.start_at', OLD.start_at), v_after = JSON_SET(v_after, '$.start_at', NEW.start_at); END IF;
  IF NOT (NEW.limit_value <=> OLD.limit_value) THEN SET v_before = JSON_SET(v_before, '$.limit_value', OLD.limit_value), v_after = JSON_SET(v_after, '$.limit_value', NEW.limit_value); END IF;
  IF NOT (NEW.status <=> OLD.status) THEN SET v_before = JSON_SET(v_before, '$.status', OLD.status), v_after = JSON_SET(v_after, '$.status', NEW.status); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 역할 권한을(를) 바꿀 수 없어요';
  END IF;
  IF @audit_reason IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] 이 변경은 @audit_reason(변경 사유)이 필요해요 (AD-37, X-41)';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.ADMIN_ROLE_PERMISSION', CONCAT_WS(', ', CONCAT('role_id=', NEW.role_id), CONCAT('permission_id=', NEW.permission_id), CONCAT('start_at=', NEW.start_at)), IF(NOT (NEW.status <=> OLD.status), 'AUDIT_ACTION_TYPE.STATUS_CHANGE', 'AUDIT_ACTION_TYPE.UPDATE'), v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_admin_role_permission_ad AFTER DELETE ON admin_role_permission FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('role_id', OLD.role_id, 'permission_id', OLD.permission_id, 'start_at', OLD.start_at, 'limit_value', OLD.limit_value, 'status', OLD.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 역할 권한을(를) 바꿀 수 없어요';
  END IF;
  IF @audit_reason IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] 이 변경은 @audit_reason(변경 사유)이 필요해요 (AD-37, X-41)';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.ADMIN_ROLE_PERMISSION', CONCAT_WS(', ', CONCAT('role_id=', OLD.role_id), CONCAT('permission_id=', OLD.permission_id), CONCAT('start_at=', OLD.start_at)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_product_ai AFTER INSERT ON product FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_after = JSON_OBJECT('product_id', NEW.product_id, 'product_code', NEW.product_code, 'product_name', NEW.product_name, 'category_id', NEW.category_id, 'season_year', NEW.season_year, 'season_term', NEW.season_term, 'size_group_id', NEW.size_group_id, 'notice_category_code', NEW.notice_category_code, 'product_description', NEW.product_description, 'sale_start_at', NEW.sale_start_at, 'max_order_quantity', NEW.max_order_quantity, 'is_returnable', NEW.is_returnable, 'return_limit_reason', NEW.return_limit_reason, 'status', NEW.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 상품을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.PRODUCT', CONCAT_WS(', ', CONCAT('product_id=', NEW.product_id)), 'AUDIT_ACTION_TYPE.CREATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_product_au AFTER UPDATE ON product FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.product_id <=> OLD.product_id) AND (NEW.product_code <=> OLD.product_code) AND (NEW.product_name <=> OLD.product_name) AND (NEW.category_id <=> OLD.category_id) AND (NEW.season_year <=> OLD.season_year) AND (NEW.season_term <=> OLD.season_term) AND (NEW.size_group_id <=> OLD.size_group_id) AND (NEW.notice_category_code <=> OLD.notice_category_code) AND (NEW.product_description <=> OLD.product_description) AND (NEW.sale_start_at <=> OLD.sale_start_at) AND (NEW.max_order_quantity <=> OLD.max_order_quantity) AND (NEW.is_returnable <=> OLD.is_returnable) AND (NEW.return_limit_reason <=> OLD.return_limit_reason) AND (NEW.status <=> OLD.status)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.product_id <=> OLD.product_id) THEN SET v_before = JSON_SET(v_before, '$.product_id', OLD.product_id), v_after = JSON_SET(v_after, '$.product_id', NEW.product_id); END IF;
  IF NOT (NEW.product_code <=> OLD.product_code) THEN SET v_before = JSON_SET(v_before, '$.product_code', OLD.product_code), v_after = JSON_SET(v_after, '$.product_code', NEW.product_code); END IF;
  IF NOT (NEW.product_name <=> OLD.product_name) THEN SET v_before = JSON_SET(v_before, '$.product_name', OLD.product_name), v_after = JSON_SET(v_after, '$.product_name', NEW.product_name); END IF;
  IF NOT (NEW.category_id <=> OLD.category_id) THEN SET v_before = JSON_SET(v_before, '$.category_id', OLD.category_id), v_after = JSON_SET(v_after, '$.category_id', NEW.category_id); END IF;
  IF NOT (NEW.season_year <=> OLD.season_year) THEN SET v_before = JSON_SET(v_before, '$.season_year', OLD.season_year), v_after = JSON_SET(v_after, '$.season_year', NEW.season_year); END IF;
  IF NOT (NEW.season_term <=> OLD.season_term) THEN SET v_before = JSON_SET(v_before, '$.season_term', OLD.season_term), v_after = JSON_SET(v_after, '$.season_term', NEW.season_term); END IF;
  IF NOT (NEW.size_group_id <=> OLD.size_group_id) THEN SET v_before = JSON_SET(v_before, '$.size_group_id', OLD.size_group_id), v_after = JSON_SET(v_after, '$.size_group_id', NEW.size_group_id); END IF;
  IF NOT (NEW.notice_category_code <=> OLD.notice_category_code) THEN SET v_before = JSON_SET(v_before, '$.notice_category_code', OLD.notice_category_code), v_after = JSON_SET(v_after, '$.notice_category_code', NEW.notice_category_code); END IF;
  IF NOT (NEW.product_description <=> OLD.product_description) THEN SET v_before = JSON_SET(v_before, '$.product_description', OLD.product_description), v_after = JSON_SET(v_after, '$.product_description', NEW.product_description); END IF;
  IF NOT (NEW.sale_start_at <=> OLD.sale_start_at) THEN SET v_before = JSON_SET(v_before, '$.sale_start_at', OLD.sale_start_at), v_after = JSON_SET(v_after, '$.sale_start_at', NEW.sale_start_at); END IF;
  IF NOT (NEW.max_order_quantity <=> OLD.max_order_quantity) THEN SET v_before = JSON_SET(v_before, '$.max_order_quantity', OLD.max_order_quantity), v_after = JSON_SET(v_after, '$.max_order_quantity', NEW.max_order_quantity); END IF;
  IF NOT (NEW.is_returnable <=> OLD.is_returnable) THEN SET v_before = JSON_SET(v_before, '$.is_returnable', OLD.is_returnable), v_after = JSON_SET(v_after, '$.is_returnable', NEW.is_returnable); END IF;
  IF NOT (NEW.return_limit_reason <=> OLD.return_limit_reason) THEN SET v_before = JSON_SET(v_before, '$.return_limit_reason', OLD.return_limit_reason), v_after = JSON_SET(v_after, '$.return_limit_reason', NEW.return_limit_reason); END IF;
  IF NOT (NEW.status <=> OLD.status) THEN SET v_before = JSON_SET(v_before, '$.status', OLD.status), v_after = JSON_SET(v_after, '$.status', NEW.status); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 상품을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.PRODUCT', CONCAT_WS(', ', CONCAT('product_id=', NEW.product_id)), IF(NOT (NEW.status <=> OLD.status), 'AUDIT_ACTION_TYPE.STATUS_CHANGE', 'AUDIT_ACTION_TYPE.UPDATE'), v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_product_ad AFTER DELETE ON product FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('product_id', OLD.product_id, 'product_code', OLD.product_code, 'product_name', OLD.product_name, 'category_id', OLD.category_id, 'season_year', OLD.season_year, 'season_term', OLD.season_term, 'size_group_id', OLD.size_group_id, 'notice_category_code', OLD.notice_category_code, 'product_description', OLD.product_description, 'sale_start_at', OLD.sale_start_at, 'max_order_quantity', OLD.max_order_quantity, 'is_returnable', OLD.is_returnable, 'return_limit_reason', OLD.return_limit_reason, 'status', OLD.status);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 상품을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.PRODUCT', CONCAT_WS(', ', CONCAT('product_id=', OLD.product_id)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_product_price_ai AFTER INSERT ON product_price FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_after = JSON_OBJECT('product_id', NEW.product_id, 'start_at', NEW.start_at, 'list_price', NEW.list_price, 'price_reason', NEW.price_reason, 'status', NEW.status, 'price_confirmed_by_id', NEW.price_confirmed_by_id);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 상품 가격을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.PRODUCT_PRICE', CONCAT_WS(', ', CONCAT('product_id=', NEW.product_id), CONCAT('start_at=', NEW.start_at)), 'AUDIT_ACTION_TYPE.CREATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_product_price_au AFTER UPDATE ON product_price FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.product_id <=> OLD.product_id) AND (NEW.start_at <=> OLD.start_at) AND (NEW.list_price <=> OLD.list_price) AND (NEW.price_reason <=> OLD.price_reason) AND (NEW.status <=> OLD.status) AND (NEW.price_confirmed_by_id <=> OLD.price_confirmed_by_id)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.product_id <=> OLD.product_id) THEN SET v_before = JSON_SET(v_before, '$.product_id', OLD.product_id), v_after = JSON_SET(v_after, '$.product_id', NEW.product_id); END IF;
  IF NOT (NEW.start_at <=> OLD.start_at) THEN SET v_before = JSON_SET(v_before, '$.start_at', OLD.start_at), v_after = JSON_SET(v_after, '$.start_at', NEW.start_at); END IF;
  IF NOT (NEW.list_price <=> OLD.list_price) THEN SET v_before = JSON_SET(v_before, '$.list_price', OLD.list_price), v_after = JSON_SET(v_after, '$.list_price', NEW.list_price); END IF;
  IF NOT (NEW.price_reason <=> OLD.price_reason) THEN SET v_before = JSON_SET(v_before, '$.price_reason', OLD.price_reason), v_after = JSON_SET(v_after, '$.price_reason', NEW.price_reason); END IF;
  IF NOT (NEW.status <=> OLD.status) THEN SET v_before = JSON_SET(v_before, '$.status', OLD.status), v_after = JSON_SET(v_after, '$.status', NEW.status); END IF;
  IF NOT (NEW.price_confirmed_by_id <=> OLD.price_confirmed_by_id) THEN SET v_before = JSON_SET(v_before, '$.price_confirmed_by_id', OLD.price_confirmed_by_id), v_after = JSON_SET(v_after, '$.price_confirmed_by_id', NEW.price_confirmed_by_id); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 상품 가격을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.PRODUCT_PRICE', CONCAT_WS(', ', CONCAT('product_id=', NEW.product_id), CONCAT('start_at=', NEW.start_at)), IF(NOT (NEW.status <=> OLD.status), 'AUDIT_ACTION_TYPE.STATUS_CHANGE', 'AUDIT_ACTION_TYPE.UPDATE'), v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_product_price_ad AFTER DELETE ON product_price FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('product_id', OLD.product_id, 'start_at', OLD.start_at, 'list_price', OLD.list_price, 'price_reason', OLD.price_reason, 'status', OLD.status, 'price_confirmed_by_id', OLD.price_confirmed_by_id);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 상품 가격을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.PRODUCT_PRICE', CONCAT_WS(', ', CONCAT('product_id=', OLD.product_id), CONCAT('start_at=', OLD.start_at)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_product_info_notice_ai AFTER INSERT ON product_info_notice FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_after = JSON_OBJECT('product_id', NEW.product_id, 'notice_item_id', NEW.notice_item_id, 'notice_category_code', NEW.notice_category_code, 'notice_value', NEW.notice_value);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 상품정보제공고시 내용을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.PRODUCT_INFO_NOTICE', CONCAT_WS(', ', CONCAT('product_id=', NEW.product_id), CONCAT('notice_item_id=', NEW.notice_item_id)), 'AUDIT_ACTION_TYPE.CREATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_product_info_notice_au AFTER UPDATE ON product_info_notice FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.product_id <=> OLD.product_id) AND (NEW.notice_item_id <=> OLD.notice_item_id) AND (NEW.notice_category_code <=> OLD.notice_category_code) AND (NEW.notice_value <=> OLD.notice_value)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.product_id <=> OLD.product_id) THEN SET v_before = JSON_SET(v_before, '$.product_id', OLD.product_id), v_after = JSON_SET(v_after, '$.product_id', NEW.product_id); END IF;
  IF NOT (NEW.notice_item_id <=> OLD.notice_item_id) THEN SET v_before = JSON_SET(v_before, '$.notice_item_id', OLD.notice_item_id), v_after = JSON_SET(v_after, '$.notice_item_id', NEW.notice_item_id); END IF;
  IF NOT (NEW.notice_category_code <=> OLD.notice_category_code) THEN SET v_before = JSON_SET(v_before, '$.notice_category_code', OLD.notice_category_code), v_after = JSON_SET(v_after, '$.notice_category_code', NEW.notice_category_code); END IF;
  IF NOT (NEW.notice_value <=> OLD.notice_value) THEN SET v_before = JSON_SET(v_before, '$.notice_value', OLD.notice_value), v_after = JSON_SET(v_after, '$.notice_value', NEW.notice_value); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 상품정보제공고시 내용을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.PRODUCT_INFO_NOTICE', CONCAT_WS(', ', CONCAT('product_id=', NEW.product_id), CONCAT('notice_item_id=', NEW.notice_item_id)), 'AUDIT_ACTION_TYPE.UPDATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_product_info_notice_ad AFTER DELETE ON product_info_notice FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('product_id', OLD.product_id, 'notice_item_id', OLD.notice_item_id, 'notice_category_code', OLD.notice_category_code, 'notice_value', OLD.notice_value);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 상품정보제공고시 내용을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.PRODUCT_INFO_NOTICE', CONCAT_WS(', ', CONCAT('product_id=', OLD.product_id), CONCAT('notice_item_id=', OLD.notice_item_id)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_product_media_ai AFTER INSERT ON product_media FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_after = JSON_OBJECT('product_id', NEW.product_id, 'media_seq', NEW.media_seq, 'product_color_id', NEW.product_color_id, 'media_url', NEW.media_url, 'alt_text', NEW.alt_text, 'display_order', NEW.display_order);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 상품 미디어을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.PRODUCT_MEDIA', CONCAT_WS(', ', CONCAT('product_id=', NEW.product_id), CONCAT('media_seq=', NEW.media_seq)), 'AUDIT_ACTION_TYPE.CREATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

CREATE TRIGGER trg_t25_product_media_au AFTER UPDATE ON product_media FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요
  IF NOT ((NEW.product_id <=> OLD.product_id) AND (NEW.media_seq <=> OLD.media_seq) AND (NEW.product_color_id <=> OLD.product_color_id) AND (NEW.media_url <=> OLD.media_url) AND (NEW.alt_text <=> OLD.alt_text) AND (NEW.display_order <=> OLD.display_order)) THEN
  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();
  IF NOT (NEW.product_id <=> OLD.product_id) THEN SET v_before = JSON_SET(v_before, '$.product_id', OLD.product_id), v_after = JSON_SET(v_after, '$.product_id', NEW.product_id); END IF;
  IF NOT (NEW.media_seq <=> OLD.media_seq) THEN SET v_before = JSON_SET(v_before, '$.media_seq', OLD.media_seq), v_after = JSON_SET(v_after, '$.media_seq', NEW.media_seq); END IF;
  IF NOT (NEW.product_color_id <=> OLD.product_color_id) THEN SET v_before = JSON_SET(v_before, '$.product_color_id', OLD.product_color_id), v_after = JSON_SET(v_after, '$.product_color_id', NEW.product_color_id); END IF;
  IF NOT (NEW.media_url <=> OLD.media_url) THEN SET v_before = JSON_SET(v_before, '$.media_url', OLD.media_url), v_after = JSON_SET(v_after, '$.media_url', NEW.media_url); END IF;
  IF NOT (NEW.alt_text <=> OLD.alt_text) THEN SET v_before = JSON_SET(v_before, '$.alt_text', OLD.alt_text), v_after = JSON_SET(v_after, '$.alt_text', NEW.alt_text); END IF;
  IF NOT (NEW.display_order <=> OLD.display_order) THEN SET v_before = JSON_SET(v_before, '$.display_order', OLD.display_order), v_after = JSON_SET(v_after, '$.display_order', NEW.display_order); END IF;
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 상품 미디어을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.PRODUCT_MEDIA', CONCAT_WS(', ', CONCAT('product_id=', NEW.product_id), CONCAT('media_seq=', NEW.media_seq)), 'AUDIT_ACTION_TYPE.UPDATE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(NEW.updated_by, CONCAT('ADMIN:', v_admin)));
  END IF;
END$$

CREATE TRIGGER trg_t25_product_media_ad AFTER DELETE ON product_media FOR EACH ROW
BEGIN
  DECLARE v_before JSON DEFAULT NULL;
  DECLARE v_after JSON DEFAULT NULL;
  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;
  SET v_before = JSON_OBJECT('product_id', OLD.product_id, 'media_seq', OLD.media_seq, 'product_color_id', OLD.product_color_id, 'media_url', OLD.media_url, 'alt_text', OLD.alt_text, 'display_order', OLD.display_order);
  IF v_admin IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 상품 미디어을(를) 바꿀 수 없어요';
  END IF;
  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)
  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.PRODUCT_MEDIA', CONCAT_WS(', ', CONCAT('product_id=', OLD.product_id), CONCAT('media_seq=', OLD.media_seq)), 'AUDIT_ACTION_TYPE.DELETE', v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)), IFNULL(OLD.updated_by, CONCAT('ADMIN:', v_admin)));
END$$

DELIMITER ;
