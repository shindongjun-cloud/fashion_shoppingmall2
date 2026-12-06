-- =====================================================================
-- V34 AI 에이전트 이용 약관 1.0 (2026-12-06)
--   에이전트 클라이언트를 승인하려면 운영사가 동의한 약관 버전이 있어야 해요(ck_agent_client_approved, AG-05).
--   약관 종류 TERMS_TYPE.AGENT는 공통 코드에 있었지만 약관 행이 없었어요.
-- ⚠️ 검증 필요: 데모 문구예요. 재판매 금지·캐시 시간·출처 표시 조건은 법률 검토 뒤 원문으로 바꿔요.
-- 이 파일은 백엔드에만 있어요
-- =====================================================================
SET NAMES utf8mb4;

SELECT admin_id INTO @admin_id FROM admin WHERE system_job_code = 'SYSTEM';
SET @by = CONCAT('ADMIN:', @admin_id);

INSERT INTO terms (terms_type, terms_version, terms_title, terms_content, is_required, start_at, status, created_by, updated_by) VALUES
  ('TERMS_TYPE.AGENT', '1.0', 'AI 에이전트 이용 약관',
   '[데모 약관] 에이전트 운영사는 상품 정보를 재판매하지 않고, 가격·재고는 1분 넘게 캐시하지 않으며, 고객에게 보여 줄 때 출처(이 쇼핑몰)를 표시합니다.\n회원 장바구니는 회원이 맡긴 단계 안에서만 보고 바꿀 수 있고, 주문·결제는 할 수 없습니다. 속도 한도를 넘기면 자동으로 차단될 수 있습니다.',
   1, NOW(3), 'TERMS_STATUS.FINAL', @by, @by);

SET @admin_id = NULL;
