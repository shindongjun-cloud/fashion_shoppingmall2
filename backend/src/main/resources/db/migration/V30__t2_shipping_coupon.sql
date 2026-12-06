-- =====================================================================
-- V30 주문 T2 보강: 배송비 쿠폰 (2026-12-06, 배송비 쿠폰을 주문서에 붙이며 발견)
--   V14의 결제 완료 관문은 쿠폰 사용 금액을 종류 구분 없이 모두 더해 "주문 쿠폰 할인"과 비교했어요.
--   배송비 쿠폰을 쓰면 그 금액은 orders.shipping_discount_amount에 들어가므로 합이 맞지 않아 결제 완료가 거절돼요.
--   → 주문 쿠폰 합 = 주문 쿠폰 할인, 배송비 쿠폰 합 = 배송비 할인으로 나눠 비교해요. 나머지는 V14와 같아요.
-- 이 파일은 백엔드에만 있어요 (sql/ 설계 복사본 T2에도 옮겨야 해요: backend/README.md)
-- =====================================================================
SET NAMES utf8mb4;
DELIMITER $$

DROP TRIGGER IF EXISTS trg_t2_orders_paid_gate$$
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

DELIMITER ;
