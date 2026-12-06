-- =====================================================================
-- 10_admin.sql : 테이블 8개 · 124칸 (MySQL 8.4, 축소 설계)
-- 설계: docs/design/reduced/10-admin.md
-- 이 파일은 sql/gen/generate.js가 만듭니다. 직접 고치지 말고 문서·spec을 고친 뒤 다시 만드세요.
-- FK는 90_foreign_keys.sql, 트리거는 91_triggers.sql에 있습니다.
-- =====================================================================
SET NAMES utf8mb4;

-- 관리자 (26칸)
CREATE TABLE admin (
  admin_id                         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '관리자ID: 다른 도메인의 승인자·판정자·작업자 칸이 가리켜요',
  admin_type                       VARCHAR(71) NOT NULL COMMENT '관리자 구분: 직원 또는 시스템. 시스템은 로그인·역할이 없어요(주문 만료 작업, 결제 대사 작업 등)',
  system_job_code                  VARCHAR(50) NULL COMMENT '시스템 작업 코드: 시스템이면 필수. ORDER_EXPIRE, ADMIN_CLEANUP',
  login_email                      VARCHAR(200) NULL COMMENT '로그인 이메일: 직원이면 필수, 회사 도메인만. 재입사는 같은 행을 다시 써요',
  admin_name                       VARCHAR(100) NOT NULL COMMENT '관리자 이름: 시스템은 작업 이름',
  department_name                  VARCHAR(100) NULL COMMENT '소속 부서 이름: 표시용. 권한은 부서가 아니라 역할로 정해요',
  role_id                          BIGINT UNSIGNED NULL COMMENT '관리자 역할ID: 1인 1역할(역할 부여 테이블 대신). 직원이 사용이면 필수, 시스템·퇴사는 비어 있어요. 바꾸면 T26 검사 + 감사 로그',
  password_hash                    VARCHAR(255) NULL COMMENT '비밀번호 해시: 12자 이상. 시스템은 비어 있어요',
  password_changed_at              DATETIME(3) NULL COMMENT '비밀번호 변경 일시: 로그인 실패마다 수정일시가 바뀌어서 따로 둬요',
  is_password_reset_required       TINYINT(1) NOT NULL DEFAULT 0 COMMENT '비밀번호 재설정 필요 여부: 임시 비밀번호·유출 의심이면 예. 다음 로그인 때 꼭 바꿔요',
  temp_password_expires_at         DATETIME(3) NULL COMMENT '임시 비밀번호 만료 일시: 최고 관리자가 계정을 만들거나 비밀번호를 초기화할 때 + 24시간(초대 테이블 대신). 지나면 로그인 불가',
  fail_count                       INT NOT NULL DEFAULT 0 COMMENT '연속 로그인 실패 횟수: 0~5, 5면 잠겨요',
  locked_at                        DATETIME(3) NULL COMMENT '잠금 일시: 최고 관리자가 풀면 비워요',
  last_login_at                    DATETIME(3) NULL COMMENT '마지막 로그인 일시: 90일이 지나면 자동 정지',
  otp_secret_encrypted             VARBINARY(1024) NULL COMMENT 'OTP 비밀값 암호문: OTP 앱 1개(2단계 인증 수단 테이블 대신). 직원이 사용이면 필수. 분실하면 최고 관리자가 비워요(복구 코드 대신)',
  otp_registered_at                DATETIME(3) NULL COMMENT 'OTP 등록 일시: 등록을 마친 때. 휴대폰을 바꾸면 새로 바뀌어요',
  otp_last_used_step               BIGINT NULL COMMENT 'OTP 마지막 사용 칸: 마지막으로 받아 준 OTP의 30초 칸 번호. 이 칸 이하의 코드는 다시 받지 않아요(재사용 방지, V32)',
  security_pledge_terms_id         BIGINT UNSIGNED NULL COMMENT '보안 서약 약관ID: 동의한 서약문 버전(약관 구분이 "관리자 보안 서약"인 약관, C-87). 새 버전이 나오면 다음 로그인 때 다시 받아요',
  security_pledge_agreed_at        DATETIME(3) NULL COMMENT '보안 서약 동의 일시: 직원이 사용이면 필수',
  status                           VARCHAR(71) NOT NULL DEFAULT 'ADMIN_STATUS.REGISTERED' COMMENT '관리자 상태: 등록(임시 비밀번호 발급, 첫 로그인 전), 사용, 잠금, 정지, 퇴사',
  suspend_reason                   VARCHAR(300) NULL COMMENT '정지 사유: 정지면 필수',
  left_at                          DATETIME(3) NULL COMMENT '퇴사 일시: 퇴사면 필수. 세션 종료 + 역할·OTP 비움을 함께 해요',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (admin_id),
  UNIQUE KEY uk_admin_1 (system_job_code),
  UNIQUE KEY uk_admin_2 (login_email) /* AD-06 */,
  CONSTRAINT ck_admin_admin_type_grp CHECK (admin_type IS NULL OR LEFT(admin_type, 11) = 'ADMIN_TYPE.'),
  CONSTRAINT ck_admin_is_password_reset_required_bool CHECK (is_password_reset_required IN (0, 1)),
  CONSTRAINT ck_admin_status_grp CHECK (status IS NULL OR LEFT(status, 13) = 'ADMIN_STATUS.'),
  CONSTRAINT ck_admin_type_pair CHECK ((admin_type = 'ADMIN_TYPE.STAFF' AND login_email IS NOT NULL AND system_job_code IS NULL) OR (admin_type = 'ADMIN_TYPE.SYSTEM' AND system_job_code IS NOT NULL AND login_email IS NULL)) /* AD-02 */,
  CONSTRAINT ck_admin_staff_active CHECK (admin_type <> 'ADMIN_TYPE.STAFF' OR status <> 'ADMIN_STATUS.ACTIVE' OR (password_hash IS NOT NULL AND security_pledge_terms_id IS NOT NULL AND security_pledge_agreed_at IS NOT NULL AND otp_secret_encrypted IS NOT NULL AND role_id IS NOT NULL)) /* AD-03, AD-17 */,
  CONSTRAINT ck_admin_system_empty CHECK (admin_type <> 'ADMIN_TYPE.SYSTEM' OR (password_hash IS NULL AND security_pledge_terms_id IS NULL AND otp_secret_encrypted IS NULL AND role_id IS NULL AND locked_at IS NULL AND last_login_at IS NULL)) /* AD-04, AD-41 */,
  CONSTRAINT ck_admin_reason CHECK ((status <> 'ADMIN_STATUS.SUSPENDED' OR suspend_reason IS NOT NULL) AND (status <> 'ADMIN_STATUS.LEFT' OR left_at IS NOT NULL)) /* AD-08 */,
  CONSTRAINT ck_admin_fail CHECK (fail_count BETWEEN 0 AND 5) /* AD-09 */,
  CONSTRAINT ck_admin_temp_password CHECK (temp_password_expires_at IS NULL OR is_password_reset_required = 1) /* AD-14 */,
  CONSTRAINT ck_admin_left_empty CHECK (status <> 'ADMIN_STATUS.LEFT' OR (role_id IS NULL AND otp_secret_encrypted IS NULL)) /* AD-12 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='관리자';

-- 관리자 세션 (16칸)
CREATE TABLE admin_session (
  admin_session_id                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '관리자 세션ID: 열람 기록·감사 로그가 가리켜요',
  admin_id                         BIGINT UNSIGNED NOT NULL COMMENT '관리자ID: 직원만',
  session_token_hash               CHAR(64) NOT NULL COMMENT '세션 토큰 검색값: 쿠키 값의 해시',
  device_name                      VARCHAR(200) NULL COMMENT '접속 기기 정보: "Chrome / Windows"',
  ip_hash                          CHAR(64) NOT NULL COMMENT '접속 IP 검색값: 허용 IP 판단',
  ip_masked                        VARCHAR(50) NULL COMMENT '접속 IP 표시값: 화면 표시용',
  is_allowed_ip                    TINYINT(1) NOT NULL DEFAULT 0 COMMENT '허용 IP 접속 여부: 공통 코드 "관리자 허용 IP"와 비교. 아니오면 개인정보 보기를 막아요',
  mfa_verified_at                  DATETIME(3) NULL COMMENT '마지막 2단계 인증 일시: 개인정보 보기·승인 전 10분 이내여야 해요',
  last_activity_at                 DATETIME(3) NOT NULL COMMENT '마지막 활동 일시: 30분 활동이 없으면 만료',
  expires_at                       DATETIME(3) NOT NULL COMMENT '세션 만료 일시: 생성 + 8시간',
  status                           VARCHAR(71) NOT NULL DEFAULT 'ADMIN_SESSION_STATUS.ACTIVE' COMMENT '관리자 세션 상태: 사용, 로그아웃, 만료, 강제 종료',
  ended_at                         DATETIME(3) NULL COMMENT '세션 종료 일시: 실제로 끝난 때(활동 때마다 수정일시가 바뀌어서 따로 둬요)',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 로그인 성공 일시 역할. 로그인 시도 기록 테이블 대신 접속기록으로 1년 이상 보관(검증 필요)',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (admin_session_id),
  UNIQUE KEY uk_admin_session_1 (session_token_hash),
  KEY ix_admin_session_1 (admin_id, status),
  CONSTRAINT ck_admin_session_is_allowed_ip_bool CHECK (is_allowed_ip IN (0, 1)),
  CONSTRAINT ck_admin_session_status_grp CHECK (status IS NULL OR LEFT(status, 21) = 'ADMIN_SESSION_STATUS.'),
  CONSTRAINT ck_admin_session_expires CHECK (expires_at <= created_at + INTERVAL 8 HOUR) /* AD-25 */,
  CONSTRAINT ck_admin_session_ended CHECK (status = 'ADMIN_SESSION_STATUS.ACTIVE' OR ended_at IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='관리자 세션';

-- 관리자 역할 (11칸)
CREATE TABLE admin_role (
  role_id                          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '관리자 역할ID: 관리자·역할 권한이 가리켜요',
  role_code                        VARCHAR(30) NOT NULL COMMENT '역할 코드: SUPER, PRODUCT_MD, CS, WAREHOUSE, FINANCE, MARKETING',
  role_name                        VARCHAR(50) NOT NULL COMMENT '역할 이름: "고객센터"',
  role_description                 VARCHAR(500) NULL COMMENT '역할 설명: 이 역할이 하는 일',
  is_super_admin                   TINYINT(1) NOT NULL DEFAULT 0 COMMENT '최고 관리자 여부: 이 역할의 사용 직원이 2명 미만이면 매일 알려요(OTP 초기화를 서로 해 줘야 해서)',
  is_system_role                   TINYINT(1) NOT NULL DEFAULT 0 COMMENT '기본 역할 여부: 처음 만든 6개는 지우거나 코드를 바꿀 수 없어요',
  status                           VARCHAR(71) NOT NULL DEFAULT 'USE_STATUS.ACTIVE' COMMENT '역할 상태: 사용 또는 중지. 그 역할 관리자가 없을 때만 중지',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (role_id),
  UNIQUE KEY uk_admin_role_1 (role_code),
  CONSTRAINT ck_admin_role_is_super_admin_bool CHECK (is_super_admin IN (0, 1)),
  CONSTRAINT ck_admin_role_is_system_role_bool CHECK (is_system_role IN (0, 1)),
  CONSTRAINT ck_admin_role_status_grp CHECK (status IS NULL OR LEFT(status, 11) = 'USE_STATUS.'),
  CONSTRAINT ck_admin_role_code CHECK (REGEXP_LIKE(role_code, '^[A-Z][A-Z0-9_]*$', 'c'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='관리자 역할';

-- 관리자 권한 기준 (13칸)
CREATE TABLE admin_permission (
  permission_id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '관리자 권한ID: 역할 권한이 가리켜요',
  permission_code                  VARCHAR(100) NOT NULL COMMENT '권한 코드: 대상.행위. refund.transfer.approve, privacy.separated.view. 앱이 이 코드로 검사해요',
  permission_name                  VARCHAR(100) NOT NULL COMMENT '권한 이름: "환불 직접 송금 승인"',
  permission_group_type            VARCHAR(71) NOT NULL COMMENT '권한 묶음 코드: 상품, 주문, 결제, 배송, 재고, 혜택, 환불, 에이전트, 고객, 관리자',
  is_approval_permission           TINYINT(1) NOT NULL DEFAULT 0 COMMENT '승인 권한 여부: 예면 작성자 ≠ 승인자도 검사해요',
  limit_unit_type                  VARCHAR(71) NOT NULL DEFAULT 'LIMIT_UNIT.NONE' COMMENT '한도 단위 코드: 없음, 금액, 할인율, 포인트, 건수. 승인 권한이 아니면 없음',
  is_privacy_permission            TINYINT(1) NOT NULL DEFAULT 0 COMMENT '개인정보 권한 여부: 예면 허용 IP + 10분 재인증 필요',
  permission_description           VARCHAR(500) NULL COMMENT '권한 설명: 관리자 화면 안내',
  status                           VARCHAR(71) NOT NULL DEFAULT 'USE_STATUS.ACTIVE' COMMENT '권한 상태: 사용 또는 사용 안 함',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (permission_id),
  UNIQUE KEY uk_admin_permission_1 (permission_code) /* AD-28 */,
  CONSTRAINT ck_admin_permission_permission_group_type_grp CHECK (permission_group_type IS NULL OR LEFT(permission_group_type, 17) = 'PERMISSION_GROUP.'),
  CONSTRAINT ck_admin_permission_is_approval_permission_bool CHECK (is_approval_permission IN (0, 1)),
  CONSTRAINT ck_admin_permission_limit_unit_type_grp CHECK (limit_unit_type IS NULL OR LEFT(limit_unit_type, 11) = 'LIMIT_UNIT.'),
  CONSTRAINT ck_admin_permission_is_privacy_permission_bool CHECK (is_privacy_permission IN (0, 1)),
  CONSTRAINT ck_admin_permission_status_grp CHECK (status IS NULL OR LEFT(status, 11) = 'USE_STATUS.'),
  CONSTRAINT ck_admin_permission_code CHECK (REGEXP_LIKE(permission_code, '^[a-z]+(\\.[a-z_]+)+$', 'c')) /* AD-28 대상.행위 */,
  CONSTRAINT ck_admin_permission_limit CHECK (is_approval_permission = 1 OR limit_unit_type = 'LIMIT_UNIT.NONE') /* AD-29 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='관리자 권한 기준';

-- 역할 권한 (9칸)
CREATE TABLE admin_role_permission (
  role_id                          BIGINT UNSIGNED NOT NULL COMMENT '관리자 역할ID: 어느 역할인지',
  permission_id                    BIGINT UNSIGNED NOT NULL COMMENT '관리자 권한ID: 준 권한',
  start_at                         DATETIME(3) NOT NULL COMMENT '적용 시작 일시: 종료 칸 없는 버전 행. 같은 (역할, 권한)에서 시작이 지난 최신 행이 지금 상태예요. 지난 행이 남아서 "승인 당시 한도"를 증명해요',
  limit_value                      DECIMAL(15,2) NULL COMMENT '권한 한도 값: 한도 단위가 없음이 아니면 필수이고 0보다 커요. 무제한은 없어요. 혜택·환불의 승인 한도가 여기 있어요',
  status                           VARCHAR(71) NOT NULL DEFAULT 'ROLE_PERMISSION_STATUS.GRANTED' COMMENT '역할 권한 상태: 부여 또는 회수. 권한을 빼면 회수 행을 새로 넣어요',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (role_id, permission_id, start_at),
  CONSTRAINT ck_admin_role_permission_status_grp CHECK (status IS NULL OR LEFT(status, 23) = 'ROLE_PERMISSION_STATUS.'),
  CONSTRAINT ck_admin_role_permission_limit CHECK (limit_value IS NULL OR limit_value > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='역할 권한';

-- 개인정보 열람 기록 (15칸)
CREATE TABLE privacy_access_log (
  privacy_access_id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '개인정보 열람 기록ID: 열람 1번. 고치거나 지우지 않고 1년 이상 보관',
  admin_id                         BIGINT UNSIGNED NOT NULL COMMENT '관리자ID: 연 직원',
  admin_session_id                 BIGINT UNSIGNED NOT NULL COMMENT '관리자 세션ID: 허용 IP 세션이어야 해요',
  target_customer_id               BIGINT UNSIGNED NULL COMMENT '대상 고객ID: 누구의 정보인지. 택배 기사처럼 고객이 아니면 비어 있어요',
  target_type                      VARCHAR(71) NOT NULL COMMENT '열람 대상 구분: 암호문이 있는 테이블: 고객 개인정보, 회원 배송지 주소록, 주문자 정보, 주문 배송지, 배송(대리 수령자), 회수(수거지), 환불(계좌), 분리 보관 정보',
  target_ref_text                  VARCHAR(200) NOT NULL COMMENT '열람 대상 참조: "주문 20261201-00000123 배송지"',
  accessed_fields_text             VARCHAR(300) NOT NULL COMMENT '열람 항목: "이름, 휴대폰 번호, 상세 주소"',
  access_reason_type               VARCHAR(71) NOT NULL COMMENT '열람 사유 구분: 문의 응대, 배송 문제, 환불 처리, 기타',
  access_reason_detail             VARCHAR(500) NULL COMMENT '열람 사유 상세: 기타면 필수',
  ip_hash                          CHAR(64) NOT NULL COMMENT '접속 IP 검색값: 열 때의 IP',
  ip_masked                        VARCHAR(50) NOT NULL COMMENT '접속 IP 표시값: 화면 표시용',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 열람 일시 역할. 직원 1명이 하루 50건을 넘으면 알려요',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (privacy_access_id),
  KEY ix_privacy_access_log_1 (admin_id, created_at),
  KEY ix_privacy_access_log_2 (target_customer_id),
  CONSTRAINT ck_privacy_access_log_target_type_grp CHECK (target_type IS NULL OR LEFT(target_type, 20) = 'PRIVACY_TARGET_TYPE.'),
  CONSTRAINT ck_privacy_access_log_access_reason_type_grp CHECK (access_reason_type IS NULL OR LEFT(access_reason_type, 19) = 'ACCESS_REASON_TYPE.'),
  CONSTRAINT ck_privacy_access_log_etc_detail CHECK (access_reason_type <> 'ACCESS_REASON_TYPE.ETC' OR access_reason_detail IS NOT NULL) /* AD-47 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='개인정보 열람 기록';

-- 감사 로그 (14칸)
CREATE TABLE audit_log (
  audit_log_id                     BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '감사 로그ID: 변경 1건. 고치거나 지우지 않고 3년 보관(상품 표시 기록 6개월보다 길어요)',
  admin_id                         BIGINT UNSIGNED NOT NULL COMMENT '관리자ID: 항상 있어요. 앱이 넘긴 관리자ID가 없으면 대상 테이블 변경 자체를 거부해요(DB를 직접 고쳐도 남게)',
  admin_session_id                 BIGINT UNSIGNED NULL COMMENT '관리자 세션ID: 시스템 작업이면 비어 있어요',
  target_table                     VARCHAR(71) NOT NULL COMMENT '대상 테이블: 고정 목록: 공통 코드(설정값), 약관, 카테고리, 사업자 정보, 영업일 달력, 배송비 정책, 배송 구역, 할인 행사, 쿠폰 정책, 클레임 사유, 에이전트 클라이언트, 관리자, 관리자 역할, 역할 권한, 🆕 상품, 상품 가격, 고시 내용, 상품 미디어',
  target_key_text                  VARCHAR(200) NOT NULL COMMENT '대상 행 키: "productId=12"',
  action_type                      VARCHAR(71) NOT NULL COMMENT '변경 동작 구분: 생성, 수정, 삭제, 상태 변경',
  before_value_json                JSON NULL COMMENT '변경 전 값: 바뀐 칸만, 개인정보는 가린 값. 상품 설명·고시는 글 전체(표시·광고 증거). 생성이면 비어 있어요',
  after_value_json                 JSON NULL COMMENT '변경 후 값: 삭제면 비어 있어요',
  change_reason                    VARCHAR(500) NULL COMMENT '변경 사유: 정책·권한·역할 변경은 필수',
  ip_masked                        VARCHAR(50) NULL COMMENT '접속 IP 표시값: 직원이 바꿨으면 그때의 IP',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 변경 일시 역할',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (audit_log_id),
  KEY ix_audit_log_1 (target_table, target_key_text),
  KEY ix_audit_log_2 (admin_id, created_at),
  CONSTRAINT ck_audit_log_target_table_grp CHECK (target_table IS NULL OR LEFT(target_table, 19) = 'AUDIT_TARGET_TABLE.'),
  CONSTRAINT ck_audit_log_action_type_grp CHECK (action_type IS NULL OR LEFT(action_type, 18) = 'AUDIT_ACTION_TYPE.'),
  CONSTRAINT ck_audit_log_values CHECK ((action_type <> 'AUDIT_ACTION_TYPE.CREATE' OR before_value_json IS NULL) AND (action_type <> 'AUDIT_ACTION_TYPE.DELETE' OR after_value_json IS NULL)) /* AD-59 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='감사 로그';

-- 회원 알림 기록 (20칸)
CREATE TABLE member_notification (
  member_notification_id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '회원 알림 기록ID: 알림 1건',
  customer_id                      BIGINT UNSIGNED NOT NULL COMMENT '고객ID: 받은 고객(원본 회원ID 대신). 비회원 주문 알림도 여기 남아요',
  notification_type                VARCHAR(71) NOT NULL COMMENT '회원 알림 구분: 고객(휴면 예정·전환, 탈퇴 완료, 비밀번호 변경, 새 기기 로그인, 마케팅 동의 2년 재확인), 🆕 주문(결제 완료, 결제 기한 만료, 출고, 배송 완료, 구매 확정 예정, 판매자 품절 취소), 🆕 클레임·환불(접수, 회수 접수, 반품 거절, 환불 완료, 계좌 요청), 🆕 혜택(포인트 소멸 예정), 🆕 리뷰(리뷰',
  channel_type                     VARCHAR(71) NOT NULL COMMENT '발송 채널 구분: 이메일, 알림톡, 문자',
  recipient_masked                 VARCHAR(200) NOT NULL COMMENT '수신처 표시값: 어디로 보냈는지 증명',
  template_code                    VARCHAR(50) NOT NULL COMMENT '알림 양식 코드: DORMANT_NOTICE',
  template_version                 INT NOT NULL DEFAULT 1 COMMENT '알림 양식 버전: 그때 보낸 내용을 다시 만들 수 있어요',
  order_id                         BIGINT UNSIGNED NULL COMMENT '주문ID: 주문·클레임 알림이면 필수',
  order_item_seq                   INT UNSIGNED NULL COMMENT '주문 상품 순번: 특정 물건 알림이면 (주문ID, 이 칸)으로 주문 상품',
  claim_id                         BIGINT UNSIGNED NULL COMMENT '클레임ID: 클레임 알림이면 (클레임ID, 주문ID) 복합 FK. 반품 거절 발송 일시 + 7일 = 이의 기한',
  notice_base_date                 DATE NULL COMMENT '알림 기준 일자: 포인트 소멸일 등. (고객, 구분, 이 칸) 조건부 UK로 소멸 예정 알림은 한 번만',
  related_target_text              VARCHAR(200) NULL COMMENT '관련 대상 참조: FK가 없는 대상. "에이전트 AGT-0001"',
  provider_message_id              VARCHAR(100) NULL COMMENT '발송 업체 메시지 번호: 업체에 확인할 때',
  sent_at                          DATETIME(3) NULL COMMENT '발송 완료 일시: 휴면 예정은 30일 전, 탈퇴 완료는 개인정보 파기 전',
  status                           VARCHAR(71) NOT NULL DEFAULT 'NOTIFICATION_STATUS.PENDING' COMMENT '발송 상태: 대기, 발송 완료, 실패',
  fail_reason                      VARCHAR(500) NULL COMMENT '발송 실패 사유: 실패면 필수',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 발송 요청 일시 역할',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (member_notification_id),
  UNIQUE KEY uk_member_notification_1 ((CASE WHEN notification_type = 'NOTIFICATION_TYPE.POINT_EXPIRE_SOON' THEN customer_id END), (CASE WHEN notification_type = 'NOTIFICATION_TYPE.POINT_EXPIRE_SOON' THEN notice_base_date END)) /* AD-76 소멸 예정 알림은 한 번만 */,
  UNIQUE KEY uk_member_notification_2 ((CASE WHEN notification_type = 'NOTIFICATION_TYPE.CONFIRM_SOON' THEN order_id END), (CASE WHEN notification_type = 'NOTIFICATION_TYPE.CONFIRM_SOON' THEN notice_base_date END)) /* O-140 확정 예정 알림은 한 번만 */,
  KEY ix_member_notification_1 (customer_id, created_at),
  KEY ix_member_notification_2 (order_id),
  KEY ix_member_notification_3 (claim_id),
  CONSTRAINT ck_member_notification_notification_type_grp CHECK (notification_type IS NULL OR LEFT(notification_type, 18) = 'NOTIFICATION_TYPE.'),
  CONSTRAINT ck_member_notification_channel_type_grp CHECK (channel_type IS NULL OR LEFT(channel_type, 26) = 'NOTIFICATION_CHANNEL_TYPE.'),
  CONSTRAINT ck_member_notification_status_grp CHECK (status IS NULL OR LEFT(status, 20) = 'NOTIFICATION_STATUS.'),
  CONSTRAINT ck_member_notification_state CHECK ((status <> 'NOTIFICATION_STATUS.SENT' OR sent_at IS NOT NULL) AND (status <> 'NOTIFICATION_STATUS.FAILED' OR fail_reason IS NOT NULL)) /* AD-62 */,
  CONSTRAINT ck_member_notification_order CHECK (notification_type NOT IN ('NOTIFICATION_TYPE.PAYMENT_DONE','NOTIFICATION_TYPE.PAYMENT_EXPIRED','NOTIFICATION_TYPE.SHIPPED','NOTIFICATION_TYPE.DELIVERED','NOTIFICATION_TYPE.CONFIRM_SOON','NOTIFICATION_TYPE.SOLD_OUT_CANCEL','NOTIFICATION_TYPE.CLAIM_RECEIVED','NOTIFICATION_TYPE.PICKUP_REGISTERED','NOTIFICATION_TYPE.RETURN_REJECTED','NOTIFICATION_TYPE.REFUND_DONE','NOTIFICATION_TYPE.REFUND_ACCOUNT_REQUEST') OR order_id IS NOT NULL),
  CONSTRAINT ck_member_notification_claim CHECK (notification_type NOT IN ('NOTIFICATION_TYPE.CLAIM_RECEIVED','NOTIFICATION_TYPE.PICKUP_REGISTERED','NOTIFICATION_TYPE.RETURN_REJECTED') OR claim_id IS NOT NULL) /* AD-76 */,
  CONSTRAINT ck_member_notification_item CHECK (order_item_seq IS NULL OR order_id IS NOT NULL) /* AD-76 */,
  CONSTRAINT ck_member_notification_point_date CHECK (notification_type <> 'NOTIFICATION_TYPE.POINT_EXPIRE_SOON' OR notice_base_date IS NOT NULL) /* AD-76 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='회원 알림 기록';
