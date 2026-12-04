-- =====================================================================
-- V19 주문 기초 데이터 (운영에도 필요한 기준 값, 주문을 만들려면 꼭 있어야 해요)
--   1) 쇼핑몰 사업자 정보 1.0 — ⚠️ 포트폴리오 데모 값(실제 회사 아님). 운영 전에 실제 정보로 새 버전을 만들어요
--   2) 배송비 정책: 기본 3,000원, 5만 원 이상 무료, 제주 +3,000원, 도서산간 +5,000원
--      반품 편도 3,000원, 교환 왕복 6,000원, 반송 6,000원, 사이즈 교환 1회 무료
--   3) 배송 구역: 제주 전체, 울릉군 (⚠️ 검증 필요: 실제 계약 택배사의 도서산간 우편번호 표로 바꿔야 해요)
--   4) 영업일 달력 2026~2027: 주말 + 공휴일 (⚠️ 검증 필요: 정부 발표·임시공휴일을 확인하고 "확정"으로 바꿔요)
-- 이 파일은 백엔드에만 있어요 (sql/ 에서 복사한 V1~V15와 달리 여기서 고쳐요)
-- =====================================================================
SET NAMES utf8mb4;

-- 이 테이블들은 감사 로그 대상(T25)이라 처리 관리자가 필요해요: 시스템 계정
SELECT admin_id INTO @admin_id FROM admin WHERE system_job_code = 'SYSTEM';
SET @by = CONCAT('ADMIN:', @admin_id);

-- 1) 쇼핑몰 사업자 정보 (계약 서면·사이트 하단 표시)
INSERT INTO shop_business_info (company_name, representative_name, business_address, complaint_address, main_phone, main_email,
       business_no, mail_order_report_no, report_agency_name, hosting_provider_name, privacy_officer_name, privacy_officer_contact,
       escrow_provider_name, escrow_confirm_no, start_at, status, created_by, updated_by)
VALUES ('MEN''S DAILY (포트폴리오 데모)', '데모 대표', '서울특별시 데모구 데모로 1 (실제 주소 아님)', NULL, '02-0000-0000', 'help@example.com',
        '000-00-00000', '제0000-데모-0000호', '데모구청', '데모 호스팅', '데모 책임자', 'privacy@example.com',
        NULL, NULL, '2026-01-01 00:00:00', 'VERSION_STATUS.ACTIVE', @by, @by);

-- 2) 배송비 정책
INSERT INTO shipping_fee_policy (start_at, base_shipping_fee, free_shipping_threshold_amount, jeju_surcharge_fee, remote_surcharge_fee,
       return_one_way_fee, exchange_round_trip_fee, bounce_back_fee, size_exchange_free_count, change_reason, status, created_by, updated_by)
VALUES ('2026-01-01 00:00:00', 3000, 50000, 3000, 5000, 3000, 6000, 6000, 1, '첫 정책', 'VERSION_STATUS.DRAFT', @by, @by);

-- 3) 배송 구역 (그 정책 버전의 목록). 사용 중인 정책의 구역은 못 바꿔서(T12) 작성 중에 넣고 마지막에 "사용"으로 바꿔요
INSERT INTO delivery_zone (policy_start_at, zone_seq, zone_type, zip_code_from, zip_code_to, zone_name, created_by, updated_by) VALUES
  ('2026-01-01 00:00:00', 1, 'DELIVERY_ZONE_TYPE.JEJU',   '63000', '63644', '제주특별자치도', @by, @by),
  ('2026-01-01 00:00:00', 2, 'DELIVERY_ZONE_TYPE.REMOTE', '40200', '40240', '경북 울릉군', @by, @by);
UPDATE shipping_fee_policy SET status = 'VERSION_STATUS.ACTIVE', updated_by = @by WHERE start_at = '2026-01-01 00:00:00';

-- 4) 영업일 달력: 하루 1행. 법정 영업일 순번은 영업일마다 +1 (휴일은 앞 영업일과 같은 순번)
--    → "결제일 순번 + 3"인 영업일이 출고 기한(3법정영업일, 전자상거래법 15조①)
INSERT INTO business_calendar (calendar_date, is_legal_business_day, legal_business_day_seq, is_shipping_day, is_courier_pickup_day,
       holiday_type, holiday_name, change_reason, status, created_by, updated_by)
