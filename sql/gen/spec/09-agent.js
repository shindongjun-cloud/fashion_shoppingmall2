// AI 에이전트 연동 도메인 5개 (docs/design/reduced/09-agent.md, AG 조건, 원본 유지 조건은 docs/design/09-agent/03-integrity.md)
const { C, G, S } = require('./h');
const AL = 'AGENT_LEVEL', GS = 'AGENT_GRANT_STATUS', CA = 'AGENT_CART_ACTION_TYPE', HC = 'AGENT_GRANT_CHANGE_TYPE';

const groups = {
  AGENT_RATE_TIER: S('에이전트 속도 한도 등급', 'AGENT', 'INTEGER', [['BASIC', '기본', '60', '분당 요청 수'], ['PARTNER', '파트너', '300', '분당 요청 수']], { desc: '설정 값 = 분당 요청 횟수' }),
  AGENT_LEVEL: S('에이전트 단계', 'AGENT', 'INTEGER', [['VIEW_PRODUCT', '상품 조회', '1', '로그인 없이 상품 정보만'], ['VIEW_CART', '장바구니 보기', '2', '회원 위임 필요'], ['EDIT_CART', '장바구니 담기·빼기', '3', '회원 위임 필요']], { desc: 'AG-03 주문·결제 값이 없음(에이전트 주문 금지 2번째 겹). 설정 값 = 단계 순서' }),
  AGENT_CLIENT_STATUS: G('에이전트 클라이언트 상태', 'AGENT', 'APPLIED:신청, APPROVED:승인, SUSPENDED:정지, TERMINATED:해지'),
  API_KEY_STATUS: G('API 키 상태', 'AGENT', 'ACTIVE:사용, ROTATING:교체 유예, EXPIRED:만료, REVOKED:무효'),
  AGENT_GRANT_STATUS: G('위임 상태', 'AGENT', 'ACTIVE:사용, PAUSED:일시 정지, EXPIRED:만료, REVOKED:철회'),
  AGENT_REVOKE_TYPE: G('위임 철회 구분', 'AGENT', 'CUSTOMER:고객, ADMIN:관리자, MEMBER_WITHDRAW:회원 탈퇴, AGENT_TERMINATED:에이전트 해지, RECONNECT:재연결, LEVEL_REDUCED:허용 단계 축소'),
  AGENT_GRANT_CHANGE_TYPE: G('위임 변경 구분', 'AGENT', 'CONSENT:동의, LEVEL_CHANGE:단계 변경, EXTEND:기간 연장, PAUSE:일시 정지, RESUME:재개, REVOKE:철회, EXPIRE:만료'),
  AGENT_CART_ACTION_TYPE: G('장바구니 변경 동작 구분', 'AGENT', 'AGENT_ADD:에이전트 담기, AGENT_QTY_CHANGE:에이전트 수량 변경, AGENT_REMOVE:에이전트 빼기, CUSTOMER_EDIT:고객이 에이전트 상품 수정, CUSTOMER_REMOVE:고객이 에이전트 상품 뺌, ADD_REJECTED:담기 거절'),
  AGENT_REJECT_REASON_TYPE: G('담기 거절 사유 구분', 'AGENT', 'CUSTOMER_MANAGED:고객 관리 상품, DAILY_LIMIT:하루 한도, ITEM_LIMIT:100종 초과, NOT_SELLABLE:판매 불가, READD_BLOCKED:다시 담기 금지 기간, QTY_LIMIT:수량 상한, BLOCKED:차단 중'),
};

