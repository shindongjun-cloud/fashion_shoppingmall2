// 환불·클레임 도메인 7개 (docs/design/reduced/08-refund.md, RF 조건, 원본 유지 조건은 docs/design/08-refund/03-integrity.md)
const { C, G } = require('./h');
const CIS = 'CLAIM_ITEM_STATUS', RIT = 'REFUND_ITEM_TYPE', RT = 'REFUND_TYPE', CT = 'CLAIM_TYPE';
const OPEN_ITEM = `status NOT IN ('${CIS}.REFUNDED','${CIS}.EXCHANGED','${CIS}.WITHDRAWN','${CIS}.SENT_BACK')`;
const I = (vs) => vs.map(v => `'${RIT}.${v}'`).join(',');
const PLUS = ['PRODUCT', 'COUPON_DEDUCT_RETURN', 'SHIPPING_FEE_REFUND', 'SHIPPING_DEDUCT_RETURN', 'DELAY_COMPENSATION'];
const MINUS = ['RETURN_FEE_DEDUCT', 'FIRST_LEG_DEDUCT', 'EXCHANGE_FEE_DEDUCT', 'COUPON_DEDUCT', 'POINT_SHORTFALL_DEDUCT', 'BOUNCE_FEE_DEDUCT'];
const NOT_SELF = (col) => `${col} IS NULL OR created_by <> CONCAT('ADMIN:', ${col})`;

const groups = {
  CLAIM_ACTION_TYPE: G('클레임 적용 처리 구분', 'REFUND', 'CANCEL:취소, RETURN_EXCHANGE:반품·교환, SOLD_OUT:품절 취소, DELIVERY_ACCIDENT:배송 사고, BOUNCE_REFUND:반송 뒤 환불, UNREQUESTED_RETURN:신청 없는 반품'),
  FAULT_TYPE: G('귀책 구분', 'REFUND', 'CUSTOMER:고객, SELLER:판매자, CARRIER:택배사, NONE:해당 없음'),
  CLAIM_DEADLINE_TYPE: G('신청 기한 구분', 'REFUND', 'DELIVERED_7D:배송 완료 + 7일, SELLER_3M_30D:받은 날 3개월·안 날 30일, NONE:기한 없음', { desc: '법 17조(검증 필요)' }),
  FEE_BEARER_TYPE: G('반품 배송비 부담 구분', 'REFUND', 'CUSTOMER:고객, COMPANY:회사'),
  CLAIM_TYPE: G('클레임 유형 구분', 'REFUND', 'PAID_CANCEL:결제 후 취소, RETURN_EXCHANGE:반품·교환, SOLD_OUT:품절 취소, DELIVERY_ACCIDENT:배송 사고 환불, BOUNCE_REFUND:반송 뒤 환불, UNREQUESTED_RETURN:신청 없는 반품'),
  CLAIM_REQUESTER_TYPE: G('클레임 신청자 구분', 'REFUND', 'ORDERER:주문자, ADMIN_PROXY:관리자 대리, SYSTEM:시스템'),
  CLAIM_CHANNEL_TYPE: G('클레임 접수 경로 구분', 'REFUND', 'MYPAGE:마이페이지, GUEST_LOOKUP:비회원 주문 조회, CS:고객센터, SYSTEM:시스템'),
  CLAIM_STATUS: G('클레임 상태', 'REFUND', 'RECEIVED:접수, COLLECTING:회수 중, INSPECTING:검수 중, PROCESSING:처리 중, COMPLETED:완료, WITHDRAWN:철회'),
  CLAIM_ITEM_ACTION_TYPE: G('클레임 처리 구분', 'REFUND', 'CANCEL:취소, RETURN:반품, EXCHANGE:교환'),
  JUDGMENT_TYPE: G('판정 결과 구분', 'REFUND', 'PENDING:미판정, APPROVED:승인, REJECTED:거절', { desc: '부분 차감 없음(시행령 24조, 검증 필요)' }),
  CLAIM_ITEM_STATUS: G('클레임 상품 상태', 'REFUND', 'RECEIVED:접수, CUSTOMER_CONFIRM_WAIT:고객 확인 대기, PICKUP_WAIT:회수 대기, ARRIVED:도착, INSPECTING:검수 중, APPROVED:승인, REJECTED:거절, REFUNDED:환불 완료, EXCHANGE_SHIPPED:교환 출고, EXCHANGED:교환 완료, WITHDRAWN:철회, SENT_BACK:반송 완료, NOT_ARRIVED:미도착'),
  CLAIM_HISTORY_TARGET_TYPE: G('클레임 이력 대상 구분', 'REFUND', 'CLAIM:클레임, CLAIM_ITEM:클레임 상품, JUDGMENT_CHANGE:판정 변경'),
  CLAIM_ACTOR_TYPE: G('클레임 상태 변경자 구분', 'REFUND', 'CUSTOMER:고객, ADMIN:관리자, SYSTEM:시스템, CARRIER:택배사 연동'),
  ATTACHMENT_TYPE: G('첨부 구분', 'REFUND', 'CUSTOMER_EVIDENCE:고객 증빙 사진, INSPECTION:검수 사진, ETC:기타'),
  REFUND_TYPE: G('환불 구분', 'REFUND', 'CLAIM_REFUND:클레임 환불, ADDITIONAL:추가 환불, DELAY_COMPENSATION:지연배상금 지급'),
  BANK: G('은행', 'REFUND', 'KB:KB국민은행, SHINHAN:신한은행, WOORI:우리은행, HANA:하나은행, NH:NH농협은행, IBK:IBK기업은행, KAKAO:카카오뱅크, TOSS:토스뱅크, K:케이뱅크, SC:SC제일은행, BUSAN:부산은행, POST:우체국', { manage: 'OPERATION', desc: '환불 계좌용(금융기관 테이블 대신)' }),
  HOLDER_CHECK_RESULT_TYPE: G('예금주 확인 결과 구분', 'REFUND', 'MATCHED:일치, MISMATCHED:불일치, UNCHECKED:미확인'),
  REFUND_STATUS: G('환불 상태', 'REFUND', 'CALCULATING:계산 중, ACCOUNT_WAIT:계좌 대기, EXECUTE_WAIT:실행 대기, EXECUTING:실행 중, COMPLETED:완료, PARTIAL_FAILED:일부 실패, FAILED:실패, CANCELED:취소'),
  REFUND_ITEM_TYPE: G('환불 항목 구분', 'REFUND', 'PRODUCT:상품 금액, RETURN_FEE_DEDUCT:반품 배송비 차감, FIRST_LEG_DEDUCT:처음 편도 차감, EXCHANGE_FEE_DEDUCT:교환 왕복비 차감, COUPON_DEDUCT:쿠폰 차감, COUPON_DEDUCT_RETURN:쿠폰 차감 반환, POINT_SHORTFALL_DEDUCT:적립 회수 부족 차감, BOUNCE_FEE_DEDUCT:반송비 차감, SHIPPING_FEE_REFUND:배송비 환불, SHIPPING_DEDUCT_RETURN:배송비 차감 반환, DELAY_COMPENSATION:지연배상금, ADMIN_ADJUST:관리자 조정'),
};

