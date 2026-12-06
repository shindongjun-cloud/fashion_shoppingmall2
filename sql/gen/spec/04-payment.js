// 결제 도메인 6개 (docs/design/reduced/04-payment.md, PM 조건, 원본 유지 조건은 docs/design/04-payment/03-integrity.md)
const { C, G } = require('./h');
const PS = 'PAYMENT_STATUS';
const NO_CARD_NO = (col) => `${col} IS NULL OR NOT REGEXP_LIKE(${col}, '[0-9]{13}')`;

const groups = {
  PAYMENT_METHOD_TYPE: G('결제 수단 구분', 'PAYMENT', 'CARD:카드, EASY_PAY:간편결제'),
  PAYMENT_STATUS: G('결제 상태', 'PAYMENT', 'IN_PROGRESS:진행 중, DONE:완료, FAILED:실패, ABORTED:포기, EXPIRED:만료, UNKNOWN:확인 필요, PARTIAL_CANCELED:부분 취소, CANCELED:전체 취소'),
  FAIL_GUIDE_TYPE: G('고객 안내 구분', 'PAYMENT', 'OTHER_METHOD:다른 수단으로, RETRY:다시 시도, CARD_COMPANY:카드사 문의, CHECK_BALANCE:잔액 확인'),
  // V19: 목록에 없는 카드사·구분을 받는 값(순서 999)
  CARD_ISSUER: (g => (g.values.push(['ETC', '기타 카드사', { customer: '카드', desc: '토스 카드사 코드를 우리 목록에 없는 값으로 받은 경우', order: 999 }]), g))(G('카드사', 'PAYMENT', 'SHINHAN:신한카드, KB:KB국민카드, SAMSUNG:삼성카드, HYUNDAI:현대카드, LOTTE:롯데카드, HANA:하나카드, WOORI:우리카드, BC:BC카드, NH:NH농협카드', { manage: 'OPERATION', desc: '토스 카드사 코드와 대조 필요(검증 필요)' })),
  CARD_TYPE: (g => (g.values.push(['UNKNOWN', '미확인', { desc: '토스가 카드 구분을 알려 주지 않은 경우(해외 카드 등)', order: 999 }]), g))(G('카드 구분', 'PAYMENT', 'CREDIT:신용, CHECK:체크, GIFT:기프트')),
  EASY_PAY_PROVIDER_TYPE: G('간편결제사 구분', 'PAYMENT', 'TOSSPAY:토스페이'),
  EASY_PAY_METHOD_TYPE: G('간편결제 수단 구분', 'PAYMENT', 'CARD:카드, ACCOUNT:계좌, BALANCE:충전금·포인트'),
  REFUND_METHOD_TYPE: G('환급 방식 구분', 'PAYMENT', 'PG_CANCEL:청구 취소, DIRECT_TRANSFER:직접 송금'),
  CANCEL_REASON_TYPE: G('취소 사유 구분', 'PAYMENT', 'CLAIM_REFUND:고객 클레임 환불, SOLD_OUT:판매자 품절, COMPENSATION:보상 취소, ADMIN:관리자 취소, PG_OFFSET:결제업자 상계'),
  CANCEL_STATUS: G('취소 상태', 'PAYMENT', 'REQUESTED:요청, DONE:완료, FAILED:실패, UNKNOWN:확인 필요'),
  PAYMENT_ACTOR_TYPE: G('결제 처리자 구분', 'PAYMENT', 'CUSTOMER:고객, WEBHOOK:웹훅, RECONCILE:대사 작업, JOB:정기 작업, ADMIN:관리자, PG:결제업자, SYSTEM:시스템'),
  PAYMENT_STATUS_REASON_TYPE: G('결제 상태 변경 사유 구분', 'PAYMENT', 'OPENED:결제창 열림, APPROVED:승인 성공, REJECTED:승인 거절, ABANDONED:고객 포기, SUPERSEDED:새 시도로 대체, NO_RESPONSE:응답 없음, PG_QUERY:결제사 조회로 확인, PARTIAL_CANCEL:부분 취소, FULL_CANCEL:전체 취소, COMPENSATION:보상 취소, PG_OFFSET:결제업자 상계, RECONCILE_FIX:대사로 정정'),
  PG_API_TYPE: G('결제사 호출 구분', 'PAYMENT', 'CONFIRM:승인, QUERY:조회, CANCEL:취소'),
  HTTP_METHOD: G('요청 방식', 'COMMON', 'GET:GET, POST:POST'),
  CALL_RESULT: G('통신 결과', 'COMMON', 'SUCCESS:성공, FAIL_RESPONSE:실패 응답, NO_RESPONSE:응답 없음'),
  WEBHOOK_EVENT_TYPE: G('웹훅 이벤트 구분', 'PAYMENT', 'PAYMENT_STATUS_CHANGED:결제 상태 변경, CANCEL_STATUS_CHANGED:취소 상태 변경'),
  WEBHOOK_STATUS: G('웹훅 처리 상태', 'PAYMENT', 'RECEIVED:받음, DONE:처리 완료, RETRY_WAIT:재시도 대기, IGNORED:무시, FAILED:실패'),
};