WITH RECURSIVE d AS (
  SELECT DATE('2026-01-01') AS dt
  UNION ALL
  SELECT dt + INTERVAL 1 DAY FROM d WHERE dt < '2027-12-31'
),
h AS (
  SELECT * FROM (VALUES
    ROW('2026-01-01', 'PUBLIC', '신정'),
    ROW('2026-02-16', 'PUBLIC', '설날 연휴'), ROW('2026-02-17', 'PUBLIC', '설날'), ROW('2026-02-18', 'PUBLIC', '설날 연휴'),
    ROW('2026-03-01', 'PUBLIC', '삼일절'), ROW('2026-03-02', 'SUBSTITUTE', '삼일절 대체공휴일'),
    ROW('2026-05-05', 'PUBLIC', '어린이날'),
    ROW('2026-05-24', 'PUBLIC', '부처님오신날'), ROW('2026-05-25', 'SUBSTITUTE', '부처님오신날 대체공휴일'),
    ROW('2026-06-03', 'PUBLIC', '전국동시지방선거'),
    ROW('2026-06-06', 'PUBLIC', '현충일'),
    ROW('2026-08-15', 'PUBLIC', '광복절'), ROW('2026-08-17', 'SUBSTITUTE', '광복절 대체공휴일'),
    ROW('2026-09-24', 'PUBLIC', '추석 연휴'), ROW('2026-09-25', 'PUBLIC', '추석'), ROW('2026-09-26', 'PUBLIC', '추석 연휴'),
    ROW('2026-09-28', 'SUBSTITUTE', '추석 대체공휴일'),
    ROW('2026-10-03', 'PUBLIC', '개천절'), ROW('2026-10-05', 'SUBSTITUTE', '개천절 대체공휴일'),
    ROW('2026-10-09', 'PUBLIC', '한글날'),
    ROW('2026-12-25', 'PUBLIC', '성탄절'),
    ROW('2027-01-01', 'PUBLIC', '신정'),
    ROW('2027-02-06', 'PUBLIC', '설날 연휴'), ROW('2027-02-07', 'PUBLIC', '설날'), ROW('2027-02-08', 'PUBLIC', '설날 연휴'),
    ROW('2027-02-09', 'SUBSTITUTE', '설날 대체공휴일'),
    ROW('2027-03-01', 'PUBLIC', '삼일절'),
    ROW('2027-05-05', 'PUBLIC', '어린이날'),
    ROW('2027-05-13', 'PUBLIC', '부처님오신날'),
    ROW('2027-06-06', 'PUBLIC', '현충일'),
    ROW('2027-08-15', 'PUBLIC', '광복절'), ROW('2027-08-16', 'SUBSTITUTE', '광복절 대체공휴일'),
    ROW('2027-09-14', 'PUBLIC', '추석 연휴'), ROW('2027-09-15', 'PUBLIC', '추석'), ROW('2027-09-16', 'PUBLIC', '추석 연휴'),
    ROW('2027-10-03', 'PUBLIC', '개천절'), ROW('2027-10-04', 'SUBSTITUTE', '개천절 대체공휴일'),
    ROW('2027-10-09', 'PUBLIC', '한글날'), ROW('2027-10-11', 'SUBSTITUTE', '한글날 대체공휴일'),
    ROW('2027-12-25', 'PUBLIC', '성탄절'), ROW('2027-12-27', 'SUBSTITUTE', '성탄절 대체공휴일')
  ) AS v (dt, typ, name)
),
x AS (
  SELECT d.dt,
         COALESCE(h.typ, IF(DAYOFWEEK(d.dt) IN (1, 7), 'WEEKEND', 'NONE')) AS typ,
         COALESCE(h.name, IF(DAYOFWEEK(d.dt) IN (1, 7), '주말', NULL)) AS name
    FROM d LEFT JOIN h ON h.dt = d.dt
)
SELECT dt, typ = 'NONE', SUM(typ = 'NONE') OVER (ORDER BY dt), typ = 'NONE', typ = 'NONE',
       CONCAT('HOLIDAY_TYPE.', typ), name, NULL, 'CALENDAR_STATUS.PLANNED', @by, @by
  FROM x;

-- 5) 결제 수단 상세에 필요한 코드 2개 (토스가 알려 준 카드사·카드 구분을 우리 코드로 못 바꿀 때 쓰는 값)
--    카드 결제면 카드사·카드 구분이 필수(CHECK)라서, 모르는 값을 아무 카드사로 넣지 않으려고 "기타·미확인"을 둬요
INSERT INTO common_code (code_id, code_group_id, code_value, admin_code_name, customer_code_name, code_description, display_order, created_by, updated_by) VALUES
  ('CARD_ISSUER.ETC', 'CARD_ISSUER', 'ETC', '기타 카드사', '카드', '토스 카드사 코드를 우리 목록에 없는 값으로 받은 경우', 999, @by, @by),
  ('CARD_TYPE.UNKNOWN', 'CARD_TYPE', 'UNKNOWN', '미확인', NULL, '토스가 카드 구분을 알려 주지 않은 경우(해외 카드 등)', 999, @by, @by);
