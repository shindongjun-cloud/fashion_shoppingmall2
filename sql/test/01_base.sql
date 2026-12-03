-- 시험 1: 기초 데이터 (시스템 관리자 → 약관 → 사업자 정보 → 배송비 정책)
SET NAMES utf8mb4;
-- 처음 설치: 시스템 계정이 첫 관리자 (T25가 @admin_id 없이 첫 관리자만 허용)
INSERT INTO admin (admin_type, system_job_code, admin_name, status, created_by, updated_by)
VALUES ('ADMIN_TYPE.SYSTEM', 'SYSTEM_JOB', '시스템', 'ADMIN_STATUS.ACTIVE', 'SYSTEM:INSTALL', 'SYSTEM:INSTALL');
SET @admin_id = 1;
INSERT INTO terms (terms_type, terms_version, terms_title, terms_content, is_required, start_at, status, created_by, updated_by)
VALUES ('TERMS_TYPE.SERVICE', '1.0', '이용약관', '시험용 이용약관 본문', 1, '2026-01-01', 'TERMS_STATUS.FINAL', 'ADMIN:1', 'ADMIN:1'),
       ('TERMS_TYPE.PURCHASE', '1.0', '구매 동의', '시험용 구매 동의 본문', 1, '2026-01-01', 'TERMS_STATUS.FINAL', 'ADMIN:1', 'ADMIN:1');
INSERT INTO shop_business_info (company_name, representative_name, business_address, main_phone, main_email, business_no, mail_order_report_no, start_at, status, created_by, updated_by)
VALUES ('시험상점', '홍길동', '서울시 시험구 1', '02-000-0000', 'test@example.com', '123-45-67890', '2026-서울-0001', '2026-01-01', 'VERSION_STATUS.ACTIVE', 'ADMIN:1', 'ADMIN:1');
INSERT INTO shipping_fee_policy (start_at, base_shipping_fee, free_shipping_threshold_amount, jeju_surcharge_fee, remote_surcharge_fee, return_one_way_fee, exchange_round_trip_fee, bounce_back_fee, status, created_by, updated_by)
VALUES ('2026-01-01', 3000, 50000, 3000, 5000, 3000, 6000, 6000, 'VERSION_STATUS.ACTIVE', 'ADMIN:1', 'ADMIN:1');
SELECT 'audit_log 행' AS 확인, COUNT(*) FROM audit_log;
