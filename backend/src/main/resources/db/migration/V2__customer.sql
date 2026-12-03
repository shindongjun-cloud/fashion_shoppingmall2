-- 자동 복사본: sql/ddl/01_customer.sql (node sql/gen/to-flyway.js). 여기서 고치지 마세요.
-- =====================================================================
-- 01_customer.sql : 테이블 12개 · 143칸 (MySQL 8.4, 축소 설계)
-- 설계: docs/design/reduced/01-customer.md
-- 이 파일은 sql/gen/generate.js가 만듭니다. 직접 고치지 말고 문서·spec을 고친 뒤 다시 만드세요.
-- FK는 90_foreign_keys.sql, 트리거는 91_triggers.sql에 있습니다.
-- =====================================================================
SET NAMES utf8mb4;

-- 고객 (6칸)
CREATE TABLE customer (
  customer_id                      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '고객ID: 주문·개인정보·동의·세션이 가리키는 번호. 탈퇴해도 남아서 주문 기록이 끊기지 않아요',
  customer_type                    VARCHAR(71) NOT NULL COMMENT '고객 구분: 회원 또는 비회원. (고객ID, 구분) UK를 복합 FK로 가리켜 구분을 바꿀 수 없게 해요',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자 ("구분:ID" 형식)',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (customer_id),
  UNIQUE KEY uk_customer_1 (customer_id, customer_type) /* C-01 복합 FK 대상 */,
  CONSTRAINT ck_customer_customer_type_grp CHECK (customer_type IS NULL OR LEFT(customer_type, 14) = 'CUSTOMER_TYPE.')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='고객';

-- 회원 (7칸)
CREATE TABLE member (
  member_id                        BIGINT UNSIGNED NOT NULL COMMENT '회원ID: 고객ID와 같은 값(고객 1:1)',
  status                           VARCHAR(71) NOT NULL DEFAULT 'MEMBER_STATUS.ACTIVE' COMMENT '회원 상태: 정상, 정지, 탈퇴 요청, 탈퇴. 상태 이력을 넣으면 트리거가 바꿔요(직접 수정 금지)',
  pg_customer_key                  CHAR(36) NOT NULL COMMENT '결제사 고객 키: 토스 위젯용 무작위 UUID. 순번 ID를 보내면 남의 값을 추측할 수 있어서 따로 둬요. 바꿀 수 없어요',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 이메일 인증까지 끝나야 생기므로 가입 일시 역할',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (member_id),
  UNIQUE KEY uk_member_1 (pg_customer_key) /* C-81 */,
  CONSTRAINT ck_member_status_grp CHECK (status IS NULL OR LEFT(status, 14) = 'MEMBER_STATUS.'),
  CONSTRAINT ck_member_pg_key_uuid CHECK (REGEXP_LIKE(pg_customer_key, '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$', 'c')) /* C-81 */,
  CONSTRAINT ck_member_pg_key_not_id CHECK (pg_customer_key <> CAST(member_id AS CHAR)) /* C-81 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='회원';

-- 비회원 (12칸)
CREATE TABLE guest (
  guest_id                         BIGINT UNSIGNED NOT NULL COMMENT '비회원ID: 고객ID와 같은 값. 비회원 주문 1건 = 비회원 1명',
  lookup_password_hash             VARCHAR(255) NOT NULL COMMENT '주문 조회 비밀번호 해시: 조회의 유일한 수단. bcrypt로만 저장',
  lookup_fail_count                INT NOT NULL DEFAULT 0 COMMENT '연속 조회 실패 횟수: 0~5. 5번이면 잠가요. 잠금이 끝난 뒤 첫 시도에서 0으로 돌아가요',
  lookup_locked_at                 DATETIME(3) NULL COMMENT '조회 잠금 일시: 30분 뒤 자동 해제를 계산하려고 둬요. 실패가 5면 필수',
  claimed_member_id                BIGINT UNSIGNED NULL COMMENT '연결된 회원ID: 가입 후 이 주문을 가져간 회원. 한 번만 정할 수 있어요',
  claimed_at                       DATETIME(3) NULL COMMENT '회원 연결 일시: 가져간 때. 분쟁의 근거예요',
  destroy_scheduled_at             DATETIME(3) NULL COMMENT '개인정보 파기 예정 일시: 결제 전 만료·취소 + 1일. 결제하면 비우고, 모든 줄이 끝나고 환불도 끝난 날 + 90일로 채워요. 살아 있는 결제·열린 클레임이 있으면 파기 작업이 건너뛰어요',
  status                           VARCHAR(71) NOT NULL DEFAULT 'GUEST_STATUS.ACTIVE' COMMENT '비회원 상태: 사용, 회원 연결됨, 개인정보 파기',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (guest_id),
  KEY ix_guest_1 (destroy_scheduled_at),
  CONSTRAINT ck_guest_status_grp CHECK (status IS NULL OR LEFT(status, 13) = 'GUEST_STATUS.'),
  CONSTRAINT ck_guest_fail_range CHECK (lookup_fail_count BETWEEN 0 AND 5) /* C-10 */,
  CONSTRAINT ck_guest_locked CHECK (lookup_fail_count < 5 OR lookup_locked_at IS NOT NULL) /* C-10 */,
  CONSTRAINT ck_guest_claimed_pair CHECK ((claimed_member_id IS NULL) = (claimed_at IS NULL)) /* C-08 */,
  CONSTRAINT ck_guest_claimed_status CHECK (status <> 'GUEST_STATUS.CLAIMED' OR claimed_member_id IS NOT NULL) /* C-08 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='비회원';

-- 고객 개인정보 (18칸)
CREATE TABLE customer_privacy (
  customer_id                      BIGINT UNSIGNED NOT NULL COMMENT '고객ID: 고객 1:1. 개인정보만 모아 권한을 막고, 파기할 때 이 행만 비워요',
  customer_type                    VARCHAR(71) NOT NULL COMMENT '고객 구분: 고객에서 복사. (고객ID, 구분) 복합 FK. 회원·비회원별 필수 칸을 CHECK로 검사해요',
  name_encrypted                   VARBINARY(1024) NULL COMMENT '이름 암호문: 배송·CS용. 필수',
  name_masked                      VARCHAR(50) NULL COMMENT '이름 표시값: 목록 화면용 (홍*동)',
  birth_date_encrypted             VARBINARY(1024) NULL COMMENT '생년월일 암호문: 회원만 필수. 만 19세 이상 확인의 근거',
  birth_month_day                  CHAR(4) NULL COMMENT '생일 월일: 회원만. 생일 쿠폰 대상 검색용 (0315)',
  phone_encrypted                  VARBINARY(1024) NULL COMMENT '휴대폰 번호 암호문: 배송 연락·알림. 필수',
  phone_hash                       CHAR(64) NULL COMMENT '휴대폰 번호 검색값: CS가 번호로 고객 찾기',
  phone_masked                     VARCHAR(20) NULL COMMENT '휴대폰 번호 표시값: 010--1234',
  email_encrypted                  VARBINARY(1024) NULL COMMENT '이메일 암호문: 인증·재설정·알림 발송. 필수 (소셜 가입도 이메일 인증 필수)',
  email_hash                       CHAR(64) NULL COMMENT '이메일 검색값: 회원이고 보관 상태인 행만 중복 금지(함수 인덱스). 재설정 메일 대상이 하나로 정해져요',
  email_masked                     VARCHAR(100) NULL COMMENT '이메일 표시값: hon*@naver.com',
  status                           VARCHAR(71) NOT NULL DEFAULT 'PRIVACY_STATUS.KEPT' COMMENT '개인정보 상태: 보관 또는 파기. 파기면 위 칸들이 모두 비어 있어야 해요',
  destroyed_at                     DATETIME(3) NULL COMMENT '개인정보 파기 일시: 파기의 증거',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (customer_id),
  UNIQUE KEY uk_customer_privacy_1 (((CASE WHEN customer_type = 'CUSTOMER_TYPE.MEMBER' AND status = 'PRIVACY_STATUS.KEPT' THEN email_hash END))) /* C-96 회원·보관 행만 이메일 중복 금지 */,
  KEY ix_customer_privacy_1 (phone_hash),
  KEY ix_customer_privacy_2 (email_hash),
  CONSTRAINT ck_customer_privacy_customer_type_grp CHECK (customer_type IS NULL OR LEFT(customer_type, 14) = 'CUSTOMER_TYPE.'),
  CONSTRAINT ck_customer_privacy_status_grp CHECK (status IS NULL OR LEFT(status, 15) = 'PRIVACY_STATUS.'),
  CONSTRAINT ck_customer_privacy_member_required CHECK (NOT (customer_type = 'CUSTOMER_TYPE.MEMBER' AND status = 'PRIVACY_STATUS.KEPT') OR (name_encrypted IS NOT NULL AND birth_date_encrypted IS NOT NULL AND birth_month_day IS NOT NULL AND phone_encrypted IS NOT NULL AND email_encrypted IS NOT NULL)) /* C-12 */,
  CONSTRAINT ck_customer_privacy_guest_no_birth CHECK (customer_type <> 'CUSTOMER_TYPE.GUEST' OR (birth_date_encrypted IS NULL AND birth_month_day IS NULL)) /* C-13 */,
  CONSTRAINT ck_customer_privacy_guest_required CHECK (NOT (customer_type = 'CUSTOMER_TYPE.GUEST' AND status = 'PRIVACY_STATUS.KEPT') OR (name_encrypted IS NOT NULL AND phone_encrypted IS NOT NULL AND email_encrypted IS NOT NULL)) /* C-13 */,
  CONSTRAINT ck_customer_privacy_destroyed CHECK ((status = 'PRIVACY_STATUS.KEPT' AND destroyed_at IS NULL) OR (status = 'PRIVACY_STATUS.DESTROYED' AND destroyed_at IS NOT NULL AND name_encrypted IS NULL AND name_masked IS NULL AND birth_date_encrypted IS NULL AND birth_month_day IS NULL AND phone_encrypted IS NULL AND phone_hash IS NULL AND phone_masked IS NULL AND email_encrypted IS NULL AND email_hash IS NULL AND email_masked IS NULL)) /* C-15 */,
  CONSTRAINT ck_customer_privacy_month_day CHECK (birth_month_day IS NULL OR (REGEXP_LIKE(birth_month_day, '^(0[1-9]|1[0-2])(0[1-9]|[12][0-9]|3[01])$') AND birth_month_day NOT IN ('0230','0231','0431','0631','0931','1131'))) /* C-16 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='고객 개인정보';

-- 로그인 수단 (13칸)
CREATE TABLE login_method (
  login_method_id                  BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '로그인 수단ID: 수단 1개마다 붙는 번호',
  member_id                        BIGINT UNSIGNED NOT NULL COMMENT '회원ID: 회원 1 : N 수단. (회원ID, 수단 구분) UK라 카카오를 두 번 연결할 수 없어요',
  login_method_type                VARCHAR(71) NOT NULL COMMENT '로그인 수단 구분: 자체, 카카오, 네이버, 구글',
  provider_account_id              VARCHAR(100) NULL COMMENT '외부 계정 식별값: 소셜이 준 고유 번호. (구분, 식별값) UK',
  login_id                         VARCHAR(16) NULL COMMENT '로그인 아이디: 자체 로그인만. 소문자 영문으로 시작하는 4~16자',
  password_hash                    VARCHAR(255) NULL COMMENT '비밀번호 해시: 자체 로그인만. bcrypt·argon2 형식만',
  password_changed_at              DATETIME(3) NULL COMMENT '비밀번호 변경 일시: 해킹 의심 문의의 근거. 로그인 실패·성공 때도 행이 수정돼서 수정일시로 대신할 수 없어요',
  fail_count                       INT NOT NULL DEFAULT 0 COMMENT '연속 로그인 실패 횟수: 0~10. 10번이면 잠금',
  status                           VARCHAR(71) NOT NULL DEFAULT 'LOGIN_METHOD_STATUS.ACTIVE' COMMENT '로그인 수단 상태: 사용 또는 잠금. 잠기면 자체 로그인만 막혀요. 연결 해제는 행 삭제(마지막 수단은 삭제 금지, 탈퇴면 허용)',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 연결 일시 역할',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (login_method_id),
  UNIQUE KEY uk_login_method_1 (member_id, login_method_type) /* C-29 */,
  UNIQUE KEY uk_login_method_2 (login_method_type, provider_account_id) /* C-24 */,
  UNIQUE KEY uk_login_method_3 (login_id) /* C-23 */,
  CONSTRAINT ck_login_method_login_method_type_grp CHECK (login_method_type IS NULL OR LEFT(login_method_type, 18) = 'LOGIN_METHOD_TYPE.'),
  CONSTRAINT ck_login_method_status_grp CHECK (status IS NULL OR LEFT(status, 20) = 'LOGIN_METHOD_STATUS.'),
  CONSTRAINT ck_login_method_own_or_social CHECK ((login_method_type = 'LOGIN_METHOD_TYPE.OWN' AND login_id IS NOT NULL AND password_hash IS NOT NULL AND provider_account_id IS NULL) OR (login_method_type <> 'LOGIN_METHOD_TYPE.OWN' AND login_id IS NULL AND password_hash IS NULL AND provider_account_id IS NOT NULL)) /* C-22 */,
  CONSTRAINT ck_login_method_login_id CHECK (login_id IS NULL OR REGEXP_LIKE(login_id, '^[a-z][a-z0-9]{3,15}$', 'c')) /* C-23, C-25 */,
  CONSTRAINT ck_login_method_pw_format CHECK (password_hash IS NULL OR REGEXP_LIKE(password_hash, '^([$]2[aby][$]|[$]argon2(id|i|d)[$])', 'c')) /* C-26 */,
  CONSTRAINT ck_login_method_fail_range CHECK (fail_count BETWEEN 0 AND 10) /* C-27 */,
  CONSTRAINT ck_login_method_locked CHECK (status <> 'LOGIN_METHOD_STATUS.LOCKED' OR (fail_count = 10 AND login_method_type = 'LOGIN_METHOD_TYPE.OWN')) /* C-27 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='로그인 수단';

-- 세션 (14칸)
CREATE TABLE session (
  session_id                       BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '세션ID: 통행증 1개마다 붙는 번호',
  customer_id                      BIGINT UNSIGNED NOT NULL COMMENT '고객ID: 회원·비회원 모두 고객이라 이 칸 하나로 가리켜요',
  customer_type                    VARCHAR(71) NOT NULL COMMENT '고객 구분: 고객에서 복사. (고객ID, 구분) 복합 FK',
  session_type                     VARCHAR(71) NOT NULL COMMENT '세션 구분: 로그인, 비회원 결제, 비회원 조회. 로그인이면 고객 구분이 회원이어야 해요(CHECK)',
  session_token_hash               CHAR(64) NOT NULL COMMENT '세션 토큰 검색값: 쿠키 값의 해시. DB가 유출돼도 남의 로그인을 가로챌 수 없어요',
  is_remember_login                TINYINT(1) NOT NULL DEFAULT 0 COMMENT '로그인 상태 유지 여부: 로그인 세션만 의미가 있어요(비회원은 항상 "아니오"). 예면 30일 연장, 아니면 12시간 고정',
  login_method_type                VARCHAR(71) NULL COMMENT '로그인 수단 구분: 로그인 세션만 필수. 해킹 의심 때 어떤 수단이 뚫렸는지 판단해요. 수단 행이 삭제될 수 있어서 FK가 아닌 복사 값이에요',
  expires_at                       DATETIME(3) NOT NULL COMMENT '세션 만료 일시: 로그인 30일·12시간, 비회원 결제 60분, 조회 30분. 만료는 이 칸으로 계산해요',
  ip_masked                        VARCHAR(100) NULL COMMENT '접속 IP 표시값: 로그인 기록 보관(검증 필요). 끝난 세션도 3개월 남겨요',
  status                           VARCHAR(71) NOT NULL DEFAULT 'SESSION_STATUS.ACTIVE' COMMENT '세션 상태: 사용, 종료(로그아웃·조회 끝), 강제 종료(비밀번호 변경·주문 가져가기·탈퇴·파기)',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 로그인·발급 시각',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 끝난 뒤에는 수정되지 않아서 종료 시각 역할',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (session_id),
  UNIQUE KEY uk_session_1 (session_token_hash) /* C-66 */,
  KEY ix_session_1 (customer_id, status),
  KEY ix_session_2 (expires_at),
  CONSTRAINT ck_session_customer_type_grp CHECK (customer_type IS NULL OR LEFT(customer_type, 14) = 'CUSTOMER_TYPE.'),
  CONSTRAINT ck_session_session_type_grp CHECK (session_type IS NULL OR LEFT(session_type, 13) = 'SESSION_TYPE.'),
  CONSTRAINT ck_session_is_remember_login_bool CHECK (is_remember_login IN (0, 1)),
  CONSTRAINT ck_session_login_method_type_grp CHECK (login_method_type IS NULL OR LEFT(login_method_type, 18) = 'LOGIN_METHOD_TYPE.'),
  CONSTRAINT ck_session_status_grp CHECK (status IS NULL OR LEFT(status, 15) = 'SESSION_STATUS.'),
  CONSTRAINT ck_session_login_member CHECK (session_type <> 'SESSION_TYPE.LOGIN' OR (customer_type = 'CUSTOMER_TYPE.MEMBER' AND login_method_type IS NOT NULL)) /* C-30 로그인 세션은 회원만, 수단 필수 */,
  CONSTRAINT ck_session_guest_session CHECK (session_type = 'SESSION_TYPE.LOGIN' OR (is_remember_login = 0 AND login_method_type IS NULL)),
  CONSTRAINT ck_session_expires_after CHECK (expires_at > created_at) /* C-30 */,
  CONSTRAINT ck_session_expires_limit CHECK ((session_type = 'SESSION_TYPE.LOGIN' AND is_remember_login = 1 AND expires_at <= updated_at + INTERVAL 30 DAY) OR (session_type = 'SESSION_TYPE.LOGIN' AND is_remember_login = 0 AND expires_at <= created_at + INTERVAL 12 HOUR) OR (session_type = 'SESSION_TYPE.GUEST_CHECKOUT' AND expires_at <= created_at + INTERVAL 60 MINUTE) OR (session_type = 'SESSION_TYPE.GUEST_LOOKUP' AND expires_at <= created_at + INTERVAL 30 MINUTE)) /* C-30, C-67 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='세션';

-- 회원 배송지 주소록 (14칸)
CREATE TABLE member_address (
  member_id                        BIGINT UNSIGNED NOT NULL COMMENT '회원ID: 비회원은 주소록 없음',
  address_seq                      INT UNSIGNED NOT NULL COMMENT '배송지 순번: 회원마다 1부터, 최대 20개',
  address_alias                    VARCHAR(30) NULL COMMENT '배송지 별칭: 집, 회사',
  recipient_name_encrypted         VARBINARY(1024) NOT NULL COMMENT '받는 사람 이름 암호문: 회원 본인이 아닐 수 있어요',
  recipient_phone_encrypted        VARBINARY(1024) NOT NULL COMMENT '받는 사람 연락처 암호문: 택배 기사 연락용',
  zip_code                         CHAR(5) NOT NULL COMMENT '우편번호: 숫자 5자리. 배송 구역(제주·도서산간) 판단',
  road_address                     VARCHAR(300) NOT NULL COMMENT '도로명 주소: 주소 검색 API 값. 참고 항목은 뒤에 붙여 저장',
  detail_address_encrypted         VARBINARY(1024) NOT NULL COMMENT '상세 주소 암호문: 101동 202호',
  is_default                       TINYINT(1) NOT NULL DEFAULT 0 COMMENT '기본 배송지 여부: 회원당 최대 1개(조건부 UK)',
  delivery_request_encrypted       VARBINARY(1024) NULL COMMENT '배송 요청 사항 암호문: 공동현관 비밀번호를 적는 고객이 있어서 암호화',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (member_id, address_seq),
  UNIQUE KEY uk_member_address_1 (((CASE WHEN is_default = 1 THEN member_id END))) /* C-39 기본 배송지 1개 */,
  CONSTRAINT ck_member_address_is_default_bool CHECK (is_default IN (0, 1)),
  CONSTRAINT ck_member_address_zip CHECK (REGEXP_LIKE(zip_code, '^[0-9]{5}$')) /* C-40 */,
  CONSTRAINT ck_member_address_seq CHECK (address_seq BETWEEN 1 AND 20) /* C-38 (최대 20개는 앱) */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='회원 배송지 주소록';

-- 약관 (12칸)
CREATE TABLE terms (
  terms_id                         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '약관ID: 약관 1버전마다 1행',
  terms_type                       VARCHAR(71) NOT NULL COMMENT '약관 구분: 이용약관, 개인정보 수집·이용, 비회원 개인정보, 마케팅 수신, 구매 조건(만 19세 확인 문구 포함), 에이전트 이용 약관, 관리자 보안 서약',
  terms_version                    VARCHAR(10) NOT NULL COMMENT '약관 버전: 1.0, 1.1',
  terms_title                      VARCHAR(200) NOT NULL COMMENT '약관 제목: 동의 화면 제목',
  terms_content                    MEDIUMTEXT NOT NULL COMMENT '약관 본문: 동의 당시 원문. 확정 뒤 수정 금지(트리거)',
  is_required                      TINYINT(1) NOT NULL DEFAULT 0 COMMENT '필수 동의 여부: 필수에 동의하지 않으면 가입·주문 불가',
  start_at                         DATETIME(3) NOT NULL COMMENT '약관 시행 시작 일시: (구분, 시작 일시) UK. 미리 공지하려고 미래 날짜로 등록해요. 현재 버전 = 시행이 시작된 가장 최근 확정 버전',
  status                           VARCHAR(71) NOT NULL DEFAULT 'TERMS_STATUS.DRAFT' COMMENT '약관 상태: 작성 중 또는 확정',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (terms_id),
  UNIQUE KEY uk_terms_1 (terms_type, terms_version),
  UNIQUE KEY uk_terms_2 (terms_type, start_at) /* C-60 */,
  CONSTRAINT ck_terms_terms_type_grp CHECK (terms_type IS NULL OR LEFT(terms_type, 11) = 'TERMS_TYPE.'),
  CONSTRAINT ck_terms_is_required_bool CHECK (is_required IN (0, 1)),
  CONSTRAINT ck_terms_status_grp CHECK (status IS NULL OR LEFT(status, 13) = 'TERMS_STATUS.')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='약관';

-- 고객 약관 동의 이력 (9칸)
CREATE TABLE customer_consent (
  consent_id                       BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '약관 동의 이력ID: 동의·철회 1번마다 1행. 추가만 해요',
  customer_id                      BIGINT UNSIGNED NOT NULL COMMENT '고객ID: 회원·비회원 모두',
  terms_id                         BIGINT UNSIGNED NOT NULL COMMENT '약관ID: 어느 약관의 어느 버전인지',
  consent_action_type              VARCHAR(71) NOT NULL COMMENT '동의 행위 구분: 동의 또는 철회. 현재 상태 = 마지막 행. 필수 약관은 철회 불가',
  ip_masked                        VARCHAR(100) NULL COMMENT '접속 IP 표시값: 본인이 동의했다는 증거',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 동의·철회 일시 역할. 광고 수신 동의 2년 재확인 기준(검증 필요)',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (consent_id),
  KEY ix_customer_consent_1 (customer_id, terms_id),
  CONSTRAINT ck_customer_consent_consent_action_type_grp CHECK (consent_action_type IS NULL OR LEFT(consent_action_type, 20) = 'CONSENT_ACTION_TYPE.')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='고객 약관 동의 이력';

-- 이메일 인증 (12칸)
CREATE TABLE email_verification (
  email_verification_id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '이메일 인증ID: 요청 1번마다 1행',
  member_id                        BIGINT UNSIGNED NULL COMMENT '회원ID: 재설정·이메일 변경이면 필수. 가입은 완료 때 채워요(같은 인증으로 두 번 가입 금지)',
  email_hash                       CHAR(64) NOT NULL COMMENT '이메일 검색값: 가입 중에는 이메일로 찾아요',
  verification_purpose_type        VARCHAR(71) NOT NULL COMMENT '이메일 인증 목적 구분: 가입, 비밀번호 재설정, 이메일 변경',
  code_hash                        CHAR(64) NOT NULL COMMENT '인증 코드 해시: 6자리 코드의 해시',
  expires_at                       DATETIME(3) NOT NULL COMMENT '인증 만료 일시: 생성 + 10분',
  fail_count                       INT NOT NULL DEFAULT 0 COMMENT '인증 실패 횟수: 5번이면 무효',
  status                           VARCHAR(71) NOT NULL DEFAULT 'EMAIL_VERIFICATION_STATUS.PENDING' COMMENT '이메일 인증 상태: 대기, 완료, 무효. 대기는 (이메일, 목적)당 1개(조건부 UK)',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 요청 일시',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 완료 일시 역할',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (email_verification_id),
  UNIQUE KEY uk_email_verification_1 ((CASE WHEN status = 'EMAIL_VERIFICATION_STATUS.PENDING' THEN email_hash END), (CASE WHEN status = 'EMAIL_VERIFICATION_STATUS.PENDING' THEN verification_purpose_type END)) /* C-94 대기 인증은 (이메일, 목적)당 1개 */,
  KEY ix_email_verification_1 (member_id),
  KEY ix_email_verification_2 (created_at),
  CONSTRAINT ck_email_verification_verification_purpose_type_grp CHECK (verification_purpose_type IS NULL OR LEFT(verification_purpose_type, 26) = 'VERIFICATION_PURPOSE_TYPE.'),
  CONSTRAINT ck_email_verification_status_grp CHECK (status IS NULL OR LEFT(status, 26) = 'EMAIL_VERIFICATION_STATUS.'),
  CONSTRAINT ck_email_verification_member_required CHECK (verification_purpose_type = 'VERIFICATION_PURPOSE_TYPE.SIGNUP' OR member_id IS NOT NULL) /* C-92 */,
  CONSTRAINT ck_email_verification_signup_done CHECK (NOT (verification_purpose_type = 'VERIFICATION_PURPOSE_TYPE.SIGNUP' AND status = 'EMAIL_VERIFICATION_STATUS.DONE') OR member_id IS NOT NULL) /* C-92 */,
  CONSTRAINT ck_email_verification_fail_range CHECK (fail_count BETWEEN 0 AND 5 AND (fail_count < 5 OR status = 'EMAIL_VERIFICATION_STATUS.INVALID')) /* C-94 */,
  CONSTRAINT ck_email_verification_expires CHECK (expires_at > created_at AND expires_at <= created_at + INTERVAL 10 MINUTE) /* C-94 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='이메일 인증';

-- 회원 상태 이력 (12칸)
CREATE TABLE member_status_history (
  member_id                        BIGINT UNSIGNED NOT NULL COMMENT '회원ID: 상태가 바뀐 회원',
  status_history_seq               INT UNSIGNED NOT NULL COMMENT '회원 상태 이력 순번: 회원마다 1부터',
  before_status                    VARCHAR(71) NULL COMMENT '변경 전 회원 상태: 가입이면 비어 있어요. 한 행 안에 전·후가 있어서 허용된 변경인지 CHECK로 검사해요(정지 → 탈퇴 요청 금지 등)',
  after_status                     VARCHAR(71) NOT NULL COMMENT '변경 후 회원 상태: 이 행을 넣으면 트리거가 회원 상태와 에이전트 위임을 바꿔요(정지·탈퇴 요청 → 위임 일시 정지, 해제 → 재개, 탈퇴 → 철회)',
  change_reason_type               VARCHAR(71) NOT NULL COMMENT '회원 상태 변경 사유 구분: 가입, 본인 신청, 부정 이용, 관리자 해제, 탈퇴 철회, 탈퇴 완료',
  change_reason                    VARCHAR(500) NULL COMMENT '회원 상태 변경 사유 상세: 정지면 필수',
  changed_by_type                  VARCHAR(71) NOT NULL COMMENT '처리자 구분: 고객, 관리자, 시스템',
  changed_by_id                    BIGINT UNSIGNED NULL COMMENT '처리자ID: 고객·관리자면 필수. 섞여 있어서 FK 없음',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 상태 변경 일시 역할',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (member_id, status_history_seq),
  CONSTRAINT ck_member_status_history_before_status_grp CHECK (before_status IS NULL OR LEFT(before_status, 14) = 'MEMBER_STATUS.'),
  CONSTRAINT ck_member_status_history_after_status_grp CHECK (after_status IS NULL OR LEFT(after_status, 14) = 'MEMBER_STATUS.'),
  CONSTRAINT ck_member_status_history_change_reason_type_grp CHECK (change_reason_type IS NULL OR LEFT(change_reason_type, 26) = 'MEMBER_STATUS_REASON_TYPE.'),
  CONSTRAINT ck_member_status_history_changed_by_type_grp CHECK (changed_by_type IS NULL OR LEFT(changed_by_type, 11) = 'ACTOR_TYPE.'),
  CONSTRAINT ck_member_status_history_changed_by_type_in CHECK (changed_by_type IS NULL OR changed_by_type IN ('ACTOR_TYPE.CUSTOMER','ACTOR_TYPE.ADMIN','ACTOR_TYPE.SYSTEM')),
  CONSTRAINT ck_member_status_history_allowed_pair CHECK ((before_status IS NULL AND after_status = 'MEMBER_STATUS.ACTIVE') OR (before_status = 'MEMBER_STATUS.ACTIVE' AND after_status IN ('MEMBER_STATUS.SUSPENDED','MEMBER_STATUS.WITHDRAW_REQUESTED')) OR (before_status = 'MEMBER_STATUS.SUSPENDED' AND after_status = 'MEMBER_STATUS.ACTIVE') OR (before_status = 'MEMBER_STATUS.WITHDRAW_REQUESTED' AND after_status IN ('MEMBER_STATUS.ACTIVE','MEMBER_STATUS.WITHDRAWN'))) /* C-03, C-88 */,
  CONSTRAINT ck_member_status_history_suspend_reason CHECK (after_status <> 'MEMBER_STATUS.SUSPENDED' OR change_reason IS NOT NULL) /* C-45 */,
  CONSTRAINT ck_member_status_history_actor_id CHECK ((changed_by_type IN ('ACTOR_TYPE.CUSTOMER','ACTOR_TYPE.ADMIN') AND changed_by_id IS NOT NULL) OR (changed_by_type = 'ACTOR_TYPE.SYSTEM' AND changed_by_id IS NULL)) /* C-46 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='회원 상태 이력';

-- 회원 탈퇴 (14칸)
CREATE TABLE member_withdrawal (
  withdrawal_id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '회원 탈퇴ID: 철회 후 다시 신청할 수 있어서 따로 둬요',
  member_id                        BIGINT UNSIGNED NOT NULL COMMENT '회원ID: 진행 중(보류·유예) 탈퇴는 회원당 1건(조건부 UK)',
  withdraw_reason_type             VARCHAR(71) NOT NULL COMMENT '탈퇴 사유 구분: 상품 불만, 배송 불만, 이용 빈도 낮음, 개인정보 우려, 기타',
  withdraw_reason                  VARCHAR(500) NULL COMMENT '탈퇴 사유 상세: "기타"일 때 직접 입력',
  status                           VARCHAR(71) NOT NULL COMMENT '회원 탈퇴 상태: 보류, 유예, 완료, 철회 (트리거가 순서를 검사)',
  hold_reason                      VARCHAR(500) NULL COMMENT '탈퇴 보류 사유: 진행 중 주문·환불. 보류면 필수',
  grace_end_at                     DATETIME(3) NULL COMMENT '유예 종료 일시: 유예로 바뀐 때 + 7일. 보류 중에는 비어 있어요. 유예로 바뀔 때 포인트·쿠폰 소멸을 다시 안내해요',
  rejoin_email_hash                CHAR(64) NULL COMMENT '탈퇴자 이메일 검색값: 개인정보를 파기하기 전에 복사해요. 같은 이메일로 다시 가입하면 가입 쿠폰을 주지 않아요',
  rejoin_login_key_hash            CHAR(64) NULL COMMENT '로그인 식별 검색값: 자체 아이디(소문자로 바꾼 뒤) 또는 가입 때 쓴 소셜 계정의 해시예요. 다른 사람이 그 아이디로 사칭하는 걸 막아요(이메일까지 같으면 본인으로 보고 허용). 소셜이 여러 개면 하나만 남는 한계가 있어요',
  rejoin_check_end_at              DATETIME(3) NULL COMMENT '재가입 확인 종료 일시: 완료 + 90일. 지나면 검색값 2개를 지워요',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 탈퇴 신청 일시 역할',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (withdrawal_id),
  UNIQUE KEY uk_member_withdrawal_1 (((CASE WHEN status IN ('WITHDRAWAL_STATUS.HOLD','WITHDRAWAL_STATUS.GRACE') THEN member_id END))) /* C-47 진행 중 탈퇴 1건 */,
  KEY ix_member_withdrawal_1 (member_id),
  KEY ix_member_withdrawal_2 (rejoin_email_hash),
  KEY ix_member_withdrawal_3 (rejoin_login_key_hash),
  KEY ix_member_withdrawal_4 (grace_end_at),
  CONSTRAINT ck_member_withdrawal_withdraw_reason_type_grp CHECK (withdraw_reason_type IS NULL OR LEFT(withdraw_reason_type, 21) = 'WITHDRAW_REASON_TYPE.'),
  CONSTRAINT ck_member_withdrawal_status_grp CHECK (status IS NULL OR LEFT(status, 18) = 'WITHDRAWAL_STATUS.'),
  CONSTRAINT ck_member_withdrawal_etc_reason CHECK (withdraw_reason_type <> 'WITHDRAW_REASON_TYPE.ETC' OR withdraw_reason IS NOT NULL),
  CONSTRAINT ck_member_withdrawal_hold_reason CHECK (status <> 'WITHDRAWAL_STATUS.HOLD' OR hold_reason IS NOT NULL) /* C-49 */,
  CONSTRAINT ck_member_withdrawal_grace_end CHECK (status NOT IN ('WITHDRAWAL_STATUS.GRACE','WITHDRAWAL_STATUS.DONE') OR grace_end_at IS NOT NULL) /* C-49 */,
  CONSTRAINT ck_member_withdrawal_rejoin CHECK (status <> 'WITHDRAWAL_STATUS.DONE' OR rejoin_check_end_at IS NOT NULL) /* C-36 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='회원 탈퇴';