const specs = {
  claim_reason: {
    auto: 'claim_reason_id',
    cols: {
      applicable_action_type: C('CLAIM_ACTION_TYPE', { nn: true }), fault_type: C('FAULT_TYPE', { nn: true }), deadline_type: C('CLAIM_DEADLINE_TYPE', { nn: true }),
      return_fee_bearer_type: C('FEE_BEARER_TYPE', { nn: true }), status: C('USE_STATUS', { def: 'ACTIVE' }),
      claim_reason_code: 'VARCHAR(40)', claim_reason_name: 'VARCHAR(100) NOT NULL', is_photo_required: 'TINYINT(1) NOT NULL DEFAULT 0', is_customer_selectable: 'TINYINT(1) NOT NULL DEFAULT 1', display_order: 'INT NOT NULL DEFAULT 0',
    },
    uk: [{ cols: ['claim_reason_code'] }],
    checks: [
      ['code', "REGEXP_LIKE(claim_reason_code, '^[A-Z][A-Z0-9_]*$', 'c')"],
      ['fee_bearer', "fault_type NOT IN ('FAULT_TYPE.SELLER','FAULT_TYPE.CARRIER') OR return_fee_bearer_type = 'FEE_BEARER_TYPE.COMPANY'", 'RF-01'],
      ['system_only', "applicable_action_type NOT IN ('CLAIM_ACTION_TYPE.SOLD_OUT','CLAIM_ACTION_TYPE.BOUNCE_REFUND','CLAIM_ACTION_TYPE.UNREQUESTED_RETURN') OR is_customer_selectable = 0", 'RF-03'],
    ],
  },
  claim: {
    auto: 'claim_id',
    cols: {
      claim_type: C(CT, { nn: true }), requester_type: C('CLAIM_REQUESTER_TYPE', { nn: true }), channel_type: C('CLAIM_CHANNEL_TYPE', { nn: true }), status: C('CLAIM_STATUS', { def: 'RECEIVED' }),
      claim_no: 'VARCHAR(30)', request_detail: 'VARCHAR(2000) NULL', quoted_refund_amount: 'BIGINT NOT NULL DEFAULT 0',
    },
    nn: ['order_id', 'requested_at'],
    uk: [{ cols: ['claim_no'] }, { cols: ['claim_id', 'order_id'], note: 'RF-04 복합 FK 대상' }],
    idx: ['order_id', 'status'],
    checks: [
      ['system', `claim_type NOT IN ('${CT}.SOLD_OUT','${CT}.BOUNCE_REFUND','${CT}.UNREQUESTED_RETURN') OR (requester_type = 'CLAIM_REQUESTER_TYPE.SYSTEM' AND channel_type = 'CLAIM_CHANNEL_TYPE.SYSTEM')`, 'RF-05'],
      ['requester_id', "requester_type = 'CLAIM_REQUESTER_TYPE.SYSTEM' OR requester_id IS NOT NULL"],
      ['quoted', 'quoted_refund_amount >= 0'],
    ],
    fks: [['order_id', 'orders', 'order_id', 'orders']],
  },
  claim_item: {
    cols: {
      item_action_type: C('CLAIM_ITEM_ACTION_TYPE', { nn: true }), judgment_type: C('JUDGMENT_TYPE', { nn: true, def: 'PENDING' }), status: C(CIS, { def: 'RECEIVED' }),
      is_free_exchange: 'TINYINT(1) NOT NULL DEFAULT 0', quoted_item_refund_amount: 'BIGINT NOT NULL DEFAULT 0', refundable_amount: 'BIGINT NOT NULL', refunded_amount: 'BIGINT NOT NULL DEFAULT 0',
    },
    nn: ['order_id', 'request_reason_id'],
    uk: [
      { cols: ['claim_id', 'claim_item_seq', 'order_id'], note: 'RF-20 환불 항목·출고 상품 대상' },
      { cols: [`(CASE WHEN ${OPEN_ITEM} THEN order_id END)`, `(CASE WHEN ${OPEN_ITEM} THEN order_item_seq END)`], note: 'RF-19 진행 중 클레임 상품은 주문 상품마다 1개' },
    ],
    ukOk: ['order_item_seq'],
    idx: ['order_id, order_item_seq', 'return_shipment_id', 'status, refund_due_date'],
    checks: [
      ['exchange', "(item_action_type = 'CLAIM_ITEM_ACTION_TYPE.EXCHANGE') = (exchange_sku_id IS NOT NULL AND exchange_reservation_id IS NOT NULL)", 'RF-24'],
      ['free_exchange', "is_free_exchange = 0 OR item_action_type = 'CLAIM_ITEM_ACTION_TYPE.EXCHANGE'", 'RF-26'],
      ['receipt_pair', '(return_receipt_id IS NULL) = (return_receipt_item_seq IS NULL)'],
      ['judged', "judgment_type = 'JUDGMENT_TYPE.PENDING' OR (judged_at IS NOT NULL AND judged_by_id IS NOT NULL)", 'RF-32'],
      ['refunded', 'refundable_amount >= 0 AND refunded_amount >= 0 AND refunded_amount <= refundable_amount', 'RF-36 두 번 환불 방지'],
      ['quoted', 'quoted_item_refund_amount >= 0 AND quoted_item_refund_amount <= refundable_amount', 'RF-43'],
      ['deadline_eod', "request_deadline_at IS NULL OR DATE_FORMAT(request_deadline_at, '%H:%i:%s') = '23:59:59'"],
    ],
    fks: [
      ['claim_id, order_id', 'claim', 'claim_id, order_id', 'claim'],
      ['order_id, order_item_seq', 'order_item', 'order_id, order_item_seq', 'order_item'],
      ['request_reason_id', 'claim_reason', 'claim_reason_id', 'request_reason'],
      ['confirmed_reason_id', 'claim_reason', 'claim_reason_id', 'confirmed_reason'],
      ['exchange_sku_id', 'sku', 'sku_id', 'exchange_sku'],
      ['exchange_reservation_id', 'stock_reservation', 'stock_reservation_id', 'exchange_reservation'],
      ['return_shipment_id, order_id', 'return_shipment', 'return_shipment_id, order_id', 'return_shipment'],
      ['return_receipt_id, return_receipt_item_seq', 'return_receipt_item', 'return_receipt_id, return_receipt_item_seq', 'return_receipt_item'],
      ['judged_by_id', 'admin', 'admin_id', 'judged_by'],
    ],
  },
  claim_status_history: {
    cols: { history_target_type: C('CLAIM_HISTORY_TARGET_TYPE', { nn: true }), changed_by_type: C('CLAIM_ACTOR_TYPE', { nn: true }), before_status: 'VARCHAR(71) NULL', after_status: 'VARCHAR(71) NOT NULL', change_reason: 'VARCHAR(500) NULL' },
    checks: [
      ['item_seq', "history_target_type = 'CLAIM_HISTORY_TARGET_TYPE.CLAIM' OR claim_item_seq IS NOT NULL", 'RF-44'],
      ['judgment', "history_target_type <> 'CLAIM_HISTORY_TARGET_TYPE.JUDGMENT_CHANGE' OR (before_reason_id IS NOT NULL AND after_reason_id IS NOT NULL AND change_reason IS NOT NULL)", 'RF-35, RF-44'],
    ],
    fks: [
      ['claim_id', 'claim', 'claim_id', 'claim'],
      ['claim_id, claim_item_seq', 'claim_item', 'claim_id, claim_item_seq', 'claim_item'],
      ['before_reason_id', 'claim_reason', 'claim_reason_id', 'before_reason'],
      ['after_reason_id', 'claim_reason', 'claim_reason_id', 'after_reason'],
    ],
  },
  claim_attachment: {
    cols: { attachment_type: C('ATTACHMENT_TYPE', { nn: true }), uploaded_by_type: C('ACTOR_TYPE', { nn: true, only: ['CUSTOMER', 'ADMIN'] }), file_url: 'VARCHAR(1000) NOT NULL', original_file_name: 'VARCHAR(255) NULL' },
    checks: [['inspection_admin', "attachment_type <> 'ATTACHMENT_TYPE.INSPECTION' OR uploaded_by_type = 'ACTOR_TYPE.ADMIN'"]],
    fks: [['claim_id', 'claim', 'claim_id', 'claim'], ['claim_id, claim_item_seq', 'claim_item', 'claim_id, claim_item_seq', 'claim_item']],
  },
  refund: {
    auto: 'refund_id',
    cols: {
      refund_type: C(RT, { nn: true }), bank_code: C('BANK', { nn: false }), holder_check_result_type: C('HOLDER_CHECK_RESULT_TYPE', { nn: false }), status: C('REFUND_STATUS', { def: 'CALCULATING' }),
      refund_no: 'VARCHAR(30)', refund_total_amount: 'BIGINT NOT NULL DEFAULT 0', account_request_count: 'INT NOT NULL DEFAULT 0', delay_days: 'INT NOT NULL DEFAULT 0',
      account_no_masked: 'VARCHAR(30) NULL', transfer_reference_no: 'VARCHAR(50) NULL',
    },
    nn: ['order_id', 'status_changed_at'],
    uk: [{ cols: ['refund_no'] }, { cols: ['refund_id', 'order_id'], note: 'RF-63 복합 FK 대상' }],
    idx: ['order_id', 'status, refund_due_date', 'account_delete_due_date'],
    checks: [
      ['total', 'refund_total_amount >= 0'],
      ['original', `(refund_type = '${RT}.CLAIM_REFUND') = (original_refund_id IS NULL)`, 'RF-65, RF-120'],
      ['delay_days', 'delay_days >= 0', 'RF-67'],
      ['account_all', '(bank_code IS NULL AND account_no_encrypted IS NULL AND account_holder_encrypted IS NULL AND account_no_masked IS NULL) OR (bank_code IS NOT NULL AND account_no_masked IS NOT NULL)', 'RF-69 (암호문은 30일 뒤 지움)'],
      ['account_time', 'account_requested_at IS NULL OR account_received_at IS NULL OR account_requested_at <= account_received_at', 'RF-71'],
      ['request_count', 'account_request_count BETWEEN 0 AND 3', 'RF-73'],
      ['completed', "status <> 'REFUND_STATUS.COMPLETED' OR completed_at IS NOT NULL", 'RF-75'],
      ['transfer', '(transferred_at IS NULL) OR (transfer_executed_by_id IS NOT NULL AND transfer_approved_by_id IS NOT NULL AND transfer_reference_no IS NOT NULL)', 'RF-115 송금 4칸'],
      ['transfer_people', 'transfer_executed_by_id IS NULL OR transfer_approved_by_id IS NULL OR transfer_executed_by_id <> transfer_approved_by_id', 'RF-115 실행자 ≠ 승인자'],
      ['holder_match', "transferred_at IS NULL OR holder_check_result_type = 'HOLDER_CHECK_RESULT_TYPE.MATCHED'", 'T23 예금주 일치해야 송금'],
    ],
    fks: [
      ['order_id', 'orders', 'order_id', 'orders'],
      ['original_refund_id, order_id', 'refund', 'refund_id, order_id', 'original'],
      ['transfer_executed_by_id', 'admin', 'admin_id', 'executed_by'],
      ['transfer_approved_by_id', 'admin', 'admin_id', 'approved_by'],
    ],
  },
  refund_item: {
    cols: {
      refund_item_type: C(RIT, { nn: true }), item_amount: 'BIGINT NOT NULL', item_description: 'VARCHAR(300) NULL', corrected_item_seq: 'INT UNSIGNED NULL',
      first_leg_key: `BIGINT UNSIGNED GENERATED ALWAYS AS (CASE WHEN refund_item_type = '${RIT}.FIRST_LEG_DEDUCT' THEN order_id END) STORED`,
    },
    nn: ['order_id'],
    uk: [
      { cols: ['first_leg_key'], note: 'RF-83 처음 편도는 주문당 1번' },
      { cols: `((CASE WHEN refund_item_type = '${RIT}.RETURN_FEE_DEDUCT' THEN deduction_return_shipment_id END))`, note: 'RF-83 반품 편도는 회수 상자당 1번' },
    ],
    ukNull: ['first_leg_key'],
    idx: ['claim_id, claim_item_seq'],
    checks: [
      ['sign', `item_amount <> 0 AND (refund_item_type NOT IN (${I(PLUS)}) OR item_amount > 0) AND (refund_item_type NOT IN (${I(MINUS)}) OR item_amount < 0)`, 'RF-77'],
      ['links', `(refund_item_type NOT IN (${I(['RETURN_FEE_DEDUCT', 'BOUNCE_FEE_DEDUCT'])}) OR deduction_return_shipment_id IS NOT NULL) AND (refund_item_type NOT IN (${I(['COUPON_DEDUCT', 'COUPON_DEDUCT_RETURN'])}) OR coupon_use_seq IS NOT NULL) AND (refund_item_type <> '${RIT}.POINT_SHORTFALL_DEDUCT' OR point_earning_id IS NOT NULL) AND (refund_item_type <> '${RIT}.PRODUCT' OR claim_id IS NOT NULL)`, 'RF-78'],
      ['claim_pair', '(claim_id IS NULL) = (claim_item_seq IS NULL)'],
      ['adjust', `refund_item_type <> '${RIT}.ADMIN_ADJUST' OR (adjustment_approved_by_id IS NOT NULL AND item_description IS NOT NULL AND (item_amount > 0 OR corrected_item_seq IS NOT NULL))`],
      ['not_self', NOT_SELF('adjustment_approved_by_id'), 'RF-79'],
    ],
    fks: [
      ['refund_id, order_id', 'refund', 'refund_id, order_id', 'refund'],
      ['claim_id, claim_item_seq, order_id', 'claim_item', 'claim_id, claim_item_seq, order_id', 'claim_item'],
      ['order_id, coupon_use_seq', 'order_coupon_use', 'order_id, coupon_use_seq', 'coupon_use'],
      ['point_earning_id', 'point_earning', 'point_earning_id', 'point_earning'],
      ['deduction_return_shipment_id, order_id', 'return_shipment', 'return_shipment_id, order_id', 'return_shipment'],
      ['adjustment_approved_by_id', 'admin', 'admin_id', 'approved_by'],
    ],
  },
};
module.exports = { groups, specs };
