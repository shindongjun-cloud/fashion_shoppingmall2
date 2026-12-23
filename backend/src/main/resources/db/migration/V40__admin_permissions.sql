-- =====================================================================
-- V40 관리자 권한 기준·역할 권한 (설계 10 표 4·5, AD-28~32·39·68) + 관리자 허용 IP 공통 코드 (2026-12-23)
--   그동안 권한은 앱 코드에 역할 목록으로 적혀 있었어요(예: 쿠폰 수정 = 최고 관리자·마케팅).
--   설계대로 권한 기준 테이블에 권한을 넣고, 역할 권한에 "부여" 행을 넣어요. 처음 값은 앱에 있던 역할 목록과 똑같아요(동작이 바뀌지 않음).
--   앱은 요청마다 "그 시각 역할 권한의 최신 행이 부여"인 권한만 써요(AD-39). 바꾸려면 새 버전 행(부여/회수)을 넣어요(AD-32).
--   승인 권한은 한도 값이 필수예요: 적립금 지급 50,000P(2026-12-06 사용자 결정), 행사 승인 할인율 100%.
--   관리자 허용 IP: 설계는 공통 코드 "관리자 허용 IP"(설정 값 = CIDR). 그동안은 서버 설정(shop.admin.allowed-ips)이었어요.
--   처음 값은 서버 설정 기본값과 같은 내 컴퓨터 주소 2개예요.
-- 이 파일은 백엔드에만 있어요
-- =====================================================================
SET NAMES utf8mb4;

SELECT admin_id INTO @admin_id FROM admin WHERE system_job_code = 'SYSTEM';   -- T25 감사 로그의 처리 관리자
SET @by = CONCAT('ADMIN:', @admin_id);
SET @audit_reason = 'V40 권한 기준 처음 넣기(앱의 역할 목록과 같게)';

