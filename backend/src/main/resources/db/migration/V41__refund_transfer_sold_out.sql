-- =====================================================================
-- V41 환불 직접 송금·판매 후 품절·신청 없는 반품 기준값 (2026-12-23, 설계 08·10)
--   1) 권한: 직접 송금 실행(refund.transfer), 직접 송금 승인(refund.transfer_approve, 승인 권한 → 한도 = 1회 최대 금액)
--      실행자와 승인자는 다른 사람이어야 해요(RF-115). 처음엔 최고 관리자·재무에게 줘요
--   2) 클레임 사유: 판매 후 품절 취소(시스템 전용, 판매자 귀책), 신청 없는 반품(시스템 전용, 고객 귀책)
-- ⚠️ 검증 필요: 송금 한도 1,000,000원은 데모 값이에요
-- 이 파일은 백엔드에만 있어요
-- =====================================================================
SET NAMES utf8mb4;

SELECT admin_id INTO @admin_id FROM admin WHERE system_job_code = 'SYSTEM';
SET @by = CONCAT('ADMIN:', @admin_id);
SET @audit_reason = 'V41 직접 송금 권한 넣기';

INSERT INTO admin_permission (permission_code, permission_name, permission_group_type, is_approval_permission, limit_unit_type,
                              is_privacy_permission, permission_description, created_by, updated_by) VALUES
  ('refund.transfer',         '직접 송금 실행', 'PERMISSION_GROUP.REFUND', 0, 'LIMIT_UNIT.NONE',   1, '고객 계좌로 보낸 뒤 이체 번호를 기록해요. 계좌를 보므로 개인정보 권한', @by, @by),
  ('refund.transfer_approve', '직접 송금 승인', 'PERMISSION_GROUP.REFUND', 1, 'LIMIT_UNIT.AMOUNT', 0, '직접 송금·지연배상금 승인. 실행자와 다른 사람. 한도 = 1회 최대 금액(원)', @by, @by);

INSERT INTO admin_role_permission (role_id, permission_id, start_at, limit_value, status, created_by, updated_by)
SELECT r.role_id, p.permission_id, '2026-01-01 00:00:00.000', IF(p.is_approval_permission = 1, 1000000, NULL), 'ROLE_PERMISSION_STATUS.GRANTED', @by, @by
  FROM admin_role r JOIN admin_permission p ON p.permission_code IN ('refund.transfer', 'refund.transfer_approve')
 WHERE r.role_code IN ('SUPER', 'FINANCE');

INSERT INTO claim_reason (claim_reason_code, claim_reason_name, applicable_action_type, fault_type, deadline_type, return_fee_bearer_type,
                          is_photo_required, is_customer_selectable, display_order, created_by, updated_by) VALUES
  ('SOLD_OUT',           '판매 후 품절(재고 부족)',      'CLAIM_ACTION_TYPE.SOLD_OUT',           'FAULT_TYPE.SELLER',   'CLAIM_DEADLINE_TYPE.NONE', 'FEE_BEARER_TYPE.COMPANY',  0, 0, 40, @by, @by),
  ('UNREQUESTED_RETURN', '신청 없이 돌아온 상품',        'CLAIM_ACTION_TYPE.UNREQUESTED_RETURN', 'FAULT_TYPE.CUSTOMER', 'CLAIM_DEADLINE_TYPE.NONE', 'FEE_BEARER_TYPE.CUSTOMER', 0, 0, 50, @by, @by);

SET @by = NULL, @admin_id = NULL, @audit_reason = NULL;
