-- =====================================================================
-- V16 기초 데이터: 데모가 아니라 실제 운영에도 꼭 필요한 값
--   1) 시스템 계정 (자동 작업용, 첫 관리자 = T25 첫 설치 규칙)
--   2) 기본 역할 6개 (is_system_role = 1, 지우거나 코드를 바꿀 수 없음)
--   3) 관리자 보안 서약 약관 1.0
-- 이 파일은 백엔드에만 있어요 (sql/ 에서 복사한 V1~V15와 달리 여기서 고쳐요)
-- =====================================================================
SET NAMES utf8mb4;

-- 1) 시스템 계정: @admin_id 없이 넣을 수 있는 건 관리자 테이블의 첫 행뿐이에요 (T25)
SET @admin_id = NULL;
INSERT INTO admin (admin_type, system_job_code, admin_name, status, created_by, updated_by)
VALUES ('ADMIN_TYPE.SYSTEM', 'SYSTEM', '시스템', 'ADMIN_STATUS.ACTIVE', 'SYSTEM:INSTALL', 'SYSTEM:INSTALL');

-- 이후 쓰기는 시스템 계정이 한 것으로 감사 로그에 남아요
SET @admin_id = LAST_INSERT_ID();
SET @by = CONCAT('ADMIN:', @admin_id);

-- 2) 기본 역할 6개 (역할 테이블은 감사 사유가 필수)
SET @audit_reason = '첫 설치: 기본 역할 등록';
INSERT INTO admin_role (role_code, role_name, role_description, is_super_admin, is_system_role, created_by, updated_by) VALUES
  ('SUPER',      '최고 관리자', '모든 권한. 관리자 계정·역할 관리, OTP 초기화를 서로 해 줘요(2명 이상 유지)', 1, 1, @by, @by),
  ('PRODUCT_MD', '상품 MD',    '상품·가격·할인 행사 등록과 관리',                              0, 1, @by, @by),
  ('CS',         '고객센터',    '주문·클레임·환불 접수와 고객 응대',                            0, 1, @by, @by),
  ('WAREHOUSE',  '물류센터',    '입고·출고·재고 조정·반품 검수',                                0, 1, @by, @by),
  ('FINANCE',    '재무',        '결제 대사·정산·환불 직접 송금 승인',                           0, 1, @by, @by),
  ('MARKETING',  '마케팅',      '쿠폰·포인트·회원 알림',                                       0, 1, @by, @by);

-- 3) 관리자 보안 서약 약관 1.0 (확정 상태로 시행)
SET @audit_reason = NULL;
INSERT INTO terms (terms_type, terms_version, terms_title, terms_content, is_required, start_at, status, created_by, updated_by)
VALUES ('TERMS_TYPE.ADMIN_PLEDGE', '1.0', '관리자 보안 서약',
        '1. 업무상 알게 된 고객 개인정보를 업무 목적 밖으로 쓰거나 밖으로 내보내지 않습니다.\n2. 계정·비밀번호·OTP를 다른 사람과 함께 쓰지 않습니다.\n3. 개인정보 열람·다운로드는 필요한 만큼만 하고, 모든 작업이 기록되는 것에 동의합니다.',
        1, '2026-01-01 00:00:00', 'TERMS_STATUS.FINAL', @by, @by);

-- 세션 변수 비우기 (Flyway 연결을 다시 쓸 때 남지 않게)
SET @admin_id = NULL, @audit_reason = NULL, @by = NULL;