-- 1) 권한 기준
INSERT INTO admin_permission (permission_code, permission_name, permission_group_type, is_approval_permission, limit_unit_type,
                              is_privacy_permission, permission_description, created_by, updated_by) VALUES
  ('product.view',             '상품 보기',              'PERMISSION_GROUP.PRODUCT',   0, 'LIMIT_UNIT.NONE',  0, '상품·카테고리 목록과 상세', @by, @by),
  ('product.edit',             '상품 등록·수정',          'PERMISSION_GROUP.PRODUCT',   0, 'LIMIT_UNIT.NONE',  0, '상품·가격·사진·고시·카테고리·판매 상태', @by, @by),
  ('inventory.view',           '재고 보기',              'PERMISSION_GROUP.INVENTORY', 0, 'LIMIT_UNIT.NONE',  0, '재고 현황·원장·조정 목록', @by, @by),
  ('inventory.edit',           '재고 조정',              'PERMISSION_GROUP.INVENTORY', 0, 'LIMIT_UNIT.NONE',  0, '재고 조정 작성·취소, 입고', @by, @by),
  ('inventory.adjust_approve', '재고 조정 승인',          'PERMISSION_GROUP.INVENTORY', 1, 'LIMIT_UNIT.COUNT', 0, '분실·파손·폐기 등 승인이 필요한 조정. 만든 사람과 다른 관리자. 한도 = 한 번에 승인할 수 있는 수량', @by, @by),
  ('inventory.setting',        '재고 설정',              'PERMISSION_GROUP.INVENTORY', 0, 'LIMIT_UNIT.NONE',  0, '안전 재고 같은 재고 설정 값', @by, @by),
  ('partner.view',             '거래처·발주 보기',        'PERMISSION_GROUP.INVENTORY', 0, 'LIMIT_UNIT.NONE',  0, '거래처·발주 목록', @by, @by),
  ('partner.edit',             '거래처 관리',            'PERMISSION_GROUP.INVENTORY', 0, 'LIMIT_UNIT.NONE',  0, '거래처 등록·수정·사용 중지', @by, @by),
  ('purchase.order',           '발주',                  'PERMISSION_GROUP.INVENTORY', 0, 'LIMIT_UNIT.NONE',  0, '발주서 작성·확정·취소', @by, @by),
  ('purchase.receive',         '입고 처리',              'PERMISSION_GROUP.INVENTORY', 0, 'LIMIT_UNIT.NONE',  0, '발주 상품 입고·검수', @by, @by),
  ('order.view',               '주문 보기',              'PERMISSION_GROUP.ORDER',     0, 'LIMIT_UNIT.NONE',  0, '주문·클레임·환불 목록과 상세, 상담 메모', @by, @by),
  ('order.ship',               '출고 처리',              'PERMISSION_GROUP.DELIVERY',  0, 'LIMIT_UNIT.NONE',  0, '출고 지시·피킹·포장·송장', @by, @by),
  ('payment.cancel',           '결제 취소',              'PERMISSION_GROUP.PAYMENT',   0, 'LIMIT_UNIT.NONE',  0, '결제 전액·부분 취소, 확인 필요 결제 정리', @by, @by),
  ('claim.handle',             '반품·교환 처리',          'PERMISSION_GROUP.REFUND',    0, 'LIMIT_UNIT.NONE',  0, '회수·도착·검수 기록', @by, @by),
  ('claim.judge',              '반품·교환 판정',          'PERMISSION_GROUP.REFUND',    0, 'LIMIT_UNIT.NONE',  0, '승인·거절 판정과 환불 실행', @by, @by),
  ('benefit.view',             '혜택 보기',              'PERMISSION_GROUP.BENEFIT',   0, 'LIMIT_UNIT.NONE',  0, '쿠폰·행사·적립금 목록', @by, @by),
  ('coupon.edit',              '쿠폰 정책 관리',          'PERMISSION_GROUP.BENEFIT',   0, 'LIMIT_UNIT.NONE',  0, '쿠폰 정책 작성·발급 시작·중지', @by, @by),
  ('coupon.issue',             '쿠폰 발급',              'PERMISSION_GROUP.BENEFIT',   0, 'LIMIT_UNIT.NONE',  0, '회원에게 쿠폰 직접 발급', @by, @by),
  ('point.grant',              '적립금 지급·차감',        'PERMISSION_GROUP.BENEFIT',   1, 'LIMIT_UNIT.POINT', 0, '관리자 지급·차감. 한도 = 1회 최대 포인트', @by, @by),
  ('promotion.edit',           '행사 관리',              'PERMISSION_GROUP.BENEFIT',   0, 'LIMIT_UNIT.NONE',  0, '행사 작성·상품 담기·종료', @by, @by),
  ('promotion.approve',        '행사 승인',              'PERMISSION_GROUP.BENEFIT',   1, 'LIMIT_UNIT.RATE',  0, '할인율이 큰 행사 승인. 만든 사람과 다른 관리자. 한도 = 승인할 수 있는 최대 할인율(%)', @by, @by),
  ('review.manage',            '리뷰 관리',              'PERMISSION_GROUP.CUSTOMER',  0, 'LIMIT_UNIT.NONE',  0, '리뷰 답변·숨김·숨김 해제', @by, @by),
  ('customer.view',            '회원 보기',              'PERMISSION_GROUP.CUSTOMER',  0, 'LIMIT_UNIT.NONE',  0, '회원 목록·로그인 기록(가린 값)', @by, @by),
  ('customer.privacy_view',    '회원 개인정보 열람',      'PERMISSION_GROUP.CUSTOMER',  0, 'LIMIT_UNIT.NONE',  1, '가리지 않은 개인정보. 허용 IP + 10분 재인증, 열람 기록이 남아요', @by, @by),
  ('withdrawal.view',          '탈퇴 회원 보기',          'PERMISSION_GROUP.CUSTOMER',  0, 'LIMIT_UNIT.NONE',  0, '탈퇴 진행·완료 목록', @by, @by),
  ('stats.view',               '통계 보기',              'PERMISSION_GROUP.ADMIN',     0, 'LIMIT_UNIT.NONE',  0, '매출·상품·고객 통계, 대시보드 매출', @by, @by),
  ('agent.manage',             'AI 에이전트 관리',        'PERMISSION_GROUP.AGENT',     0, 'LIMIT_UNIT.NONE',  0, '에이전트 등록·승인·키·정지, 요청 기록', @by, @by);

