-- 자동 복사본: sql/ddl/00_common_code.sql (node sql/gen/to-flyway.js). 여기서 고치지 마세요.
-- =====================================================================
-- 00_common_code.sql : 공통 코드 2개 · 28칸 (MySQL 8.4, 축소 설계)
-- 설계: docs/design/reduced/00-common-code.md (X-03~X-43)
-- 실행 순서: 00 → 01~11 → 90_foreign_keys → 91_triggers → data/01_common_code
-- 원본(3개 · 39칸, 사용 칸 테이블 포함)은 sql/original/ 에 보관
-- =====================================================================
SET NAMES utf8mb4;

-- 1. 공통 코드 그룹 (14칸): 모든 코드 목록의 안내판
CREATE TABLE common_code_group (
  code_group_id          VARCHAR(40)  NOT NULL COMMENT '코드 그룹ID (예: ORDER_STATUS)',
  code_group_name        VARCHAR(50)  NOT NULL COMMENT '코드 그룹 이름',
  domain_type            VARCHAR(20)  NOT NULL COMMENT '업무 영역 구분',
  manage_type            VARCHAR(20)  NOT NULL COMMENT '관리 구분 (시스템/운영)',
  code_location_type     VARCHAR(20)  NOT NULL COMMENT '코드 관리 위치 구분 (공통 코드/기준 테이블)',
  reference_table_name   VARCHAR(64)  NULL     COMMENT '기준 테이블 이름',
  setting_value_type     VARCHAR(10)  NOT NULL DEFAULT 'NONE' COMMENT '설정 값 형식 구분 (없음/정수/소수/글)',
  code_group_description VARCHAR(500) NULL     COMMENT '코드 그룹 설명',
  display_order          INT          NOT NULL DEFAULT 0 COMMENT '표시 순서',
  status                 VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE' COMMENT '코드 그룹 상태',
  created_at             DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시',
  created_by             VARCHAR(50)  NOT NULL COMMENT '생성자',
  updated_at             DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시',
  updated_by             VARCHAR(50)  NOT NULL COMMENT '수정자',
  PRIMARY KEY (code_group_id),
  UNIQUE KEY uk_common_code_group_name (code_group_name),                       -- X-04
  UNIQUE KEY uk_common_code_group_location (code_group_id, code_location_type), -- X-08 (공통 코드의 복합 FK 대상)
  KEY ix_common_code_group_domain (domain_type, display_order),
  CONSTRAINT ck_ccg_id        CHECK (REGEXP_LIKE(code_group_id, '^[A-Z][A-Z0-9_]{0,39}$', 'c')),       -- X-03
  CONSTRAINT ck_ccg_name      CHECK (CHAR_LENGTH(TRIM(code_group_name)) > 0),                         -- X-04
  CONSTRAINT ck_ccg_domain    CHECK (domain_type IN ('CUSTOMER','PRODUCT','ORDER','PAYMENT','DELIVERY','INVENTORY','BENEFIT','REFUND','AGENT','ADMIN','REVIEW','COMMON')), -- X-05
  CONSTRAINT ck_ccg_manage    CHECK (manage_type IN ('SYSTEM','OPERATION')),                          -- X-05
  CONSTRAINT ck_ccg_location  CHECK (code_location_type IN ('COMMON_CODE','REFERENCE_TABLE')),        -- X-05
  CONSTRAINT ck_ccg_reference CHECK ((code_location_type = 'REFERENCE_TABLE' AND reference_table_name IS NOT NULL)
                                  OR (code_location_type = 'COMMON_CODE'     AND reference_table_name IS NULL)),  -- X-06
  CONSTRAINT ck_ccg_ref_name  CHECK (reference_table_name IS NULL OR REGEXP_LIKE(reference_table_name, '^[a-z][a-z0-9_]*$', 'c')),
  CONSTRAINT ck_ccg_setting   CHECK (setting_value_type IN ('NONE','INTEGER','DECIMAL','TEXT')),       -- X-39
  CONSTRAINT ck_ccg_order     CHECK (display_order >= 0),
  CONSTRAINT ck_ccg_status    CHECK (status IN ('ACTIVE','DISABLED'))                                 -- X-05 (순환 방지로 CHECK)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='공통 코드 그룹';

-- 2. 공통 코드 (14칸): 코드 값 1개 = 1행. 설정 값으로 정책 테이블을 대신함
CREATE TABLE common_code (
  code_id            VARCHAR(71)  NOT NULL COMMENT '코드ID = 코드 그룹ID.코드값 (예: ORDER_STATUS.PAID)',
  code_group_id      VARCHAR(40)  NOT NULL COMMENT '코드 그룹ID',
  code_location_type VARCHAR(20)  NOT NULL DEFAULT 'COMMON_CODE' COMMENT '코드 관리 위치 구분 (항상 공통 코드, 그룹에서 복사)',
  code_value         VARCHAR(30)  NOT NULL COMMENT '코드값 (예: PAID)',
  admin_code_name    VARCHAR(50)  NOT NULL COMMENT '관리자용 코드 이름',
  customer_code_name VARCHAR(50)  NULL     COMMENT '고객 표시 이름 (고객에게 안 보이면 비어 있음)',
  code_description   VARCHAR(1000) NULL    COMMENT '코드 설명 (에이전트 단계는 고객 동의 문구)',
  display_order      INT          NOT NULL DEFAULT 0 COMMENT '표시 순서 (10 간격)',
  setting_value      VARCHAR(200) NULL     COMMENT '설정 값 (형식은 그룹의 설정 값 형식)',
  status             VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE' COMMENT '코드 상태',
  created_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시',
  created_by         VARCHAR(50)  NOT NULL COMMENT '생성자',
  updated_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시',
  updated_by         VARCHAR(50)  NOT NULL COMMENT '수정자',
  PRIMARY KEY (code_id),
  UNIQUE KEY uk_common_code_value (code_group_id, code_value),                  -- X-16
  KEY ix_common_code_order  (code_group_id, display_order),
  KEY ix_common_code_status (code_group_id, status),
  CONSTRAINT fk_common_code_group FOREIGN KEY (code_group_id, code_location_type)
    REFERENCES common_code_group (code_group_id, code_location_type)
    ON DELETE RESTRICT ON UPDATE RESTRICT,                                       -- X-17, X-21
  CONSTRAINT ck_cc_id_format     CHECK (code_id = CONCAT(code_group_id, '.', code_value)),            -- X-14
  CONSTRAINT ck_cc_value         CHECK (REGEXP_LIKE(code_value, '^[A-Z][A-Z0-9_]{0,29}$', 'c')),      -- X-15
  CONSTRAINT ck_cc_location      CHECK (code_location_type = 'COMMON_CODE'),                          -- X-17
  CONSTRAINT ck_cc_admin_name    CHECK (CHAR_LENGTH(TRIM(admin_code_name)) > 0),                      -- X-18
  CONSTRAINT ck_cc_customer_name CHECK (customer_code_name IS NULL OR CHAR_LENGTH(TRIM(customer_code_name)) > 0), -- X-18
  CONSTRAINT ck_cc_setting       CHECK (setting_value IS NULL OR CHAR_LENGTH(TRIM(setting_value)) > 0), -- X-39 (형식은 앱+점검)
  CONSTRAINT ck_cc_order         CHECK (display_order >= 0),                                           -- X-19
  CONSTRAINT ck_cc_status        CHECK (status IN ('ACTIVE','DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='공통 코드';

-- 앱 DB 계정 권한 (X-09, X-10, X-20, X-21): 바꾸지 않는 칸은 UPDATE 권한을 주지 않고, DELETE는 주지 않음
-- GRANT SELECT, INSERT ON shop.common_code_group TO 'shop_app'@'%';
-- GRANT UPDATE (code_group_name, domain_type, manage_type, reference_table_name, setting_value_type,
--               code_group_description, display_order, status, updated_at, updated_by) ON shop.common_code_group TO 'shop_app'@'%';
-- GRANT SELECT, INSERT ON shop.common_code TO 'shop_app'@'%';
-- GRANT UPDATE (admin_code_name, customer_code_name, code_description, display_order, setting_value, status,
--               updated_at, updated_by) ON shop.common_code TO 'shop_app'@'%';
