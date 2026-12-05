-- =====================================================================
-- V20 주문 상품 상태 변경 사유: 출고 취소 (2026-12-05, 관리자 주문 관리)
-- 출고 지시를 취소하면 주문 상품이 "상품 준비 중 → 결제 완료"로 돌아가요 (T3가 허용하는 흐름).
-- 그 이력의 사유 코드가 없어서 추가해요. V15(공통 코드)는 이미 적용된 파일이라 고치지 않아요.
-- =====================================================================
SET NAMES utf8mb4;

INSERT INTO common_code
  (code_id, code_group_id, code_value, admin_code_name, customer_code_name, code_description, display_order, setting_value, created_by, updated_by)
VALUES
('ORDER_ITEM_STATUS_REASON_TYPE.SHIPMENT_CANCEL','ORDER_ITEM_STATUS_REASON_TYPE','SHIPMENT_CANCEL','출고 취소',NULL,
 '출고 지시를 취소해 상품 준비 중 → 결제 완료로 되돌림. 사유 상세 필수',35,NULL,'SYSTEM:INSTALL','SYSTEM:INSTALL');
