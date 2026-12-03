-- 자동 복사본: sql/ddl/11_review.sql (node sql/gen/to-flyway.js). 여기서 고치지 마세요.
-- =====================================================================
-- 11_review.sql : 테이블 2개 · 27칸 (MySQL 8.4, 축소 설계)
-- 설계: docs/design/reduced/11-review.md
-- 이 파일은 sql/gen/generate.js가 만듭니다. 직접 고치지 말고 문서·spec을 고친 뒤 다시 만드세요.
-- FK는 90_foreign_keys.sql, 트리거는 91_triggers.sql에 있습니다.
-- =====================================================================
SET NAMES utf8mb4;

-- 리뷰 (20칸)
CREATE TABLE review (
  review_id                        BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '리뷰ID: 리뷰 1개. 포인트 적립 건이 가리켜요',
  order_id                         BIGINT UNSIGNED NOT NULL COMMENT '주문ID: 산 사람만 써요(구매 인증). 주문할 때 회원이었던 주문만 돼요. 가져온 비회원 주문은 안 돼요(D5)',
  order_item_seq                   INT UNSIGNED NOT NULL COMMENT '주문 상품 순번: 대표 줄. (주문ID, 이 칸)으로 주문 상품을 가리켜요. 리뷰 적립 확정은 이 줄의 구매 확정이 기준이에요',
  product_id                       BIGINT UNSIGNED NOT NULL COMMENT '상품ID: (주문ID, 이 칸) UK로 한 주문 같은 상품에 리뷰 1개. 상품 화면에서 리뷰를 모아 보여요',
  member_id                        BIGINT UNSIGNED NOT NULL COMMENT '회원ID: 작성한 회원 = 그 주문의 회원',
  sku_id                           BIGINT UNSIGNED NOT NULL COMMENT 'SKU ID: "블랙 / M 구매" 표시. 대표 줄의 SKU이고, 교환했으면 교환받은 SKU예요',
  rating                           TINYINT NOT NULL COMMENT '별점: 1~5. 평균은 계산하고 저장하지 않아요',
  size_feel_type                   VARCHAR(71) NOT NULL COMMENT '사이즈 체감 코드: 작아요 / 정사이즈 / 커요. 패션몰 리뷰의 핵심 정보',
  review_content                   VARCHAR(2000) NULL COMMENT '리뷰 내용: 게시·숨김이면 10자 이상, 삭제면 비워요(탈퇴·작성자 삭제 때 내용을 지우려고)',
  review_edited_at                 DATETIME(3) NULL COMMENT '리뷰 수정 일시: 고객이 별점·내용·사진을 고친 마지막 시각. "수정됨" 표시. 수정일시는 관리자 답변·숨김에도 바뀌어서 따로 둬요',
  status                           VARCHAR(71) NOT NULL DEFAULT 'REVIEW_STATUS.POSTED' COMMENT '리뷰 상태: 게시, 숨김, 삭제',
  private_reason_type              VARCHAR(71) NULL COMMENT '리뷰 비공개 사유 코드: 숨김: 욕설, 광고, 개인정보 노출, 반품 완료(시스템). 삭제: 작성자 삭제, 탈퇴. 게시면 비어 있어요',
  hidden_by_admin_id               BIGINT UNSIGNED NULL COMMENT '숨김 처리 관리자ID: 관리자가 숨겼으면 필수(공개한 삭제 기준 안에서만). 시스템 숨김·삭제면 비어 있어요',
  reply_content                    VARCHAR(2000) NULL COMMENT '관리자 답변 내용: 리뷰 1개에 답변 1개라 테이블 대신 칸으로 둬요',
  reply_admin_id                   BIGINT UNSIGNED NULL COMMENT '답변 관리자ID: 답변이 있으면 필수',
  replied_at                       DATETIME(3) NULL COMMENT '답변 일시: 답변을 마지막으로 쓴 시각. 답변이 있으면 필수',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 리뷰 작성 일시 역할. 한 번 정하면 바뀌지 않아요',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간(관리자 답변·숨김 포함)',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (review_id),
  UNIQUE KEY uk_review_1 (order_id, product_id) /* RV-01 한 주문 같은 상품 = 리뷰 1개 */,
  KEY ix_review_1 (product_id, status, created_at),
  KEY ix_review_2 (member_id),
  CONSTRAINT ck_review_size_feel_type_grp CHECK (size_feel_type IS NULL OR LEFT(size_feel_type, 15) = 'SIZE_FEEL_TYPE.'),
  CONSTRAINT ck_review_status_grp CHECK (status IS NULL OR LEFT(status, 14) = 'REVIEW_STATUS.'),
  CONSTRAINT ck_review_private_reason_type_grp CHECK (private_reason_type IS NULL OR LEFT(private_reason_type, 27) = 'REVIEW_PRIVATE_REASON_TYPE.'),
  CONSTRAINT ck_review_rating CHECK (rating BETWEEN 1 AND 5) /* RV-05 */,
  CONSTRAINT ck_review_content CHECK (status = 'REVIEW_STATUS.DELETED' OR CHAR_LENGTH(TRIM(review_content)) >= 10) /* RV-06 */,
  CONSTRAINT ck_review_reason CHECK ((status = 'REVIEW_STATUS.POSTED' AND private_reason_type IS NULL) OR (status = 'REVIEW_STATUS.HIDDEN' AND private_reason_type IN ('REVIEW_PRIVATE_REASON_TYPE.ABUSE','REVIEW_PRIVATE_REASON_TYPE.AD','REVIEW_PRIVATE_REASON_TYPE.PRIVACY','REVIEW_PRIVATE_REASON_TYPE.RETURNED')) OR (status = 'REVIEW_STATUS.DELETED' AND private_reason_type IN ('REVIEW_PRIVATE_REASON_TYPE.AUTHOR_DELETE','REVIEW_PRIVATE_REASON_TYPE.WITHDRAW'))) /* RV-07 */,
  CONSTRAINT ck_review_hidden_by CHECK ((private_reason_type IN ('REVIEW_PRIVATE_REASON_TYPE.ABUSE','REVIEW_PRIVATE_REASON_TYPE.AD','REVIEW_PRIVATE_REASON_TYPE.PRIVACY')) = (hidden_by_admin_id IS NOT NULL)) /* RV-08 */,
  CONSTRAINT ck_review_reply CHECK ((reply_content IS NULL) = (reply_admin_id IS NULL) AND (reply_content IS NULL) = (replied_at IS NULL)) /* RV-09 */,
  CONSTRAINT ck_review_edited CHECK (review_edited_at IS NULL OR review_edited_at >= created_at) /* RV-10 */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='리뷰';

-- 리뷰 이미지 (7칸)
CREATE TABLE review_image (
  review_id                        BIGINT UNSIGNED NOT NULL COMMENT '리뷰ID: 어느 리뷰의 사진인지',
  image_seq                        INT UNSIGNED NOT NULL COMMENT '리뷰 이미지 순번: 1~5. 보이는 순서도 이 칸이 정해요',
  image_url                        VARCHAR(1000) NOT NULL COMMENT '리뷰 이미지 주소: 파일이 저장된 위치. 리뷰가 삭제되면 파일과 행을 함께 지워요',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 올린 시각',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: 데이터를 생성한 사용자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시: 마지막으로 수정된 시간',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자: 마지막으로 수정한 사용자',
  PRIMARY KEY (review_id, image_seq),
  CONSTRAINT ck_review_image_seq CHECK (image_seq BETWEEN 1 AND 5) /* RV-17 */,
  CONSTRAINT ck_review_image_url CHECK (image_url LIKE 'https://%' OR image_url LIKE '/%')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='리뷰 이미지';
