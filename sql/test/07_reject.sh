#!/bin/bash
# 시험 7: 막아야 할 쓰기가 실제로 거부되는지 (각각 트랜잭션 안에서 실행 후 되돌림)
# 결과: "거부 ✓" = 기대대로 막힘, "통과 ✗" = 막혀야 하는데 들어감
M="docker exec -i shop-mysql-test mysql -uroot -plocaltest shop"
run() {
  local name="$1" sql="$2"
  out=$(printf "SET NAMES utf8mb4;\nSTART TRANSACTION;\n%s;\nROLLBACK;\n" "$sql" | $M 2>&1 | grep -v Warning)
  if echo "$out" | grep -q "^ERROR"; then
    msg=$(echo "$out" | grep "^ERROR" | sed -E 's/^ERROR [0-9]+ \([0-9A-Z]+\) at line [0-9]+: //' | cut -c1-110)
    printf "거부 ✓ | %s | %s\n" "$name" "$msg"
  else
    printf "통과 ✗ | %s | 막히지 않음\n" "$name"
  fi
}
run "다른 그룹 코드(주문 상품 상태에 결제 상태)" "UPDATE order_item SET status='PAYMENT_STATUS.DONE' WHERE order_id=1"
run "없는 코드값" "UPDATE orders SET status='ORDER_STATUS.WHATEVER' WHERE order_id=2"
run "음수 입고 수량" "INSERT INTO receipt_item (receipt_id, receipt_item_seq, sku_id, received_quantity, normal_quantity, created_by, updated_by) VALUES (2, 2, 2, -1, -1, 'ADMIN:1', 'ADMIN:1')"
run "재고 원장 수정" "UPDATE stock_ledger SET change_quantity = 100 WHERE stock_ledger_id = 1"
run "재고 원장 삭제" "DELETE FROM stock_ledger WHERE stock_ledger_id = 1"
run "잔고 예약 > 실재고 (직접 수정)" "UPDATE stock_balance SET reserved_quantity = 5 WHERE sku_id = 2"
run "결제 없이 주문 결제 완료" "SET @order_reason_type='PAYMENT_APPROVED'; UPDATE orders SET status='ORDER_STATUS.PAID', paid_at=NOW(3), updated_by='SYSTEM:X' WHERE order_id=2"
run "결제 금액 ≠ 주문 금액" "INSERT INTO payment (order_id, pg_order_no, pg_order_name, confirm_idempotency_key, pg_merchant_code, method_type, payment_terms_agreed_at, request_amount, cancelable_amount, created_by, updated_by) VALUES (2, 'PGORDER0002', 'x', UUID(), 'tosstest', 'PAYMENT_METHOD_TYPE.CARD', NOW(3), 1000, 1000, 'CUSTOMER:1', 'CUSTOMER:1')"
run "결제 완료된 주문에 다시 결제" "INSERT INTO payment (order_id, pg_order_no, pg_order_name, confirm_idempotency_key, pg_merchant_code, method_type, payment_terms_agreed_at, request_amount, cancelable_amount, created_by, updated_by) VALUES (1, 'PGORDER0003', 'x', UUID(), 'tosstest', 'PAYMENT_METHOD_TYPE.CARD', NOW(3), 32000, 32000, 'CUSTOMER:1', 'CUSTOMER:1')"
run "취소 가능 금액보다 큰 결제 취소" "INSERT INTO payment_cancel (payment_id, cancel_amount, refund_method_type, cancel_reason_type, cancel_reason, cancel_idempotency_key, requested_by_type, requested_by_id, created_by, updated_by) VALUES (1, 99999, 'REFUND_METHOD_TYPE.PG_CANCEL', 'CANCEL_REASON_TYPE.ADMIN', 'x', UUID(), 'PAYMENT_ACTOR_TYPE.ADMIN', 1, 'ADMIN:1', 'ADMIN:1')"
run "결제 금액 칸 직접 수정" "UPDATE payment SET canceled_total_amount = 1000 WHERE payment_id = 1"
run "상태 사유 없이 주문 상태 변경" "UPDATE orders SET status='ORDER_STATUS.CANCELED', updated_by='SYSTEM:X' WHERE order_id=3"
run "주문 상품 상태 역행(배송 완료 → 결제 완료)" "SET @item_reason_type='PAID'; UPDATE order_item SET status='ORDER_ITEM_STATUS.PAID' WHERE order_id=1"
run "회원 상태 직접 수정(이력 없이)" "UPDATE member SET status='MEMBER_STATUS.SUSPENDED' WHERE member_id=1"
run "확정된 가격 수정" "SET @admin_id=1; UPDATE product_price SET list_price = 1000 WHERE product_id = 1"
run "@admin_id 없이 상품 수정(감사 로그)" "UPDATE product SET product_name = '이름 변경' WHERE product_id = 1"
run "송장 없이 집하" "SET @admin_id=1; INSERT INTO shipment (shipment_no, order_id, shipment_type, ship_from_location_id, created_by, updated_by) VALUES ('SH-9', 1, 'DELIVERY_TYPE.NORMAL', 1, 'ADMIN:1', 'ADMIN:1'); INSERT INTO delivery (delivery_no, order_id, shipment_id, address_version, delivery_type, created_by, updated_by) VALUES ('DL-9', 1, LAST_INSERT_ID(), 1, 'DELIVERY_TYPE.NORMAL', 'ADMIN:1', 'ADMIN:1'); UPDATE delivery SET status='DELIVERY_STATUS.PICKED_UP' WHERE delivery_no='DL-9'"
run "배송 구분 ≠ 출고 구분" "INSERT INTO delivery (delivery_no, order_id, shipment_id, address_version, delivery_type, original_delivery_id, created_by, updated_by) VALUES ('DL-8', 1, 1, 1, 'DELIVERY_TYPE.RESEND', 1, 'ADMIN:1', 'ADMIN:1')"
run "같은 주문에 같은 상품 리뷰 2개" "INSERT INTO review (order_id, order_item_seq, product_id, member_id, sku_id, size_feel_type, rating, review_content, created_by, updated_by) VALUES (1,1,1,1,1,'SIZE_FEEL_TYPE.TRUE_TO_SIZE',5,'아주 좋아요 잘 맞아요','CUSTOMER:1','CUSTOMER:1'),(1,1,1,1,1,'SIZE_FEEL_TYPE.TRUE_TO_SIZE',4,'두 번째 리뷰입니다요','CUSTOMER:1','CUSTOMER:1')"
run "별점 6점" "INSERT INTO review (order_id, order_item_seq, product_id, member_id, sku_id, size_feel_type, rating, review_content, created_by, updated_by) VALUES (1,1,1,1,1,'SIZE_FEEL_TYPE.TRUE_TO_SIZE',6,'아주 좋아요 잘 맞아요','CUSTOMER:1','CUSTOMER:1')"
run "가격 작성자 = 확정자" "SET @admin_id=1; INSERT INTO product_price (product_id, start_at, list_price, status, price_confirmed_by_id, created_by, updated_by) VALUES (1, NOW(3) + INTERVAL 1 DAY, 19000, 'PRICE_STATUS.CONFIRMED', 1, 'ADMIN:1', 'ADMIN:1')"
run "다른 그룹 코드(트리거 없는 테이블: 컬러 상태에 주문 상태)" "SET @admin_id=1; INSERT INTO color (color_code, color_name, color_hex, status, created_by, updated_by) VALUES ('WH', '화이트', '#FFFFFF', 'ORDER_STATUS.PAID', 'ADMIN:1', 'ADMIN:1')"
run "없는 코드값(트리거 없는 테이블)" "SET @admin_id=1; INSERT INTO color (color_code, color_name, color_hex, status, created_by, updated_by) VALUES ('WH', '화이트', '#FFFFFF', 'USE_STATUS.WHATEVER', 'ADMIN:1', 'ADMIN:1')"
