-- =====================================================================
-- V24 클레임 사유: 결제 후 취소 2가지 (2026-12-05, 관리자 결제 전액 취소)
--   클레임 사유 기준(claim_reason)이 비어 있어서 결제 후 취소에 쓸 사유만 먼저 넣어요.
--   반품·교환 사유(사이즈, 불량, 오배송 …)는 반품 단계에서 넣어요.
-- ⚠️ 검증 필요: 귀책·배송비 부담은 데모 기준. 출고 전 취소라 반품 배송비는 생기지 않아요
-- 이 파일은 백엔드에만 있어요
-- =====================================================================
SET NAMES utf8mb4;

SELECT admin_id INTO @admin_id FROM admin WHERE system_job_code = 'SYSTEM';   -- T25 감사 로그의 처리 관리자
SET @by = CONCAT('ADMIN:', @admin_id);

INSERT INTO claim_reason (claim_reason_code, claim_reason_name, applicable_action_type, fault_type, deadline_type, return_fee_bearer_type,
                          is_photo_required, is_customer_selectable, display_order, created_by, updated_by) VALUES
  ('CUSTOMER_CANCEL', '고객 요청으로 취소', 'CLAIM_ACTION_TYPE.CANCEL', 'FAULT_TYPE.CUSTOMER', 'CLAIM_DEADLINE_TYPE.NONE', 'FEE_BEARER_TYPE.CUSTOMER', 0, 1, 1, @by, @by),
  ('SELLER_CANCEL',   '판매자 사정으로 취소(재고·상품 문제)', 'CLAIM_ACTION_TYPE.CANCEL', 'FAULT_TYPE.SELLER', 'CLAIM_DEADLINE_TYPE.NONE', 'FEE_BEARER_TYPE.COMPANY', 0, 0, 2, @by, @by);

SET @by = NULL, @admin_id = NULL;
