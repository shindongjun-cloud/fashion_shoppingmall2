-- 자동 복사본: sql/ddl/09_agent.sql (node sql/gen/to-flyway.js). 여기서 고치지 마세요.
-- =====================================================================
-- 09_agent.sql : 테이블 5개 · 84칸 (MySQL 8.4, 축소 설계)
-- 설계: docs/design/reduced/09-agent.md
-- 이 파일은 sql/gen/generate.js가 만듭니다. 직접 고치지 말고 문서·spec을 고친 뒤 다시 만드세요.
-- FK는 90_foreign_keys.sql, 트리거는 91_triggers.sql에 있습니다.
-- =====================================================================
SET NAMES utf8mb4;

-- 에이전트 클라이언트 (22칸)
CREATE TABLE agent_client (
  agent_client_id                  BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '에이전트 클라이언트ID: 승인한 AI 서비스 1개',
  client_code                      VARCHAR(20) NOT NULL COMMENT '에이전트 클라이언트 코드: AGT-0001. 위임 연결 때 에이전트가 보내는 식별값',
  service_name                     VARCHAR(100) NOT NULL COMMENT '에이전트 서비스 이름: 장바구니 배지 "○○ 에이전트가 담음"에 써요',
  operator_name                    VARCHAR(100) NOT NULL COMMENT '운영사 이름: 에이전트를 운영하는 회사',
  operator_contact_email           VARCHAR(200) NOT NULL COMMENT '운영사 연락 이메일: 키 만료·차단 알림을 받는 회사 대표 주소(개인 연락처는 받지 않아요)',
  rate_tier_type                   VARCHAR(71) NOT NULL DEFAULT 'AGENT_RATE_TIER.BASIC' COMMENT '속도 한도 등급 코드: 기본 또는 파트너(공통 코드 설정 값으로 분당 횟수)',
  redirect_uri                     VARCHAR(500) NOT NULL COMMENT '위임 돌아갈 주소: https만. 등록된 주소로만 돌려보내서 토큰 가로채기를 막아요',
  terms_id                         BIGINT UNSIGNED NULL COMMENT '에이전트 이용 약관ID: 운영사가 동의한 약관 버전(재판매 금지·캐시 시간·출처 표시)',
  terms_agreed_at                  DATETIME(3) NULL COMMENT '이용 약관 동의 일시: 승인 전에 필수',
  approved_by_id                   BIGINT UNSIGNED NULL COMMENT '에이전트 승인자ID: 검토·승인한 관리자',
  approved_at                      DATETIME(3) NULL COMMENT '에이전트 승인 일시: 승인 뒤에만 키를 발급해요',
  allowed_level_type               VARCHAR(71) NOT NULL DEFAULT 'AGENT_LEVEL.VIEW_PRODUCT' COMMENT '허용 단계 코드: 상품 조회, 장바구니 보기, 장바구니 담기·빼기(원본 허용 범위 테이블 대신). 처음엔 조회만 주고 신뢰가 쌓이면 올려요. 낮추면 T24가 위에 있는 위임을 낮추거나 철회해요',
  tokens_invalid_before_at         DATETIME(3) NULL COMMENT '토큰 무효 기준 일시: 이보다 먼저 발급된 이 에이전트의 모든 토큰을 거부해요. 운영사 서버가 털렸을 때 한 번에 막아요',
  blocked_until_at                 DATETIME(3) NULL COMMENT '차단 종료 예정 일시: 지금보다 뒤면 차단 중이에요. 자동 차단은 캐시 카운터가 한도 초과 100회에 닿는 즉시 + 24시간. 해제하면 비워요',
  block_count                      INT NOT NULL DEFAULT 0 COMMENT '반복 차단 횟수: 몇 번째 차단인지. 3이 되면 상태를 정지로 바꿔요(무기한)',
  block_reason                     VARCHAR(300) NULL COMMENT '마지막 차단 사유: "12/01 14:02 한도 초과 100회". 차단 횟수가 1 이상이면 필수예요',
  status                           VARCHAR(71) NOT NULL DEFAULT 'AGENT_CLIENT_STATUS.APPLIED' COMMENT '에이전트 클라이언트 상태: 신청, 승인, 정지, 해지. 정지면 키가 막히고 위임은 일시 정지, 해지면 위임 철회. 두 경우 모두 회원에게 알려요',
  suspend_reason                   VARCHAR(300) NULL COMMENT '정지 사유: "이용 약관 위반", "반복 차단 3회". 정지·해지면 필수',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (agent_client_id),
  UNIQUE KEY uk_agent_client_1 (client_code),
  CONSTRAINT ck_agent_client_rate_tier_type_grp CHECK (rate_tier_type IS NULL OR LEFT(rate_tier_type, 16) = 'AGENT_RATE_TIER.'),
  CONSTRAINT ck_agent_client_allowed_level_type_grp CHECK (allowed_level_type IS NULL OR LEFT(allowed_level_type, 12) = 'AGENT_LEVEL.'),
  CONSTRAINT ck_agent_client_status_grp CHECK (status IS NULL OR LEFT(status, 20) = 'AGENT_CLIENT_STATUS.'),
  CONSTRAINT ck_agent_client_approved CHECK (status = 'AGENT_CLIENT_STATUS.APPLIED' OR (approved_by_id IS NOT NULL AND approved_at IS NOT NULL AND terms_id IS NOT NULL AND terms_agreed_at IS NOT NULL)) /* AG-04 */,
  CONSTRAINT ck_agent_client_suspend_reason CHECK (status NOT IN ('AGENT_CLIENT_STATUS.SUSPENDED','AGENT_CLIENT_STATUS.TERMINATED') OR suspend_reason IS NOT NULL) /* AG-06 */,
  CONSTRAINT ck_agent_client_redirect CHECK (redirect_uri LIKE 'https://%') /* AG-07 */,
  CONSTRAINT ck_agent_client_block CHECK (block_count >= 0 AND (block_count = 0 OR block_reason IS NOT NULL)) /* AG-66 */,
  CONSTRAINT ck_agent_client_block_3 CHECK (block_count < 3 OR (status IN ('AGENT_CLIENT_STATUS.SUSPENDED','AGENT_CLIENT_STATUS.TERMINATED') AND blocked_until_at IS NULL)) /* AG-45 3회면 정지(무기한) */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='에이전트 클라이언트';

-- 에이전트 API 키 (15칸)
CREATE TABLE agent_api_key (
  agent_client_id                  BIGINT UNSIGNED NOT NULL COMMENT '에이전트 클라이언트ID: 어느 에이전트의 키인지. 승인 상태에만 발급',
  api_key_seq                      INT UNSIGNED NOT NULL COMMENT 'API 키 순번: 1부터. 교체하면 늘어나요',
  key_hash                         CHAR(64) NOT NULL COMMENT 'API 키 검색값: 키 원문의 비밀키 해시. 원문은 발급 때 한 번만 보여 주고 저장하지 않아요',
  key_prefix                       VARCHAR(20) NOT NULL COMMENT 'API 키 앞부분 표시값: "ak_live_3F9a". 운영사 문의 때 어느 키인지 알아봐요',
  expires_at                       DATETIME(3) NOT NULL COMMENT 'API 키 만료 일시: 생성 + 1년. 30일 전에 운영사에 알려요',
  grace_until_at                   DATETIME(3) NULL COMMENT '교체 유예 종료 일시: 새 키 발급 뒤 옛 키를 7일 함께 쓰는 기한. 교체 유예면 필수',
  last_used_at                     DATETIME(3) NULL COMMENT '마지막 사용 일시: 하루 단위로 갱신. 오래 안 쓴 키 정리용',
  revoked_at                       DATETIME(3) NULL COMMENT 'API 키 무효 일시: 무효로 만든 때',
  revoked_by_admin_id              BIGINT UNSIGNED NULL COMMENT 'API 키 무효 처리 관리자ID: 무효면 필수',
  revoke_reason                    VARCHAR(300) NULL COMMENT 'API 키 무효 사유: "운영사 신고로 유출 의심". 무효면 필수',
  status                           VARCHAR(71) NOT NULL DEFAULT 'API_KEY_STATUS.ACTIVE' COMMENT 'API 키 상태: 사용, 교체 유예, 만료, 무효. 에이전트마다 사용 키 1개(조건부 UK)',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 발급 일시 역할',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (agent_client_id, api_key_seq),
  UNIQUE KEY uk_agent_api_key_1 (key_hash) /* AG-14 */,
  UNIQUE KEY uk_agent_api_key_2 (((CASE WHEN status = 'API_KEY_STATUS.ACTIVE' THEN agent_client_id END))) /* AG-15 에이전트마다 사용 키 1개 */,
  CONSTRAINT ck_agent_api_key_status_grp CHECK (status IS NULL OR LEFT(status, 15) = 'API_KEY_STATUS.'),
  CONSTRAINT ck_agent_api_key_expires CHECK (expires_at = created_at + INTERVAL 1 YEAR) /* AG-16 */,
  CONSTRAINT ck_agent_api_key_grace CHECK (status <> 'API_KEY_STATUS.ROTATING' OR grace_until_at IS NOT NULL) /* AG-16 */,
  CONSTRAINT ck_agent_api_key_revoked CHECK (status <> 'API_KEY_STATUS.REVOKED' OR (revoked_at IS NOT NULL AND revoke_reason IS NOT NULL AND revoked_by_admin_id IS NOT NULL)) /* AG-16, AG-65 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='에이전트 API 키';

-- 회원 에이전트 위임 (19칸)
CREATE TABLE member_agent_grant (
  agent_grant_id                   BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '회원 에이전트 위임ID: 위임 1건. (위임ID, 회원ID, 클라이언트ID)도 UK(복합 FK 대상)',
  member_id                        BIGINT UNSIGNED NOT NULL COMMENT '회원ID: 맡긴 회원. 회원만(비회원 장바구니는 브라우저에 있어요)',
  agent_client_id                  BIGINT UNSIGNED NOT NULL COMMENT '에이전트 클라이언트ID: 맡긴 에이전트. 회원 × 에이전트마다 살아 있는(사용·일시 정지) 위임 1개',
  refresh_token_hash               CHAR(64) NOT NULL COMMENT '갱신 토큰 검색값: 1시간짜리 접근 토큰을 다시 받는 갱신 토큰의 해시. 접근 토큰은 저장하지 않아요',
  grant_level_type                 VARCHAR(71) NOT NULL COMMENT '위임 단계 코드: 장바구니 보기 또는 장바구니 담기·빼기(원본 위임 범위 테이블 대신). 클라이언트 허용 단계 이하만 돼요',
  level_consented_at               DATETIME(3) NOT NULL COMMENT '단계 동의 일시: 지금 단계에 동의한 때. 처음엔 생성일시와 같고 단계를 올리면 다시 동의해서 바뀌어요',
  consent_text_snapshot            VARCHAR(2000) NOT NULL COMMENT '동의 당시 안내 문구: 동의 화면에 보인 문구 그대로예요. 공통 코드 문구가 나중에 바뀌어도 "무엇을 보고 동의했나"의 증거가 남아요',
  expires_at                       DATETIME(3) NOT NULL COMMENT '위임 만료 일시: 기본 동의 + 90일, 최대 1년',
  expiry_noticed_at                DATETIME(3) NULL COMMENT '만료 예정 알림 일시: 만료 7일 전에 알린 때',
  daily_cart_limit                 INT NOT NULL DEFAULT 30 COMMENT '하루 담기 한도: 1~30, 기본 30. 실제 횟수는 캐시에서 세요',
  tokens_invalid_before_at         DATETIME(3) NULL COMMENT '토큰 무효 기준 일시: 철회·일시 정지 때 갱신해서 철회 뒤 1시간 동안 접근 토큰이 살아 있는 문제를 막아요',
  last_used_at                     DATETIME(3) NULL COMMENT '마지막 사용 일시: 하루 단위로 갱신',
  revoked_at                       DATETIME(3) NULL COMMENT '위임 철회 일시: 철회된 때',
  revoke_type                      VARCHAR(71) NULL COMMENT '위임 철회 구분: 고객, 관리자, 회원 탈퇴, 에이전트 해지, 재연결, 🆕 허용 단계 축소. 철회면 필수',
  status                           VARCHAR(71) NOT NULL DEFAULT 'AGENT_GRANT_STATUS.ACTIVE' COMMENT '위임 상태: 사용, 일시 정지, 만료, 철회. 회원 휴면·정지나 에이전트 정지·차단이면 일시 정지. 회원과 에이전트가 모두 정상일 때만 다시 사용',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 위임 동의 일시 역할',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (agent_grant_id),
  UNIQUE KEY uk_member_agent_grant_1 (agent_grant_id, member_id, agent_client_id) /* AG-64 변경 기록 복합 FK 대상 */,
  UNIQUE KEY uk_member_agent_grant_2 (agent_grant_id, member_id) /* O-172 장바구니 복합 FK 대상 */,
  UNIQUE KEY uk_member_agent_grant_3 (refresh_token_hash) /* AG-21 */,
  UNIQUE KEY uk_member_agent_grant_4 ((CASE WHEN status IN ('AGENT_GRANT_STATUS.ACTIVE','AGENT_GRANT_STATUS.PAUSED') THEN member_id END), (CASE WHEN status IN ('AGENT_GRANT_STATUS.ACTIVE','AGENT_GRANT_STATUS.PAUSED') THEN agent_client_id END)) /* AG-19 회원 × 에이전트마다 살아 있는 위임 1개 */,
  CONSTRAINT ck_member_agent_grant_grant_level_type_grp CHECK (grant_level_type IS NULL OR LEFT(grant_level_type, 12) = 'AGENT_LEVEL.'),
  CONSTRAINT ck_member_agent_grant_grant_level_type_in CHECK (grant_level_type IS NULL OR grant_level_type IN ('AGENT_LEVEL.VIEW_CART','AGENT_LEVEL.EDIT_CART')),
  CONSTRAINT ck_member_agent_grant_revoke_type_grp CHECK (revoke_type IS NULL OR LEFT(revoke_type, 18) = 'AGENT_REVOKE_TYPE.'),
  CONSTRAINT ck_member_agent_grant_status_grp CHECK (status IS NULL OR LEFT(status, 19) = 'AGENT_GRANT_STATUS.'),
  CONSTRAINT ck_member_agent_grant_period CHECK (expires_at > level_consented_at AND expires_at <= created_at + INTERVAL 1 YEAR) /* AG-22 */,
  CONSTRAINT ck_member_agent_grant_daily_limit CHECK (daily_cart_limit BETWEEN 1 AND 30) /* AG-23 */,
  CONSTRAINT ck_member_agent_grant_revoked CHECK ((status = 'AGENT_GRANT_STATUS.REVOKED') = (revoked_at IS NOT NULL AND revoke_type IS NOT NULL)) /* AG-24, AG-35 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='회원 에이전트 위임';

-- 회원 에이전트 위임 변경 이력 (15칸)
CREATE TABLE member_agent_grant_history (
  agent_grant_id                   BIGINT UNSIGNED NOT NULL COMMENT '회원 에이전트 위임ID: 어느 위임의 이력인지',
  history_seq                      INT UNSIGNED NOT NULL COMMENT '위임 이력 순번: 위임마다 1부터. T24만 써요',
  change_type                      VARCHAR(71) NOT NULL COMMENT '위임 변경 구분: 동의, 단계 변경, 기간 연장, 일시 정지, 재개, 철회, 만료',
  before_level_type                VARCHAR(71) NULL COMMENT '이전 위임 단계 코드: 단계 변경이면 필수(원본 "이전 범위 요약" 대신)',
  after_level_type                 VARCHAR(71) NULL COMMENT '이후 위임 단계 코드: 동의·단계 변경이면 필수',
  before_expires_at                DATETIME(3) NULL COMMENT '이전 만료 일시: 기간 연장이면 필수',
  after_expires_at                 DATETIME(3) NULL COMMENT '이후 만료 일시: 기간 연장이면 필수',
  consent_text_snapshot            VARCHAR(2000) NULL COMMENT '동의 안내 문구: 동의·단계 올림이면 필수. 위임의 문구는 덮어써지니까 예전 동의 문구는 여기 남아요',
  change_reason                    VARCHAR(300) NULL COMMENT '위임 변경 사유: "회원 휴면 전환으로 일시 정지", "허용 단계 축소"',
  changed_by_type                  VARCHAR(71) NOT NULL COMMENT '위임 변경자 구분: 고객, 관리자, 시스템',
  changed_by_id                    BIGINT UNSIGNED NULL COMMENT '위임 변경자ID: 섞여 있어서 FK 없음',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 변경 일시 역할',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (agent_grant_id, history_seq),
  CONSTRAINT ck_member_agent_grant_history_change_type_grp CHECK (change_type IS NULL OR LEFT(change_type, 24) = 'AGENT_GRANT_CHANGE_TYPE.'),
  CONSTRAINT ck_member_agent_grant_history_before_level_type_grp CHECK (before_level_type IS NULL OR LEFT(before_level_type, 12) = 'AGENT_LEVEL.'),
  CONSTRAINT ck_member_agent_grant_history_after_level_type_grp CHECK (after_level_type IS NULL OR LEFT(after_level_type, 12) = 'AGENT_LEVEL.'),
  CONSTRAINT ck_member_agent_grant_history_changed_by_type_grp CHECK (changed_by_type IS NULL OR LEFT(changed_by_type, 11) = 'ACTOR_TYPE.'),
  CONSTRAINT ck_member_agent_grant_history_changed_by_type_in CHECK (changed_by_type IS NULL OR changed_by_type IN ('ACTOR_TYPE.CUSTOMER','ACTOR_TYPE.ADMIN','ACTOR_TYPE.SYSTEM')),
  CONSTRAINT ck_member_agent_grant_history_level CHECK (change_type <> 'AGENT_GRANT_CHANGE_TYPE.LEVEL_CHANGE' OR (before_level_type IS NOT NULL AND after_level_type IS NOT NULL)) /* AG-37 */,
  CONSTRAINT ck_member_agent_grant_history_consent CHECK (change_type <> 'AGENT_GRANT_CHANGE_TYPE.CONSENT' OR (after_level_type IS NOT NULL AND consent_text_snapshot IS NOT NULL)) /* AG-37 */,
  CONSTRAINT ck_member_agent_grant_history_extend CHECK (change_type <> 'AGENT_GRANT_CHANGE_TYPE.EXTEND' OR (before_expires_at IS NOT NULL AND after_expires_at IS NOT NULL)) /* AG-37 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='회원 에이전트 위임 변경 이력';

-- 에이전트 장바구니 변경 기록 (13칸)
CREATE TABLE agent_cart_change_log (
  agent_cart_change_id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '에이전트 장바구니 변경 기록ID: 변경 1건. 고치거나 지우지 않고 1년 보존',
  member_id                        BIGINT UNSIGNED NOT NULL COMMENT '회원ID: 장바구니 주인. 복합 FK로 위임의 회원과 같아야 해요',
  sku_id                           BIGINT UNSIGNED NOT NULL COMMENT 'SKU ID: 변경된 SKU',
  agent_grant_id                   BIGINT UNSIGNED NOT NULL COMMENT '회원 에이전트 위임ID: 관련 위임. (위임ID, 회원ID, 클라이언트ID) 복합 FK',
  agent_client_id                  BIGINT UNSIGNED NOT NULL COMMENT '에이전트 클라이언트ID: 위임에서 복사. 재연결로 위임이 바뀌어도 "같은 에이전트"를 찾아 7일 다시 담기 금지를 판단해요',
  change_action_type               VARCHAR(71) NOT NULL COMMENT '장바구니 변경 동작 구분: 에이전트 담기, 에이전트 수량 변경, 에이전트 빼기, 고객이 에이전트 상품 수정, 고객이 에이전트 상품 뺌, 담기 거절',
  reject_reason_type               VARCHAR(71) NULL COMMENT '담기 거절 사유 구분: 담기 거절이면 필수: 고객 관리 상품, 하루 한도, 100종 초과, 판매 불가, 다시 담기 금지 기간, 수량 상한, 차단 중',
  before_quantity                  INT NOT NULL DEFAULT 0 COMMENT '변경 전 수량: 없던 상품이면 0',
  after_quantity                   INT NOT NULL DEFAULT 0 COMMENT '변경 후 수량: 빼기면 0, 거절이면 변경 전과 같음. 에이전트 담기는 5개 이하',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 변경 일시 역할. "고객이 뺌" + 7일 동안 같은 에이전트의 같은 SKU를 거절해요',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (agent_cart_change_id),
  KEY ix_agent_cart_change_log_1 (agent_client_id, member_id, sku_id, created_at),
  CONSTRAINT ck_agent_cart_change_log_change_action_type_grp CHECK (change_action_type IS NULL OR LEFT(change_action_type, 23) = 'AGENT_CART_ACTION_TYPE.'),
  CONSTRAINT ck_agent_cart_change_log_reject_reason_type_grp CHECK (reject_reason_type IS NULL OR LEFT(reject_reason_type, 25) = 'AGENT_REJECT_REASON_TYPE.'),
  CONSTRAINT ck_agent_cart_change_log_reject CHECK ((change_action_type = 'AGENT_CART_ACTION_TYPE.ADD_REJECTED') = (reject_reason_type IS NOT NULL) AND (change_action_type <> 'AGENT_CART_ACTION_TYPE.ADD_REJECTED' OR after_quantity = before_quantity)) /* AG-48 */,
  CONSTRAINT ck_agent_cart_change_log_remove CHECK (change_action_type NOT IN ('AGENT_CART_ACTION_TYPE.AGENT_REMOVE','AGENT_CART_ACTION_TYPE.CUSTOMER_REMOVE') OR after_quantity = 0) /* AG-48 */,
  CONSTRAINT ck_agent_cart_change_log_qty CHECK (before_quantity BETWEEN 0 AND 99 AND after_quantity BETWEEN 0 AND 99 AND (change_action_type NOT IN ('AGENT_CART_ACTION_TYPE.AGENT_ADD','AGENT_CART_ACTION_TYPE.AGENT_QTY_CHANGE') OR after_quantity <= 5)) /* AG-50 (5개 = V-84) */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='에이전트 장바구니 변경 기록';