const specs = {
  agent_client: {
    auto: 'agent_client_id',
    cols: {
      rate_tier_type: C('AGENT_RATE_TIER', { nn: true, def: 'BASIC' }), allowed_level_type: C(AL, { nn: true, def: 'VIEW_PRODUCT' }), status: C('AGENT_CLIENT_STATUS', { def: 'APPLIED' }),
      client_code: 'VARCHAR(20)', service_name: 'VARCHAR(100) NOT NULL', operator_name: 'VARCHAR(100) NOT NULL', operator_contact_email: 'VARCHAR(200) NOT NULL',
      redirect_uri: 'VARCHAR(500) NOT NULL', block_count: 'INT NOT NULL DEFAULT 0', block_reason: 'VARCHAR(300) NULL', suspend_reason: 'VARCHAR(300) NULL',
    },
    uk: [{ cols: ['client_code'] }],
    checks: [
      ['approved', "status = 'AGENT_CLIENT_STATUS.APPLIED' OR (approved_by_id IS NOT NULL AND approved_at IS NOT NULL AND terms_id IS NOT NULL AND terms_agreed_at IS NOT NULL)", 'AG-04'],
      ['suspend_reason', "status NOT IN ('AGENT_CLIENT_STATUS.SUSPENDED','AGENT_CLIENT_STATUS.TERMINATED') OR suspend_reason IS NOT NULL", 'AG-06'],
      ['redirect', "redirect_uri LIKE 'https://%'", 'AG-07'],
      ['block', 'block_count >= 0 AND (block_count = 0 OR block_reason IS NOT NULL)', 'AG-66'],
      ['block_3', "block_count < 3 OR (status IN ('AGENT_CLIENT_STATUS.SUSPENDED','AGENT_CLIENT_STATUS.TERMINATED') AND blocked_until_at IS NULL)", 'AG-45 3회면 정지(무기한)'],
    ],
    fks: [['terms_id', 'terms', 'terms_id', 'terms'], ['approved_by_id', 'admin', 'admin_id', 'approved_by']],
  },
  agent_api_key: {
    cols: { status: C('API_KEY_STATUS', { def: 'ACTIVE' }), key_prefix: 'VARCHAR(20) NOT NULL', revoke_reason: 'VARCHAR(300) NULL' },
    nn: ['expires_at'],
    uk: [{ cols: ['key_hash'], note: 'AG-14' }, { cols: "((CASE WHEN status = 'API_KEY_STATUS.ACTIVE' THEN agent_client_id END))", note: 'AG-15 에이전트마다 사용 키 1개' }],
    checks: [
      ['expires', 'expires_at = created_at + INTERVAL 1 YEAR', 'AG-16'],
      ['grace', "status <> 'API_KEY_STATUS.ROTATING' OR grace_until_at IS NOT NULL", 'AG-16'],
      ['revoked', "status <> 'API_KEY_STATUS.REVOKED' OR (revoked_at IS NOT NULL AND revoke_reason IS NOT NULL AND revoked_by_admin_id IS NOT NULL)", 'AG-16, AG-65'],
    ],
    fks: [['agent_client_id', 'agent_client', 'agent_client_id', 'client'], ['revoked_by_admin_id', 'admin', 'admin_id', 'revoked_by']],
  },
  member_agent_grant: {
    auto: 'agent_grant_id',
    cols: {
      grant_level_type: C(AL, { nn: true, only: ['VIEW_CART', 'EDIT_CART'] }), revoke_type: C('AGENT_REVOKE_TYPE', { nn: false }), status: C(GS, { def: 'ACTIVE' }),
      consent_text_snapshot: 'VARCHAR(2000) NOT NULL', daily_cart_limit: 'INT NOT NULL DEFAULT 30',
    },
    nn: ['level_consented_at', 'expires_at'],
    uk: [
      { cols: ['agent_grant_id', 'member_id', 'agent_client_id'], note: 'AG-64 변경 기록 복합 FK 대상' },
      { cols: ['agent_grant_id', 'member_id'], note: 'O-172 장바구니 복합 FK 대상' },
      { cols: ['refresh_token_hash'], note: 'AG-21' },
      { cols: [`(CASE WHEN status IN ('${GS}.ACTIVE','${GS}.PAUSED') THEN member_id END)`, `(CASE WHEN status IN ('${GS}.ACTIVE','${GS}.PAUSED') THEN agent_client_id END)`], note: 'AG-19 회원 × 에이전트마다 살아 있는 위임 1개' },
    ],
    checks: [
      ['period', 'expires_at > level_consented_at AND expires_at <= created_at + INTERVAL 1 YEAR', 'AG-22'],
      ['daily_limit', 'daily_cart_limit BETWEEN 1 AND 30', 'AG-23'],
      ['revoked', `(status = '${GS}.REVOKED') = (revoked_at IS NOT NULL AND revoke_type IS NOT NULL)`, 'AG-24, AG-35'],
    ],
    fks: [['member_id', 'member', 'member_id', 'member'], ['agent_client_id', 'agent_client', 'agent_client_id', 'client']],
  },
  member_agent_grant_history: {
    cols: {
      change_type: C(HC, { nn: true }), before_level_type: C(AL, { nn: false }), after_level_type: C(AL, { nn: false }),
      changed_by_type: C('ACTOR_TYPE', { nn: true, only: ['CUSTOMER', 'ADMIN', 'SYSTEM'] }), consent_text_snapshot: 'VARCHAR(2000) NULL', change_reason: 'VARCHAR(300) NULL',
    },
    checks: [
      ['level', `change_type <> '${HC}.LEVEL_CHANGE' OR (before_level_type IS NOT NULL AND after_level_type IS NOT NULL)`, 'AG-37'],
      ['consent', `change_type <> '${HC}.CONSENT' OR (after_level_type IS NOT NULL AND consent_text_snapshot IS NOT NULL)`, 'AG-37'],
      ['extend', `change_type <> '${HC}.EXTEND' OR (before_expires_at IS NOT NULL AND after_expires_at IS NOT NULL)`, 'AG-37'],
    ],
    fks: [['agent_grant_id', 'member_agent_grant', 'agent_grant_id', 'grant']],
  },
  agent_cart_change_log: {
    auto: 'agent_cart_change_id',
    cols: { change_action_type: C(CA, { nn: true }), reject_reason_type: C('AGENT_REJECT_REASON_TYPE', { nn: false }), before_quantity: 'INT NOT NULL DEFAULT 0', after_quantity: 'INT NOT NULL DEFAULT 0' },
    nn: ['member_id', 'sku_id', 'agent_grant_id', 'agent_client_id'],
    idx: ['agent_client_id, member_id, sku_id, created_at'],
    checks: [
      ['reject', `(change_action_type = '${CA}.ADD_REJECTED') = (reject_reason_type IS NOT NULL) AND (change_action_type <> '${CA}.ADD_REJECTED' OR after_quantity = before_quantity)`, 'AG-48'],
      ['remove', `change_action_type NOT IN ('${CA}.AGENT_REMOVE','${CA}.CUSTOMER_REMOVE') OR after_quantity = 0`, 'AG-48'],
      ['qty', `before_quantity BETWEEN 0 AND 99 AND after_quantity BETWEEN 0 AND 99 AND (change_action_type NOT IN ('${CA}.AGENT_ADD','${CA}.AGENT_QTY_CHANGE') OR after_quantity <= 5)`, 'AG-50 (5개 = V-84)'],
    ],
    fks: [['agent_grant_id, member_id, agent_client_id', 'member_agent_grant', 'agent_grant_id, member_id, agent_client_id', 'grant'], ['sku_id', 'sku', 'sku_id', 'sku']],
  },
};
module.exports = { groups, specs };