const specs = {
  payment: {
    auto: 'payment_id',
    cols: {
      method_type: C('PAYMENT_METHOD_TYPE', { nn: true }), status: C(PS, { def: 'IN_PROGRESS' }), fail_guide_type: C('FAIL_GUIDE_TYPE', { nn: false }),
      live_order_id: `BIGINT UNSIGNED GENERATED ALWAYS AS (CASE WHEN status NOT IN ('${PS}.FAILED','${PS}.ABORTED','${PS}.EXPIRED','${PS}.CANCELED') THEN order_id END) STORED`,
      pg_order_no: 'VARCHAR(64)', pg_order_name: 'VARCHAR(100) NOT NULL', pg_payment_key: 'VARCHAR(200)', confirm_idempotency_key: 'VARCHAR(100)',
      confirm_retry_count: 'INT NOT NULL DEFAULT 0', pg_merchant_code: 'VARCHAR(50) NOT NULL', request_ip_masked: 'VARCHAR(50) NULL',
      request_amount: 'BIGINT NOT NULL', canceled_total_amount: 'BIGINT NOT NULL DEFAULT 0', cancel_pending_amount: 'BIGINT NOT NULL DEFAULT 0', cancelable_amount: 'BIGINT NOT NULL',
      is_partial_cancelable: 'TINYINT(1) NOT NULL DEFAULT 1', pg_status: 'VARCHAR(30) NULL', fail_code: 'VARCHAR(100) NULL', fail_message: 'VARCHAR(500) NULL', receipt_url: 'VARCHAR(1000) NULL',
    },
    nn: ['order_id', 'payment_terms_agreed_at'],
    uk: [{ cols: ['live_order_id'], note: 'PM-03 주문당 살아 있는 결제 1개' }, { cols: ['pg_order_no'], note: 'PM-01' }, { cols: ['pg_payment_key'], note: 'PM-02' }, { cols: ['confirm_idempotency_key'], note: 'PM-02' }, { cols: ['payment_id', 'method_type'], note: '수단 상세 복합 FK 대상' }],
    ukNull: ['live_order_id', 'pg_payment_key'],
    idx: ['order_id', 'status, unknown_at'],
    checks: [
      ['pg_order_no', "REGEXP_LIKE(pg_order_no, '^[A-Za-z0-9_-]{6,64}$', 'c')", 'PM-01 (검증 필요)'],
      ['amount_min', 'request_amount >= 100', 'PM-04'],
      ['cancelable', 'canceled_total_amount >= 0 AND cancel_pending_amount >= 0 AND cancelable_amount >= 0 AND cancelable_amount = request_amount - canceled_total_amount - cancel_pending_amount', 'PM-07'],
      ['approved', `status NOT IN ('${PS}.DONE','${PS}.PARTIAL_CANCELED','${PS}.CANCELED') OR (approved_at IS NOT NULL AND pg_payment_key IS NOT NULL)`, 'PM-09'],
      ['failed', `status <> '${PS}.FAILED' OR fail_code IS NOT NULL`, 'PM-10'],
      ['unknown', `status <> '${PS}.UNKNOWN' OR unknown_at IS NOT NULL`, 'PM-10'],
      ['canceled', `(status <> '${PS}.CANCELED' OR cancelable_amount = 0) AND (status <> '${PS}.PARTIAL_CANCELED' OR (canceled_total_amount > 0 AND canceled_total_amount < request_amount))`, 'PM-11'],
      ['in_progress', `status <> '${PS}.IN_PROGRESS' OR approved_at IS NULL`, 'PM-12'],
      ['fail_guide', `fail_guide_type IS NULL OR status IN ('${PS}.FAILED','${PS}.ABORTED','${PS}.EXPIRED')`, 'PM-16'],
      ['retry', 'confirm_retry_count BETWEEN 0 AND 3', 'PM-17'],
    ],
    fks: [['order_id', 'orders', 'order_id', 'orders']],
  },
  payment_method_detail: {
    cols: {
      method_type: C('PAYMENT_METHOD_TYPE', { nn: true }), card_issuer_code: C('CARD_ISSUER', { nn: false }), card_type: C('CARD_TYPE', { nn: false }),
      easy_pay_provider_type: C('EASY_PAY_PROVIDER_TYPE', { nn: false }), easy_pay_method_type: C('EASY_PAY_METHOD_TYPE', { nn: false }),
      card_no_masked: 'VARCHAR(30) NULL', card_approval_no: 'VARCHAR(20) NULL', easy_pay_discount_amount: 'BIGINT NOT NULL DEFAULT 0', easy_pay_balance_amount: 'BIGINT NOT NULL DEFAULT 0',
    },
    checks: [
      ['card_no', "card_no_masked IS NULL OR (REGEXP_LIKE(card_no_masked, '^[0-9*-]+$') AND NOT REGEXP_LIKE(card_no_masked, '[0-9]{13}'))", 'PM-39'],
      ['approval_no', "card_approval_no IS NULL OR REGEXP_LIKE(card_approval_no, '^[0-9]+$')", 'PM-40'],
      ['card_fields', "(method_type = 'PAYMENT_METHOD_TYPE.CARD' OR easy_pay_method_type = 'EASY_PAY_METHOD_TYPE.CARD') = (card_issuer_code IS NOT NULL AND card_no_masked IS NOT NULL AND card_type IS NOT NULL AND card_approval_no IS NOT NULL)", 'PM-44'],
      ['easy_fields', "(method_type = 'PAYMENT_METHOD_TYPE.EASY_PAY') = (easy_pay_provider_type IS NOT NULL AND easy_pay_method_type IS NOT NULL)", 'PM-44'],
      ['easy_amounts', "easy_pay_discount_amount >= 0 AND easy_pay_balance_amount >= 0 AND (method_type = 'PAYMENT_METHOD_TYPE.EASY_PAY' OR (easy_pay_discount_amount = 0 AND easy_pay_balance_amount = 0))", 'PM-44'],
    ],
    fks: [['payment_id, method_type', 'payment', 'payment_id, method_type', 'payment']],
  },
  payment_cancel: {
    cols: {
      refund_method_type: C('REFUND_METHOD_TYPE', { nn: true }), cancel_reason_type: C('CANCEL_REASON_TYPE', { nn: true }), status: C('CANCEL_STATUS', { def: 'REQUESTED' }),
      requested_by_type: C('PAYMENT_ACTOR_TYPE', { nn: true, only: ['CUSTOMER', 'ADMIN', 'SYSTEM', 'PG'] }),
      cancel_idempotency_key: 'VARCHAR(100)', cancel_retry_count: 'INT NOT NULL DEFAULT 0', pg_cancel_key: 'VARCHAR(200)',
      cancel_amount: 'BIGINT NOT NULL', pg_balance_after_amount: 'BIGINT NULL', cancel_reason: 'VARCHAR(200) NOT NULL', fail_code: 'VARCHAR(100) NULL', fail_message: 'VARCHAR(500) NULL',
    },
    uk: [{ cols: ['cancel_idempotency_key'], note: 'PM-64' }, { cols: ['pg_cancel_key'], note: 'PM-64 직접 송금이면 비어 있음' }],
    ukNull: ['pg_cancel_key'],
    idx: ['status', 'refund_id'],
    checks: [
      ['amount', 'cancel_amount > 0', 'PM-65'],
      ['done', "status <> 'CANCEL_STATUS.DONE' OR (canceled_at IS NOT NULL AND (pg_cancel_key IS NOT NULL OR refund_method_type = 'REFUND_METHOD_TYPE.DIRECT_TRANSFER'))", 'PM-72, PM-139'],
      ['failed', "status <> 'CANCEL_STATUS.FAILED' OR fail_code IS NOT NULL", 'PM-72'],
      ['pg_offset', "(cancel_reason_type = 'CANCEL_REASON_TYPE.PG_OFFSET') = (requested_by_type = 'PAYMENT_ACTOR_TYPE.PG')", 'PM-73'],
      ['requester', "requested_by_type NOT IN ('PAYMENT_ACTOR_TYPE.CUSTOMER','PAYMENT_ACTOR_TYPE.ADMIN') OR requested_by_id IS NOT NULL", 'PM-74'],
      ['retry', 'cancel_retry_count BETWEEN 0 AND 3', 'PM-75'],
      ['refund', "cancel_reason_type NOT IN ('CANCEL_REASON_TYPE.CLAIM_REFUND','CANCEL_REASON_TYPE.SOLD_OUT') OR refund_id IS NOT NULL", 'PM-140'],
      ['seq', 'cancel_seq >= 1'],
    ],
    fks: [['payment_id', 'payment', 'payment_id', 'payment'], ['refund_id', 'refund', 'refund_id', 'refund']],
  },
  payment_status_history: {
    cols: {
      before_status: C(PS, { nn: false }), after_status: C(PS, { nn: true }), change_reason_type: C('PAYMENT_STATUS_REASON_TYPE', { nn: true }),
      changed_by_type: C('PAYMENT_ACTOR_TYPE', { nn: true }), change_reason: 'VARCHAR(500) NULL',
    },
    checks: [
      ['admin_reason', "changed_by_type <> 'PAYMENT_ACTOR_TYPE.ADMIN' OR change_reason IS NOT NULL", 'PM-62'],
      ['actor_id', "(changed_by_type IN ('PAYMENT_ACTOR_TYPE.CUSTOMER','PAYMENT_ACTOR_TYPE.ADMIN')) = (changed_by_id IS NOT NULL)", 'PM-63'],
    ],
    fks: [['payment_id', 'payment', 'payment_id', 'payment']],
  },
  pg_api_log: {
    auto: 'pg_api_log_id',
    cols: {
      api_type: C('PG_API_TYPE', { nn: true }), http_method: C('HTTP_METHOD', { nn: true }), call_result: C('CALL_RESULT', { nn: true }),
      pg_merchant_code: 'VARCHAR(50) NOT NULL', request_path: 'VARCHAR(300) NOT NULL', idempotency_key: 'VARCHAR(100) NULL', pg_trace_id: 'VARCHAR(100) NULL',
      request_body_masked: 'TEXT NULL', http_status: 'SMALLINT NULL', response_body_masked: 'TEXT NULL', error_code: 'VARCHAR(100) NULL', duration_ms: 'INT NULL',
      is_dispute_hold: 'TINYINT(1) NOT NULL DEFAULT 0',
    },
    nn: ['called_at'],
    idx: ['payment_id', 'delete_scheduled_at'],
    checks: [
      ['body_mask', `(${NO_CARD_NO('request_body_masked')}) AND (${NO_CARD_NO('response_body_masked')})`, 'PM-82'],
      ['no_response', "(call_result = 'CALL_RESULT.NO_RESPONSE') = (http_status IS NULL)", 'PM-83'],
      ['delete_1y', 'is_dispute_hold = 1 OR delete_scheduled_at = called_at + INTERVAL 1 YEAR', 'PM-86'],
      ['duration', 'duration_ms IS NULL OR duration_ms >= 0'],
    ],
    fks: [['payment_id', 'payment', 'payment_id', 'payment'], ['payment_id, cancel_seq', 'payment_cancel', 'payment_id, cancel_seq', 'cancel']],
  },
  pg_webhook_event: {
    auto: 'webhook_event_id',
    cols: {
      event_type: C('WEBHOOK_EVENT_TYPE', { nn: true }), status: C('WEBHOOK_STATUS', { def: 'RECEIVED' }),
      dedup_key: 'VARCHAR(200)', pg_payment_key: 'VARCHAR(200) NULL', body_masked: 'TEXT NOT NULL', process_attempt_count: 'INT NOT NULL DEFAULT 0',
      last_error_message: 'VARCHAR(1000) NULL', is_dispute_hold: 'TINYINT(1) NOT NULL DEFAULT 0',
    },
    uk: [{ cols: ['dedup_key'], note: 'PM-89' }],
    idx: ['status, next_retry_at', 'pg_payment_key', 'delete_scheduled_at'],
    checks: [
      ['state_fields', "(status <> 'WEBHOOK_STATUS.DONE' OR processed_at IS NOT NULL) AND (status <> 'WEBHOOK_STATUS.RETRY_WAIT' OR next_retry_at IS NOT NULL) AND (status <> 'WEBHOOK_STATUS.FAILED' OR last_error_message IS NOT NULL)", 'PM-90'],
      ['attempts', 'process_attempt_count BETWEEN 0 AND 10', 'PM-91'],
      ['body_mask', NO_CARD_NO('body_masked'), 'PM-93'],
      ['delete_1y', 'is_dispute_hold = 1 OR delete_scheduled_at = created_at + INTERVAL 1 YEAR', 'PM-94'],
    ],
    fks: [['payment_id', 'payment', 'payment_id', 'payment']],
  },
};
module.exports = { groups, specs };
