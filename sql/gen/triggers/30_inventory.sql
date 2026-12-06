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
