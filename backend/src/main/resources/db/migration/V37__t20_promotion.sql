-- =====================================================================
-- V37 혜택 T20 보강: 할인 행사 고정·겹침 막기 (2026-12-17, 할인 행사 구현)
--   축소 설계 07-benefit "T20 할인 행사·쿠폰 정책 고정", "같은 시각에 상품당 확정 행사 1개(T20)"인데
--   V14 트리거에는 쿠폰 정책 부분만 있었어요. 할인 행사 부분을 더해요.
--   - 확정 뒤에는 조건(할인·기간·대상 고객 등)을 못 고쳐요. 끝 시각은 앞당기기(조기 종료)만
--   - 상태 흐름: 작성 중 → 승인 대기 / 확정 / 취소, 승인 대기 → 작성 중(반려) / 확정 / 취소, 확정 → 조기 종료 / 취소. 조기 종료·취소는 끝
--   - 확정 행사의 대상 상품은 지우지 않고 "제외"로만 바꿔요(판매된 주문의 근거). 제외를 다시 적용으로 되돌리지 않아요
--   - 같은 상품에 기간이 겹치는 확정 행사는 1개만
-- sql/gen/triggers/40_benefit_refund_agent_admin.sql 원본에도 같은 글자로 넣었어요.
-- =====================================================================
SET NAMES utf8mb4;
DELIMITER $$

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

DELIMITER ;
