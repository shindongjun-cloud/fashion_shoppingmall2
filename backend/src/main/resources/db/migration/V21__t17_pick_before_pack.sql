-- =====================================================================
-- V21 재고 T17 보강: 포장 완료 전 모든 출고 상품 피킹 필수 (IV-86) (2026-12-05, 관리자 배송중 처리)
-- 축소 설계에서 IV-86은 "그대로 유지(트리거 T17)"인데 V14의 T17에 이 검사가 빠져 있었어요.
-- V14(트리거 복사본)는 이미 적용된 파일이라 고치지 않고, 삽입 전 트리거만 다시 만들어요.
-- 나머지 내용은 V14의 trg_t17_shipment_bu와 같아요.
-- =====================================================================
SET NAMES utf8mb4;
DELIMITER $$

DROP TRIGGER IF EXISTS trg_t17_shipment_bu$$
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

DELIMITER ;
