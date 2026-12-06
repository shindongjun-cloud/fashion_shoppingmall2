-- =====================================================================
-- V33 클레임 사유: 배송 사고(분실)·반송 (2026-12-06, 분실·반송·재발송 단계)
--   분실: 택배사 책임(회사 부담). 관리자가 재발송 또는 분실 환불을 골라요
--   반송: 처음엔 "귀책 확인 전"으로 만들고(DL-156), 관리자가 고객 사유/택배사·판매자 사유 중 하나로 확정해요
--   고객 사유 반송은 편도 배송비(return_one_way_fee)를 환불에서 빼요
-- ⚠️ 검증 필요: 고객 사유 반송비 차감은 이용약관에 적어 두어야 해요(데모 기준)
-- 모두 시스템·관리자 전용(고객이 고를 수 없음, RF-03)
-- 이 파일은 백엔드에만 있어요 (sql/ 설계 복사본에도 옮겨야 해요: backend/README.md)
-- =====================================================================
SET NAMES utf8mb4;

SELECT admin_id INTO @admin_id FROM admin WHERE system_job_code = 'SYSTEM';   -- T25 감사 로그의 처리 관리자
SET @by = CONCAT('ADMIN:', @admin_id);

INSERT INTO claim_reason (claim_reason_code, claim_reason_name, applicable_action_type, fault_type, deadline_type, return_fee_bearer_type,
                          is_photo_required, is_customer_selectable, display_order, created_by, updated_by) VALUES
  ('LOST_CARRIER',    '택배 분실(택배사 책임)',                          'CLAIM_ACTION_TYPE.DELIVERY_ACCIDENT', 'FAULT_TYPE.CARRIER',  'CLAIM_DEADLINE_TYPE.NONE', 'FEE_BEARER_TYPE.COMPANY',  0, 0, 50, @by, @by),
  ('BOUNCE_PENDING',  '반송(귀책 확인 전)',                              'CLAIM_ACTION_TYPE.BOUNCE_REFUND',     'FAULT_TYPE.NONE',     'CLAIM_DEADLINE_TYPE.NONE', 'FEE_BEARER_TYPE.COMPANY',  0, 0, 60, @by, @by),
  ('BOUNCE_CUSTOMER', '반송(고객 사유: 주소 오류·수취 거부·장기 부재)', 'CLAIM_ACTION_TYPE.BOUNCE_REFUND',     'FAULT_TYPE.CUSTOMER', 'CLAIM_DEADLINE_TYPE.NONE', 'FEE_BEARER_TYPE.CUSTOMER', 0, 0, 61, @by, @by),
  ('BOUNCE_COMPANY',  '반송(택배사·판매자 사유)',                        'CLAIM_ACTION_TYPE.BOUNCE_REFUND',     'FAULT_TYPE.CARRIER',  'CLAIM_DEADLINE_TYPE.NONE', 'FEE_BEARER_TYPE.COMPANY',  0, 0, 62, @by, @by);

SET @by = NULL, @admin_id = NULL;
