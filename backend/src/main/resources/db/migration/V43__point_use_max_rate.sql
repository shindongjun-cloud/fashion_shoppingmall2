-- =====================================================================
-- V43 적립금 사용 비율 상한 (2026-12-23 사용자 결정, 설계 07-benefit BN-101 개정)
--   한 주문에서 쓸 수 있는 적립금 = min(보유, 상품 − 쿠폰 − 100원, (상품 − 쿠폰) × 이 비율 %)
--   처음 값 30%. 관리자 "기준 정보 > 공통 코드 > 포인트 설정"에서 1~100으로 바꿀 수 있어요(100 = 비율 제한 없음)
--   비율은 결제할 때만 검사해요. 이미 결제한 주문·환불 계산은 바뀌지 않아요
-- 이 파일은 백엔드에만 있어요 (V15를 만드는 sql/gen/spec에는 넣지 않아요. 넣으면 적용된 V15가 바뀌어요, V40과 같은 방식)
-- =====================================================================
SET NAMES utf8mb4;

SELECT admin_id INTO @admin_id FROM admin WHERE system_job_code = 'SYSTEM';
SET @by = CONCAT('ADMIN:', @admin_id);
SET @audit_reason = 'V43 적립금 사용 비율 상한 넣기';

INSERT INTO common_code_group (code_group_id, code_group_name, domain_type, manage_type, code_location_type, reference_table_name, setting_value_type,
                               code_group_description, display_order, created_by, updated_by) VALUES
  ('POINT_SETTING', '포인트 설정', 'BENEFIT', 'OPERATION', 'COMMON_CODE', NULL, 'INTEGER',
   '적립금 사용 규칙. 설정 값은 정수', 1160, @by, @by);
INSERT INTO common_code (code_id, code_group_id, code_location_type, code_value, admin_code_name, code_description, display_order, setting_value, created_by, updated_by) VALUES
  ('POINT_SETTING.USE_MAX_RATE', 'POINT_SETTING', 'COMMON_CODE', 'USE_MAX_RATE', '주문당 사용 비율 상한(%)',
   '한 주문에서 (상품 − 쿠폰)의 이 %까지 적립금을 써요. 1~100, 100이면 비율 제한 없음(BN-101)', 10, '30', @by, @by);

SET @by = NULL, @admin_id = NULL, @audit_reason = NULL;
