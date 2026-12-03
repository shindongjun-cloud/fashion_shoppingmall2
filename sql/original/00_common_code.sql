-- =====================================================================
-- 00_common_code.sql : 코드 표준화 테이블 3개 (MySQL 8.4)
-- 설계: docs/design/00-common-code/02-tables.md, 검증 조건 X-03~X-38(03-integrity.md)
-- 실행 순서: 이 파일 → sql/data/01_common_code.sql → 다른 테이블
-- =====================================================================

-- 1. 공통 코드 그룹: 모든 코드 목록의 안내판
CREATE TABLE common_code_group (
  code_group_id          VARCHAR(40)  NOT NULL COMMENT '코드 그룹ID (예: ORDER_STATUS)',
  code_group_name        VARCHAR(50)  NOT NULL COMMENT '코드 그룹 이름',
  domain_type            VARCHAR(20)  NOT NULL COMMENT '업무 영역 구분',
  manage_type            VARCHAR(20)  NOT NULL COMMENT '관리 구분 (시스템/운영)',
  code_location_type     VARCHAR(20)  NOT NULL COMMENT '코드 관리 위치 구분 (공통 코드/기준 테이블)',
  reference_table_name   VARCHAR(64)  NULL     COMMENT '기준 테이블 이름',
  code_group_description VARCHAR(500) NULL     COMMENT '코드 그룹 설명',
  display_order          INT          NOT NULL DEFAULT 0 COMMENT '표시 순서',
  status                 VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE' COMMENT '코드 그룹 상태',
  status_changed_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '코드 그룹 상태 변경 일시',
  created_at             DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시',
  created_by             VARCHAR(50)  NOT NULL COMMENT '생성자',
  updated_at             DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시',
  updated_by             VARCHAR(50)  NOT NULL COMMENT '수정자',
  PRIMARY KEY (code_group_id),
  UNIQUE KEY uk_common_code_group_name (code_group_name),                       -- X-04
  UNIQUE KEY uk_common_code_group_location (code_group_id, code_location_type), -- X-08 (공통 코드의 복합 FK 대상)
  KEY ix_common_code_group_domain (domain_type, display_order),
  CONSTRAINT ck_ccg_id        CHECK (REGEXP_LIKE(code_group_id, '^[A-Z][A-Z0-9_]{0,39}$', 'c')),       -- X-03 (점 금지)
  CONSTRAINT ck_ccg_name      CHECK (CHAR_LENGTH(TRIM(code_group_name)) > 0),                         -- X-04
  CONSTRAINT ck_ccg_domain    CHECK (domain_type IN ('CUSTOMER','PRODUCT','ORDER','PAYMENT','DELIVERY','INVENTORY','BENEFIT','REFUND','AGENT','ADMIN','COMMON')), -- X-05
  CONSTRAINT ck_ccg_manage    CHECK (manage_type IN ('SYSTEM','OPERATION')),                          -- X-05
  CONSTRAINT ck_ccg_location  CHECK (code_location_type IN ('COMMON_CODE','REFERENCE_TABLE')),        -- X-05
  CONSTRAINT ck_ccg_reference CHECK ((code_location_type = 'REFERENCE_TABLE' AND reference_table_name IS NOT NULL)
                                  OR (code_location_type = 'COMMON_CODE'     AND reference_table_name IS NULL)),  -- X-06
  CONSTRAINT ck_ccg_ref_name  CHECK (reference_table_name IS NULL OR REGEXP_LIKE(reference_table_name, '^[a-z][a-z0-9_]*$', 'c')),
  CONSTRAINT ck_ccg_order     CHECK (display_order >= 0),
  CONSTRAINT ck_ccg_status    CHECK (status IN ('ACTIVE','DISABLED'))                                 -- X-05
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='공통 코드 그룹';

-- 2. 공통 코드: 코드 값 1개 = 1행. 다른 테이블의 상태·구분 칸이 code_id를 FK로 가리킴
CREATE TABLE common_code (
  code_id            VARCHAR(71)  NOT NULL COMMENT '코드ID = 코드 그룹ID.코드값 (예: ORDER_STATUS.PAID)',
  code_group_id      VARCHAR(40)  NOT NULL COMMENT '코드 그룹ID',
  code_location_type VARCHAR(20)  NOT NULL DEFAULT 'COMMON_CODE' COMMENT '코드 관리 위치 구분 (항상 공통 코드, 그룹에서 복사)',
  code_value         VARCHAR(30)  NOT NULL COMMENT '코드값 (예: PAID)',
  admin_code_name    VARCHAR(50)  NOT NULL COMMENT '관리자용 코드 이름',
  customer_code_name VARCHAR(50)  NULL     COMMENT '고객 표시 이름 (고객에게 안 보이면 비어 있음)',
  code_description   VARCHAR(500) NULL     COMMENT '코드 설명',
  display_order      INT          NOT NULL DEFAULT 0 COMMENT '표시 순서 (10 간격, UK 없음)',
  status             VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE' COMMENT '코드 상태',
  status_changed_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '코드 상태 변경 일시',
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
  CONSTRAINT ck_cc_id_format    CHECK (code_id = CONCAT(code_group_id, '.', code_value)),             -- X-14
  CONSTRAINT ck_cc_value        CHECK (REGEXP_LIKE(code_value, '^[A-Z][A-Z0-9_]{0,29}$', 'c')),       -- X-15
  CONSTRAINT ck_cc_location     CHECK (code_location_type = 'COMMON_CODE'),                           -- X-17
  CONSTRAINT ck_cc_admin_name   CHECK (CHAR_LENGTH(TRIM(admin_code_name)) > 0),                       -- X-18
  CONSTRAINT ck_cc_customer_name CHECK (customer_code_name IS NULL OR CHAR_LENGTH(TRIM(customer_code_name)) > 0), -- X-18
  CONSTRAINT ck_cc_order        CHECK (display_order >= 0),                                            -- X-19
  CONSTRAINT ck_cc_status       CHECK (status IN ('ACTIVE','DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='공통 코드';

-- 3. 공통 코드 사용 칸: 어느 테이블의 어느 칸이 어느 그룹을 쓰는지 (점검 기준)
CREATE TABLE common_code_usage (
  code_group_id       VARCHAR(40)  NOT NULL COMMENT '코드 그룹ID',
  table_name          VARCHAR(64)  NOT NULL COMMENT '테이블 물리명',
  column_name         VARCHAR(64)  NOT NULL COMMENT '칸 물리명',
  allow_range_type    VARCHAR(10)  NOT NULL DEFAULT 'ALL' COMMENT '허용 범위 구분 (전체/일부)',
  allowed_code_list   VARCHAR(500) NULL     COMMENT '허용 코드 목록 (일부일 때, 예: CUSTOMER,ADMIN)',
  is_used_by_db_logic TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '트리거·생성 칸 사용 여부',
  usage_description   VARCHAR(200) NULL     COMMENT '사용 칸 설명 (논리명)',
  created_at          DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시',
  created_by          VARCHAR(50)  NOT NULL COMMENT '생성자',
  updated_at          DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시',
  updated_by          VARCHAR(50)  NOT NULL COMMENT '수정자',
  PRIMARY KEY (code_group_id, table_name, column_name),
  UNIQUE KEY uk_common_code_usage_column (table_name, column_name),              -- X-25
  CONSTRAINT fk_common_code_usage_group FOREIGN KEY (code_group_id)
    REFERENCES common_code_group (code_group_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT ck_ccu_names  CHECK (REGEXP_LIKE(table_name, '^[a-z][a-z0-9_]*$', 'c')
                              AND REGEXP_LIKE(column_name, '^[a-z][a-z0-9_]*$', 'c')),               -- X-26
  CONSTRAINT ck_ccu_range  CHECK ((allow_range_type = 'ALL'     AND allowed_code_list IS NULL)
                              OR (allow_range_type = 'PARTIAL' AND allowed_code_list IS NOT NULL)),  -- X-27
  CONSTRAINT ck_ccu_logic  CHECK (is_used_by_db_logic IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='공통 코드 사용 칸';

-- ---------------------------------------------------------------------
-- 앱 DB 계정 권한 (X-09, X-10, X-20, X-21): 변경 금지 칸은 UPDATE 권한을 주지 않고, DELETE는 주지 않음
-- 계정 이름은 서버를 정한 뒤 바꿔서 실행합니다.
-- GRANT SELECT, INSERT ON shop.common_code_group TO 'shop_app'@'%';
-- GRANT UPDATE (code_group_name, domain_type, manage_type, reference_table_name, code_group_description,
--               display_order, status, status_changed_at, updated_at, updated_by) ON shop.common_code_group TO 'shop_app'@'%';
-- GRANT SELECT, INSERT ON shop.common_code TO 'shop_app'@'%';
-- GRANT UPDATE (admin_code_name, customer_code_name, code_description, display_order, status,
--               status_changed_at, updated_at, updated_by) ON shop.common_code TO 'shop_app'@'%';
-- GRANT SELECT, INSERT, UPDATE, DELETE ON shop.common_code_usage TO 'shop_app'@'%';
--
-- 다른 테이블의 코드 칸 예 (X-31, X-34):
--   status VARCHAR(71) NOT NULL,
--   CONSTRAINT fk_orders_status FOREIGN KEY (status) REFERENCES common_code (code_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
--   CONSTRAINT ck_orders_status CHECK (LEFT(status, 13) = 'ORDER_STATUS.')
