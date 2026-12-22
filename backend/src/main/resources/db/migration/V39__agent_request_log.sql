-- =====================================================================
-- V39 AI 에이전트 요청 기록 (2026-12-22)
--   에이전트가 공개 API(/api/agent/**)를 부를 때마다 1행: 무엇을(검색·상품 보기·장바구니), 언제, 결과(상태 코드), 걸린 시간.
--   관리자 > AI 에이전트 > "요청 기록" 탭이 이걸로 "어디에 들렀고 다음 행동까지 얼마나 걸렸나" 타임라인을 보여 줘요.
--   ⚠️ 고객 브라우저에는 아무것도 심지 않아요(쿠키 없음). 서버가 받은 에이전트 요청만 적어요.
--   회원은 위임ID로만 이어요(이름·아이디·IP 원문 없음). 30일 지나면 매일 새벽 자동 삭제(AgentRequestLogJobs).
-- 축소 설계 밖 추가 표예요. 이 파일은 백엔드에만 있어요
-- =====================================================================
SET NAMES utf8mb4;

CREATE TABLE agent_request_log (
  agent_request_log_id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '에이전트 요청 기록ID: 요청 1번마다 1행. 30일 보관',
  agent_client_id                  BIGINT UNSIGNED NULL COMMENT '에이전트 클라이언트ID: 키가 없거나 무효면 비어 있어요',
  agent_grant_id                   BIGINT UNSIGNED NULL COMMENT '회원 에이전트 위임ID: 접근 토큰을 같이 보냈을 때만. 회원별 흐름을 묶어요',
  action_type                      VARCHAR(20) NOT NULL COMMENT '요청 종류: SEARCH(검색), PRODUCT(상품 보기), TOKEN(토큰), CART_VIEW, CART_ADD, CART_REMOVE',
  product_code                     VARCHAR(50) NULL COMMENT '상품 코드: 상품 보기일 때',
  sku_code                         VARCHAR(60) NULL COMMENT 'SKU 코드: 담기·빼기일 때',
  search_query                     VARCHAR(100) NULL COMMENT '검색어 또는 카테고리: 검색일 때 (100자까지 자름)',
  status_code                      SMALLINT NOT NULL COMMENT '응답 상태 코드: 200 성공, 401·403·404·429 실패',
  is_rejected                      BOOLEAN NOT NULL DEFAULT FALSE COMMENT '담기 거절: 응답은 200이어도 규칙(품절·한도 등) 때문에 못 담았으면 1. 사유는 agent_cart_change_log',
  duration_ms                      INT NOT NULL COMMENT '처리 시간(밀리초)',
  requested_at                     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '요청 일시',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자: agent-api(실제 요청), demo-seed(데모 데이터로 만든 기록)',
  PRIMARY KEY (agent_request_log_id),
  KEY ix_agent_request_log_1 (requested_at),
  KEY ix_agent_request_log_2 (agent_client_id, requested_at),
  CONSTRAINT ck_agent_request_log_action CHECK (action_type IN ('SEARCH', 'PRODUCT', 'TOKEN', 'CART_VIEW', 'CART_ADD', 'CART_REMOVE')),
  CONSTRAINT fk_agent_request_log_client FOREIGN KEY (agent_client_id) REFERENCES agent_client (agent_client_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='AI 에이전트 요청 기록 (30일 보관)';
