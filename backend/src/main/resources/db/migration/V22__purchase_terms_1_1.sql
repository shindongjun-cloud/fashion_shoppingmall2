-- =====================================================================
-- V22 구매 조건 약관 1.1 (2026-12-05, 자동 구매 확정 사전 고지)
--   1.0에 "배송 완료 7일 뒤 자동 구매 확정" 안내가 없었어요. 확정된 약관은 고칠 수 없어서(C-60) 새 버전을 만들어요.
--   주문서는 "시작이 지난 확정 버전 중 최근 것"을 보여 주므로 이 파일이 적용된 뒤의 주문부터 1.1에 동의해요.
-- ⚠️ 검증 필요: 데모 문구예요. 확정 뒤 청약철회 제한 여부 등은 법률 검토 뒤 원문으로 바꿔요.
-- 이 파일은 백엔드에만 있어요
-- =====================================================================
SET NAMES utf8mb4;

SELECT admin_id INTO @admin_id FROM admin WHERE system_job_code = 'SYSTEM';
SET @by = CONCAT('ADMIN:', @admin_id);

INSERT INTO terms (terms_type, terms_version, terms_title, terms_content, is_required, start_at, status, created_by, updated_by) VALUES
  ('TERMS_TYPE.PURCHASE', '1.1', '구매 조건 확인 (만 19세 이상)',
   '[데모 약관] 이 쇼핑몰은 만 19세 이상만 가입·구매할 수 있습니다. 주문할 상품의 정보와 가격, 배송비, 환불 조건을 확인했습니다.\n배송 완료 후 7일이 지나면 자동으로 구매 확정됩니다. 확정 예정일은 배송 완료 알림과 주문 상세에서 안내하며, 교환·반품은 구매 확정 전에 신청해 주세요.',
   1, NOW(3), 'TERMS_STATUS.FINAL', @by, @by);

SET @admin_id = NULL;