-- 2) 역할 권한: 앱에 있던 역할 목록과 같게 "부여"
INSERT INTO admin_role_permission (role_id, permission_id, start_at, limit_value, status, created_by, updated_by)
SELECT r.role_id, p.permission_id, '2026-01-01 00:00:00.000',
       CASE p.permission_code WHEN 'point.grant' THEN 50000 WHEN 'promotion.approve' THEN 100 WHEN 'inventory.adjust_approve' THEN 100000 END,
       'ROLE_PERMISSION_STATUS.GRANTED', @by, @by
  FROM admin_role r JOIN admin_permission p ON FIND_IN_SET(r.role_code, CASE p.permission_code
       WHEN 'product.view'             THEN 'SUPER,PRODUCT_MD,CS,WAREHOUSE,MARKETING'
       WHEN 'product.edit'             THEN 'SUPER,PRODUCT_MD'
       WHEN 'inventory.view'           THEN 'SUPER,WAREHOUSE,PRODUCT_MD,CS'
       WHEN 'inventory.edit'           THEN 'SUPER,WAREHOUSE'
       WHEN 'inventory.adjust_approve' THEN 'SUPER,WAREHOUSE'
       WHEN 'inventory.setting'        THEN 'SUPER'
       WHEN 'partner.view'             THEN 'SUPER,WAREHOUSE,PRODUCT_MD,CS,FINANCE'
       WHEN 'partner.edit'             THEN 'SUPER,PRODUCT_MD'
       WHEN 'purchase.order'           THEN 'SUPER,PRODUCT_MD'
       WHEN 'purchase.receive'         THEN 'SUPER,WAREHOUSE'
       WHEN 'order.view'               THEN 'SUPER,CS,WAREHOUSE'
       WHEN 'order.ship'               THEN 'SUPER,WAREHOUSE'
       WHEN 'payment.cancel'           THEN 'SUPER,CS'
       WHEN 'claim.handle'             THEN 'SUPER,CS,WAREHOUSE'
       WHEN 'claim.judge'              THEN 'SUPER,CS'
       WHEN 'benefit.view'             THEN 'SUPER,MARKETING,CS,FINANCE'
       WHEN 'coupon.edit'              THEN 'SUPER,MARKETING'
       WHEN 'coupon.issue'             THEN 'SUPER,MARKETING,CS'
       WHEN 'point.grant'              THEN 'SUPER,CS'
       WHEN 'promotion.edit'           THEN 'SUPER,MARKETING'
       WHEN 'promotion.approve'        THEN 'SUPER,MARKETING'
       WHEN 'review.manage'            THEN 'SUPER,CS,MARKETING'
       WHEN 'customer.view'            THEN 'SUPER,CS'
       WHEN 'customer.privacy_view'    THEN 'SUPER,CS'
       WHEN 'withdrawal.view'          THEN 'SUPER,CS'
       WHEN 'stats.view'               THEN 'SUPER,FINANCE,MARKETING,PRODUCT_MD'
       WHEN 'agent.manage'             THEN 'SUPER'
  END) > 0;

-- 3) 관리자 허용 IP (설정 값 = CIDR. 코드값은 대문자 규칙이라 CIDR을 못 넣어서 설정 값에 둬요)
INSERT INTO common_code_group (code_group_id, code_group_name, domain_type, manage_type, code_location_type, reference_table_name, setting_value_type,
                               code_group_description, display_order, created_by, updated_by) VALUES
  ('ADMIN_ALLOWED_IP', '관리자 허용 IP', 'ADMIN', 'OPERATION', 'COMMON_CODE', NULL, 'TEXT',
   '이 대역에서 접속한 관리자 세션만 개인정보를 볼 수 있어요. 설정 값 = CIDR (예: 203.0.113.0/24)', 900, @by, @by);
INSERT INTO common_code (code_id, code_group_id, code_location_type, code_value, admin_code_name, code_description, display_order, setting_value, created_by, updated_by) VALUES
  ('ADMIN_ALLOWED_IP.LOCAL_V4', 'ADMIN_ALLOWED_IP', 'COMMON_CODE', 'LOCAL_V4', '이 컴퓨터(IPv4)', '서버를 켠 컴퓨터에서 접속', 1, '127.0.0.1/32', @by, @by),
  ('ADMIN_ALLOWED_IP.LOCAL_V6', 'ADMIN_ALLOWED_IP', 'COMMON_CODE', 'LOCAL_V6', '이 컴퓨터(IPv6)', '서버를 켠 컴퓨터에서 접속', 2, '::1/128', @by, @by);

SET @by = NULL, @admin_id = NULL, @audit_reason = NULL;
