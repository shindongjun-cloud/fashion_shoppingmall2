-- 자동 복사본: sql/ddl/02_product.sql (node sql/gen/to-flyway.js). 여기서 고치지 마세요.
-- =====================================================================
-- 02_product.sql : 테이블 13개 · 134칸 (MySQL 8.4, 축소 설계)
-- 설계: docs/design/reduced/02-product.md
-- 이 파일은 sql/gen/generate.js가 만듭니다. 직접 고치지 말고 문서·spec을 고친 뒤 다시 만드세요.
-- FK는 90_foreign_keys.sql, 트리거는 91_triggers.sql에 있습니다.
-- =====================================================================
SET NAMES utf8mb4;

-- 카테고리 (10칸)
CREATE TABLE category (
  category_id                      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '카테고리ID: 상품이 가리키는 번호',
  parent_category_id               BIGINT UNSIGNED NULL COMMENT '상위 카테고리ID: 아우터 > 자켓 트리. 최상위는 비어 있음',
  category_code                    VARCHAR(40) NOT NULL COMMENT '카테고리 코드: 주소(/category/OUTER-JK)용. 이름이 바뀌어도 주소는 그대로',
  category_name                    VARCHAR(50) NOT NULL COMMENT '카테고리 이름: 메뉴에 보이는 이름',
  display_order                    INT NOT NULL DEFAULT 0 COMMENT '카테고리 표시 순서: 메뉴 순서',
  status                           VARCHAR(71) NOT NULL DEFAULT 'CATEGORY_STATUS.ACTIVE' COMMENT '카테고리 상태: 사용 또는 숨김. 상품이 붙어 있으면 지울 수 없어서 숨겨요',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자 ("구분:ID")',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (category_id),
  UNIQUE KEY uk_category_1 (category_code),
  CONSTRAINT ck_category_status_grp CHECK (status IS NULL OR LEFT(status, 16) = 'CATEGORY_STATUS.'),
  CONSTRAINT ck_category_code CHECK (REGEXP_LIKE(category_code, '^[A-Z0-9][A-Z0-9-]*$', 'c')),
  CONSTRAINT ck_category_order CHECK (display_order >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='카테고리';

-- 컬러 (11칸)
CREATE TABLE color (
  color_id                         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '컬러ID: 상품 컬러가 가리켜요',
  color_code                       VARCHAR(10) NOT NULL COMMENT '컬러 코드: BK. SKU 코드에 들어가요. 쓰인 뒤에는 바꿀 수 없어요',
  color_name                       VARCHAR(50) NOT NULL COMMENT '컬러 이름: 블랙. 주문 상품이 이 이름을 스냅샷으로 복사해요',
  color_hex                        CHAR(7) NOT NULL COMMENT '컬러 칩 색상값: #RRGGBB. 목록의 색 동그라미',
  color_family                     VARCHAR(20) NULL COMMENT '컬러 계열: 블루 계열 등. 컬러 필터',
  display_order                    INT NOT NULL DEFAULT 0 COMMENT '컬러 표시 순서: 필터 순서',
  status                           VARCHAR(71) NOT NULL DEFAULT 'USE_STATUS.ACTIVE' COMMENT '컬러 상태: 사용 또는 중지',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (color_id),
  UNIQUE KEY uk_color_1 (color_code),
  CONSTRAINT ck_color_status_grp CHECK (status IS NULL OR LEFT(status, 11) = 'USE_STATUS.'),
  CONSTRAINT ck_color_hex CHECK (REGEXP_LIKE(color_hex, '^#[0-9A-Fa-f]{6}$')) /* P-08 */,
  CONSTRAINT ck_color_code CHECK (REGEXP_LIKE(color_code, '^[A-Z0-9]{1,10}$', 'c'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='컬러';

-- 사이즈 그룹 (7칸)
CREATE TABLE size_group (
  size_group_id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '사이즈 그룹ID: 상품·사이즈·SKU·실측이 가리켜요',
  size_group_name                  VARCHAR(50) NOT NULL COMMENT '사이즈 그룹 이름: 상의 알파벳(S~XL), 하의 인치(28~36)',
  status                           VARCHAR(71) NOT NULL DEFAULT 'USE_STATUS.ACTIVE' COMMENT '사이즈 그룹 상태: 사용 또는 중지',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (size_group_id),
  CONSTRAINT ck_size_group_status_grp CHECK (status IS NULL OR LEFT(status, 11) = 'USE_STATUS.')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='사이즈 그룹';

-- 사이즈 (10칸)
CREATE TABLE size (
  size_id                          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '사이즈ID: SKU·실측이 가리켜요. (사이즈 그룹ID, 사이즈ID)도 UK예요(복합 FK 대상)',
  size_group_id                    BIGINT UNSIGNED NOT NULL COMMENT '사이즈 그룹ID: 어느 그룹의 사이즈인지. 다른 그룹으로 옮길 수 없어요',
  size_code                        VARCHAR(10) NOT NULL COMMENT '사이즈 코드: M. 그룹 안에서 하나뿐. SKU 코드에 들어가요',
  size_name                        VARCHAR(30) NOT NULL COMMENT '사이즈 이름: M(95)',
  display_order                    INT NOT NULL COMMENT '사이즈 표시 순서: S → M → L. 그룹 안에서 겹치지 않아요',
  status                           VARCHAR(71) NOT NULL DEFAULT 'USE_STATUS.ACTIVE' COMMENT '사이즈 상태: 사용 또는 중지',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (size_id),
  UNIQUE KEY uk_size_1 (size_group_id, size_id) /* 복합 FK 대상 */,
  UNIQUE KEY uk_size_2 (size_group_id, size_code) /* P-10 */,
  UNIQUE KEY uk_size_3 (size_group_id, display_order) /* P-10 */,
  CONSTRAINT ck_size_status_grp CHECK (status IS NULL OR LEFT(status, 11) = 'USE_STATUS.')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='사이즈';

-- 상품 (18칸)
CREATE TABLE product (
  product_id                       BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '상품ID: 내부 번호. (상품ID, 사이즈 그룹ID), (상품ID, 고시 품목 코드)도 UK예요(복합 FK 대상)',
  product_code                     VARCHAR(30) NOT NULL COMMENT '상품 코드: 26FW-SH001. 상세 주소·SKU 코드에 들어가요',
  product_name                     VARCHAR(200) NOT NULL COMMENT '상품 이름: 목록·상세·주문서에 보이는 이름',
  category_id                      BIGINT UNSIGNED NOT NULL COMMENT '대표 분류 카테고리ID: 맨 아래 분류만. 카테고리 목록·할인·쿠폰 대상에 써요',
  season_year                      SMALLINT NULL COMMENT '시즌 연도: 2026. 시즌 필터·시즌오프 대상. 상시 상품은 비어 있어요',
  season_term                      VARCHAR(71) NULL COMMENT '시즌 구분: SS/FW(공통 코드). 연도와 둘 다 있거나 둘 다 비어 있어요',
  size_group_id                    BIGINT UNSIGNED NOT NULL COMMENT '사이즈 그룹ID: SKU가 쓸 수 있는 사이즈를 정해요. SKU가 있으면 바꿀 수 없어요(복합 FK)',
  notice_category_code             VARCHAR(71) NOT NULL COMMENT '고시 품목 코드: 의류·신발·가방·잡화(공통 코드). 채울 고시 항목을 정해요',
  product_description              MEDIUMTEXT NULL COMMENT '상품 상세 설명: 상세 페이지 글·이미지. 핏·두께감도 여기에 담아요',
  sale_start_at                    DATETIME(3) NULL COMMENT '판매 시작 일시: 판매를 시작하면 채워요. 미래면 예약 오픈. 신상품순 정렬 기준',
  max_order_quantity               INT NOT NULL DEFAULT 1 COMMENT '1회 최대 구매 수량: 한 주문에 몇 개까지. 1 이상',
  is_returnable                    TINYINT(1) NOT NULL DEFAULT 1 COMMENT '교환·반품 가능 여부: 위생 상품 등 반품 제한 표시',
  return_limit_reason              VARCHAR(500) NULL COMMENT '교환·반품 제한 사유: 반품 불가면 필수. 상세 페이지에 미리 고지(검증 필요)',
  status                           VARCHAR(71) NOT NULL DEFAULT 'PRODUCT_STATUS.DRAFT' COMMENT '상품 판매 상태: 작성 중, 판매 중, 일시 중지, 판매 종료. 품절은 재고로 계산',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (product_id),
  UNIQUE KEY uk_product_1 (product_code),
  UNIQUE KEY uk_product_2 (product_id, size_group_id) /* SKU·실측 복합 FK 대상 */,
  UNIQUE KEY uk_product_3 (product_id, notice_category_code) /* 고시 내용 복합 FK 대상 */,
  KEY ix_product_1 (status, sale_start_at),
  CONSTRAINT ck_product_season_term_grp CHECK (season_term IS NULL OR LEFT(season_term, 12) = 'SEASON_TERM.'),
  CONSTRAINT ck_product_notice_category_code_grp CHECK (notice_category_code IS NULL OR LEFT(notice_category_code, 16) = 'NOTICE_CATEGORY.'),
  CONSTRAINT ck_product_is_returnable_bool CHECK (is_returnable IN (0, 1)),
  CONSTRAINT ck_product_status_grp CHECK (status IS NULL OR LEFT(status, 15) = 'PRODUCT_STATUS.'),
  CONSTRAINT ck_product_code CHECK (REGEXP_LIKE(product_code, '^[A-Z0-9][A-Z0-9-]*$', 'c')),
  CONSTRAINT ck_product_season_pair CHECK ((season_year IS NULL) = (season_term IS NULL)) /* P-05 */,
  CONSTRAINT ck_product_season_year CHECK (season_year IS NULL OR season_year BETWEEN 2000 AND 2100) /* P-05 */,
  CONSTRAINT ck_product_max_qty CHECK (max_order_quantity >= 1) /* P-24 */,
  CONSTRAINT ck_product_return_reason CHECK ((is_returnable = 1 AND return_limit_reason IS NULL) OR (is_returnable = 0 AND return_limit_reason IS NOT NULL)) /* P-25 */,
  CONSTRAINT ck_product_on_sale_start CHECK (status <> 'PRODUCT_STATUS.ON_SALE' OR sale_start_at IS NOT NULL) /* P-73 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='상품';

-- 상품 컬러 (9칸)
CREATE TABLE product_color (
  product_color_id                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '상품 컬러ID: SKU·사진이 가리켜요. (상품ID, 상품 컬러ID)도 UK',
  product_id                       BIGINT UNSIGNED NOT NULL COMMENT '상품ID: 어느 상품의 컬러인지. 다른 상품으로 옮길 수 없어요',
  color_id                         BIGINT UNSIGNED NOT NULL COMMENT '컬러ID: 같은 상품에 같은 컬러 2번 금지',
  display_order                    INT NOT NULL COMMENT '컬러 표시 순서: 1번 = 대표 컬러(목록 썸네일)',
  status                           VARCHAR(71) NOT NULL DEFAULT 'SALE_STATUS.ON_SALE' COMMENT '컬러 판매 상태: 한 컬러만 단종할 수 있어요',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (product_color_id),
  UNIQUE KEY uk_product_color_1 (product_id, color_id) /* P-31 */,
  UNIQUE KEY uk_product_color_2 (product_id, display_order) /* P-31, 1번 = 대표 컬러 */,
  UNIQUE KEY uk_product_color_3 (product_id, product_color_id) /* 복합 FK 대상 */,
  CONSTRAINT ck_product_color_status_grp CHECK (status IS NULL OR LEFT(status, 12) = 'SALE_STATUS.'),
  CONSTRAINT ck_product_color_order CHECK (display_order >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='상품 컬러';

-- SKU (11칸)
CREATE TABLE sku (
  sku_id                           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT 'SKU ID: 장바구니·주문·재고·리뷰가 가리키는 판매·재고 단위. (SKU ID, 상품ID)도 UK',
  product_id                       BIGINT UNSIGNED NOT NULL COMMENT '상품ID: 복사 칸. (상품ID, 상품 컬러ID)·(상품ID, 사이즈 그룹ID) 복합 FK에 써요',
  product_color_id                 BIGINT UNSIGNED NOT NULL COMMENT '상품 컬러ID: 같은 상품의 컬러만',
  size_group_id                    BIGINT UNSIGNED NOT NULL COMMENT '사이즈 그룹ID: 복사 칸. 사이즈가 상품의 그룹에 속함을 DB가 보장해요',
  size_id                          BIGINT UNSIGNED NOT NULL COMMENT '사이즈ID: (컬러, 사이즈) UK라 "블랙 M"이 2번 생기지 않아요',
  sku_code                         VARCHAR(60) NOT NULL COMMENT 'SKU 코드: 26FW-SH001-BK-M = 상품-컬러-사이즈 코드. 라벨·바코드로 쓰여서 저장해요. 바꿀 수 없어요',
  status                           VARCHAR(71) NOT NULL DEFAULT 'SALE_STATUS.ON_SALE' COMMENT 'SKU 판매 상태: 한 사이즈만 단종할 수 있어요',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (sku_id),
  UNIQUE KEY uk_sku_1 (sku_id, product_id) /* 주문 상품·리뷰 복합 FK 대상 */,
  UNIQUE KEY uk_sku_2 (product_color_id, size_id) /* P-34 */,
  UNIQUE KEY uk_sku_3 (sku_code),
  CONSTRAINT ck_sku_status_grp CHECK (status IS NULL OR LEFT(status, 12) = 'SALE_STATUS.')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='SKU';

-- 상품 미디어 (10칸)
CREATE TABLE product_media (
  product_id                       BIGINT UNSIGNED NOT NULL COMMENT '상품ID: 어느 상품의 사진인지',
  media_seq                        INT UNSIGNED NOT NULL COMMENT '미디어 순번: 상품마다 1부터',
  product_color_id                 BIGINT UNSIGNED NULL COMMENT '상품 컬러ID: 컬러별 사진. 비어 있으면 공통 사진. (상품ID, 상품 컬러ID) 복합 FK',
  media_url                        VARCHAR(1000) NOT NULL COMMENT '미디어 주소: https 또는 사이트 내부 경로만(CHECK)',
  alt_text                         VARCHAR(300) NOT NULL COMMENT '대체 텍스트: 필수. 웹 접근성(검증 필요)·검색 노출',
  display_order                    INT NOT NULL COMMENT '미디어 노출 순서: (상품, 컬러) 안에서 1번 = 대표 사진. 주문 상품은 그 컬러의 1번을 복사하고, 없으면 공통 1번을 복사해요',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (product_id, media_seq),
  UNIQUE KEY uk_product_media_1 (product_id, (IFNULL(product_color_id, 0)), display_order) /* P-70 (상품, 컬러) 안에서 순서 중복 금지 */,
  CONSTRAINT ck_product_media_url CHECK (media_url LIKE 'https://%' OR media_url LIKE '/%') /* P-42 */,
  CONSTRAINT ck_product_media_alt CHECK (CHAR_LENGTH(TRIM(alt_text)) > 0) /* P-42 */,
  CONSTRAINT ck_product_media_order CHECK (display_order >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='상품 미디어';

-- 상품 가격 (10칸)
CREATE TABLE product_price (
  product_id                       BIGINT UNSIGNED NOT NULL COMMENT '상품ID: 어느 상품의 가격인지',
  start_at                         DATETIME(3) NOT NULL COMMENT '가격 적용 시작 일시: 적용 시작. 주문 상품이 (상품ID, 이 칸)으로 정가 근거를 가리켜요. 확정이면 ≥ 확정 시각(CHECK)',
  list_price                       BIGINT NOT NULL COMMENT '상품 소비자가(정가): 부가세 포함, 0보다 크고 10원 단위. 판매가는 할인 행사를 적용해 계산(저장 안 함)',
  price_reason                     VARCHAR(300) NULL COMMENT '가격 결정 사유: 첫 출시, 원단값 인상. 할인 표시의 "원래 가격" 근거(검증 필요)',
  status                           VARCHAR(71) NOT NULL DEFAULT 'PRICE_STATUS.DRAFT' COMMENT '상품 가격 상태: 작성 중, 확정, 취소. 확정 가격만 적용. 취소는 시작 전에만',
  price_confirmed_by_id            BIGINT UNSIGNED NULL COMMENT '가격 확정 관리자ID: 확정이면 필수. 생성자·수정자와 다른 사람(CHECK)',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 확정 뒤에는 바뀌지 않아서 확정 시각 역할',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (product_id, start_at),
  CONSTRAINT ck_product_price_status_grp CHECK (status IS NULL OR LEFT(status, 13) = 'PRICE_STATUS.'),
  CONSTRAINT ck_product_price_price CHECK (list_price > 0 AND MOD(list_price, 10) = 0) /* P-62 */,
  CONSTRAINT ck_product_price_confirmed_by CHECK (status <> 'PRICE_STATUS.CONFIRMED' OR (price_confirmed_by_id IS NOT NULL AND created_by <> CONCAT('ADMIN:', price_confirmed_by_id))) /* P-67 */,
  CONSTRAINT ck_product_price_confirmed_start CHECK (status <> 'PRICE_STATUS.CONFIRMED' OR start_at >= updated_at - INTERVAL 1 SECOND) /* P-69 시작 ≥ 확정 시각 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='상품 가격';

-- 상품 실측 (9칸)
CREATE TABLE product_measurement (
  product_id                       BIGINT UNSIGNED NOT NULL COMMENT '상품ID: 어느 상품의 사이즈표인지',
  measurement_item_code            VARCHAR(71) NOT NULL COMMENT '실측 항목 코드: 어깨너비·가슴단면(공통 코드). 측정 위치 설명은 코드 설명, 칸 순서는 코드 표시 순서',
  size_group_id                    BIGINT UNSIGNED NOT NULL COMMENT '사이즈 그룹ID: 복사 칸. SKU와 같은 복합 FK',
  size_id                          BIGINT UNSIGNED NOT NULL COMMENT '사이즈ID: 상품의 사이즈 그룹에 속한 사이즈만',
  measured_value                   DECIMAL(5,1) NOT NULL COMMENT '실측값: cm, 0보다 크고 소수 1자리까지',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (product_id, measurement_item_code, size_id),
  CONSTRAINT ck_product_measurement_measurement_item_code_grp CHECK (measurement_item_code IS NULL OR LEFT(measurement_item_code, 17) = 'MEASUREMENT_ITEM.'),
  CONSTRAINT ck_product_measurement_value CHECK (measured_value > 0) /* P-46 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='상품 실측';

-- 상품정보제공고시 항목 (11칸)
CREATE TABLE product_info_notice_item (
  notice_item_id                   BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '고시 항목ID: 고시 내용이 가리켜요. (고시 품목 코드, 고시 항목ID)도 UK',
  notice_category_code             VARCHAR(71) NOT NULL COMMENT '고시 품목 코드: 의류·신발·가방·잡화(공통 코드)',
  law_item_no                      INT NOT NULL COMMENT '법령 항목 번호: 법령 표 번호이자 고객 화면 순서. 품목과 합쳐 UK',
  notice_item_name                 VARCHAR(100) NOT NULL COMMENT '고시 항목 이름: 법령 표기 그대로(제품 소재, 제조국 …)',
  input_guide                      VARCHAR(500) NULL COMMENT '고시 항목 입력 안내: "수입품은 수입자도 적어 주세요" 같은 작성 안내',
  is_required                      TINYINT(1) NOT NULL DEFAULT 1 COMMENT '필수 입력 여부: 판매 관문이 확인해요',
  status                           VARCHAR(71) NOT NULL DEFAULT 'USE_END_STATUS.ACTIVE' COMMENT '고시 항목 상태: 사용 또는 종료(법이 바뀌면)',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (notice_item_id),
  UNIQUE KEY uk_product_info_notice_item_1 (notice_category_code, law_item_no) /* P-17 */,
  UNIQUE KEY uk_product_info_notice_item_2 (notice_category_code, notice_item_id) /* 복합 FK 대상 */,
  CONSTRAINT ck_product_info_notice_item_notice_category_code_grp CHECK (notice_category_code IS NULL OR LEFT(notice_category_code, 16) = 'NOTICE_CATEGORY.'),
  CONSTRAINT ck_product_info_notice_item_is_required_bool CHECK (is_required IN (0, 1)),
  CONSTRAINT ck_product_info_notice_item_status_grp CHECK (status IS NULL OR LEFT(status, 15) = 'USE_END_STATUS.')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='상품정보제공고시 항목';

-- 상품정보제공고시 내용 (8칸)
CREATE TABLE product_info_notice (
  product_id                       BIGINT UNSIGNED NOT NULL COMMENT '상품ID: 어느 상품의 고시인지',
  notice_item_id                   BIGINT UNSIGNED NOT NULL COMMENT '고시 항목ID: 어느 항목의 값인지',
  notice_category_code             VARCHAR(71) NOT NULL COMMENT '고시 품목 코드: 상품에서 복사. 복합 FK 두 개로 상품 품목에 속한 항목만 허용. 품목을 바꾸려면 내용을 먼저 지워야 해요',
  notice_value                     VARCHAR(1000) NOT NULL COMMENT '고시 내용: "겉감: 울 60%, 폴리 40%". 필수(모두 직접 입력). 바꾸면 감사 로그에 남아요',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 데이터가 처음 생성된 시간',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (product_id, notice_item_id),
  CONSTRAINT ck_product_info_notice_notice_category_code_grp CHECK (notice_category_code IS NULL OR LEFT(notice_category_code, 16) = 'NOTICE_CATEGORY.'),
  CONSTRAINT ck_product_info_notice_value CHECK (CHAR_LENGTH(TRIM(notice_value)) > 0) /* P-52 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='상품정보제공고시 내용';

-- 거래처 (10칸)
CREATE TABLE partner (
  partner_id                       BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '거래처ID: 완제품 발주·재고 조정(협력사 반품)이 가리켜요',
  partner_name                     VARCHAR(100) NOT NULL COMMENT '거래처 이름: 발주서에 써요',
  business_no                      CHAR(10) NULL COMMENT '거래처 사업자등록번호: 숫자 10자리. 중복 등록 방지. 해외는 비어 있어요',
  main_phone                       VARCHAR(20) NULL COMMENT '거래처 대표 전화번호: 발주 확인 연락',
  main_email                       VARCHAR(200) NULL COMMENT '거래처 대표 이메일: 발주서 받는 주소',
  status                           VARCHAR(71) NOT NULL DEFAULT 'PARTNER_STATUS.ACTIVE' COMMENT '거래처 상태: 거래 중 또는 거래 중지. 중지면 새 발주 불가',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 거래 시작 일자 역할',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (partner_id),
  UNIQUE KEY uk_partner_1 (business_no) /* P-20 값이 있을 때만 */,
  CONSTRAINT ck_partner_status_grp CHECK (status IS NULL OR LEFT(status, 15) = 'PARTNER_STATUS.'),
  CONSTRAINT ck_partner_business_no CHECK (business_no IS NULL OR REGEXP_LIKE(business_no, '^[0-9]{10}$')) /* P-20 (검증 숫자는 앱) */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='거래처';
