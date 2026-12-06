-- =====================================================================
-- V27 클레임 사유: 반품·교환 (2026-12-06, 반품·교환 단계)
--   고객 사유 3개(배송 완료 + 7일, 반품 배송비 고객 부담) + 판매자 사유 3개(받은 날 3개월·안 날 30일, 회사 부담, 사진 필수)
--   + 관리자 판정 전용 1개(검수에서 고객 훼손을 확인해 거절할 때 확정 사유로 써요)
--   교환은 "사이즈가 맞지 않아요"(주문 상품당 1회 무료)와 판매자 사유만 돼요(축소 설계: 유료 교환 없음)
-- ⚠️ 검증 필요: 신청 기한(전자상거래법 17조), 귀책·배송비 부담은 데모 기준
-- 이 파일은 백엔드에만 있어요 (sql/ 설계 복사본에도 옮겨야 해요: backend/README.md)
-- =====================================================================
SET NAMES utf8mb4;

SELECT admin_id INTO @admin_id FROM admin WHERE system_job_code = 'SYSTEM';   -- T25 감사 로그의 처리 관리자
SET @by = CONCAT('ADMIN:', @admin_id);

INSERT INTO claim_reason (claim_reason_code, claim_reason_name, applicable_action_type, fault_type, deadline_type, return_fee_bearer_type,
                          is_photo_required, is_customer_selectable, display_order, created_by, updated_by) VALUES
  ('SIZE_MISFIT',     '사이즈가 맞지 않아요',         'CLAIM_ACTION_TYPE.RETURN_EXCHANGE', 'FAULT_TYPE.CUSTOMER', 'CLAIM_DEADLINE_TYPE.DELIVERED_7D',  'FEE_BEARER_TYPE.CUSTOMER', 0, 1, 10, @by, @by),
  ('CHANGE_MIND',     '단순 변심(마음이 바뀌었어요)', 'CLAIM_ACTION_TYPE.RETURN_EXCHANGE', 'FAULT_TYPE.CUSTOMER', 'CLAIM_DEADLINE_TYPE.DELIVERED_7D',  'FEE_BEARER_TYPE.CUSTOMER', 0, 1, 11, @by, @by),
  ('COLOR_DIFF',      '색상·느낌이 생각과 달라요',    'CLAIM_ACTION_TYPE.RETURN_EXCHANGE', 'FAULT_TYPE.CUSTOMER', 'CLAIM_DEADLINE_TYPE.DELIVERED_7D',  'FEE_BEARER_TYPE.CUSTOMER', 0, 1, 12, @by, @by),
  ('DEFECT',          '상품에 불량·하자가 있어요',    'CLAIM_ACTION_TYPE.RETURN_EXCHANGE', 'FAULT_TYPE.SELLER',   'CLAIM_DEADLINE_TYPE.SELLER_3M_30D', 'FEE_BEARER_TYPE.COMPANY',  1, 1, 20, @by, @by),
  ('WRONG_DELIVERY',  '주문과 다른 상품이 왔어요',    'CLAIM_ACTION_TYPE.RETURN_EXCHANGE', 'FAULT_TYPE.SELLER',   'CLAIM_DEADLINE_TYPE.SELLER_3M_30D', 'FEE_BEARER_TYPE.COMPANY',  1, 1, 21, @by, @by),
  ('INFO_MISMATCH',   '상품 정보와 실제가 달라요',    'CLAIM_ACTION_TYPE.RETURN_EXCHANGE', 'FAULT_TYPE.SELLER',   'CLAIM_DEADLINE_TYPE.SELLER_3M_30D', 'FEE_BEARER_TYPE.COMPANY',  1, 1, 22, @by, @by),
  ('CUSTOMER_DAMAGE', '고객 사용·훼손 확인(검수)',    'CLAIM_ACTION_TYPE.RETURN_EXCHANGE', 'FAULT_TYPE.CUSTOMER', 'CLAIM_DEADLINE_TYPE.DELIVERED_7D',  'FEE_BEARER_TYPE.CUSTOMER', 0, 0, 30, @by, @by);

SET @by = NULL, @admin_id = NULL;
