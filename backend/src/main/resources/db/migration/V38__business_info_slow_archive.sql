-- =====================================================================
-- V38 쇼핑몰 사업자 정보 1.1: 이름을 지금 브랜드(SLOW ARCHIVE)로 (2026-12-17, 사이트 하단 표시)
--   사용 중인 버전은 고치지 않고 새 버전을 만들어요(축소 설계 03-order). 이전 주문은 주문할 때의 버전(1.0)을 그대로 가리켜요.
--   ⚠️ 여전히 포트폴리오 데모 값(실제 회사 아님). 운영 전에 실제 정보로 새 버전을 만들어요 (검증 필요: 전자상거래법 사업자 정보 표시)
-- =====================================================================
SET NAMES utf8mb4;

SELECT admin_id INTO @admin_id FROM admin WHERE system_job_code = 'SYSTEM';
SET @by = CONCAT('ADMIN:', @admin_id);

INSERT INTO shop_business_info (company_name, representative_name, business_address, complaint_address, main_phone, main_email,
       business_no, mail_order_report_no, report_agency_name, hosting_provider_name, privacy_officer_name, privacy_officer_contact,
       escrow_provider_name, escrow_confirm_no, start_at, status, created_by, updated_by)
SELECT 'SLOW ARCHIVE (포트폴리오 데모)', representative_name, business_address, complaint_address, main_phone, main_email,
       business_no, mail_order_report_no, report_agency_name, hosting_provider_name, privacy_officer_name, privacy_officer_contact,
       escrow_provider_name, escrow_confirm_no, NOW(3), 'VERSION_STATUS.ACTIVE', @by, @by
  FROM shop_business_info
 WHERE status = 'VERSION_STATUS.ACTIVE' AND start_at <= NOW(3)
 ORDER BY start_at DESC LIMIT 1;

SET @admin_id = NULL;
