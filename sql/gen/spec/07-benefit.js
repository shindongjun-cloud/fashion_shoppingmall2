// 혜택 도메인 10개 (docs/design/reduced/07-benefit.md, BN 조건, 원본 유지 조건은 docs/design/07-benefit/03-integrity.md)
const { C, G } = require('./h');
const CP = 'COUPON_PURPOSE_TYPE', CK = 'COUPON_KIND_TYPE', CD = 'COUPON_DISCOUNT_TYPE', ET = 'POINT_EARN_TYPE', TX = 'POINT_TX_TYPE';
const SINGLE_PURPOSE = `('${CP}.SIGNUP','${CP}.BIRTHDAY','${CP}.REGULAR')`;
const ROUND_PURPOSE = `('${CP}.SIGNUP','${CP}.BIRTHDAY','${CP}.REGULAR')`;
const NOT_SELF = (col) => `${col} IS NULL OR created_by <> CONCAT('ADMIN:', ${col})`;
const END_OF_DAY = (col) => `${col} IS NULL OR DATE_FORMAT(${col}, '%H:%i:%s') = '23:59:59'`;

const groups = {
  PROMOTION_TARGET_CUSTOMER_TYPE: G('행사 대상 고객 구분', 'BENEFIT', 'ALL:전체, MEMBER:회원만'),
  DISCOUNT_TYPE: G('할인 방식 구분', 'BENEFIT', 'RATE:정률, AMOUNT:정액'),
  PROMOTION_STATUS: G('할인 행사 상태', 'BENEFIT', 'DRAFT:작성 중, PENDING_APPROVAL:승인 대기, CONFIRMED:확정, EARLY_ENDED:조기 종료, CANCELED:취소', { desc: '진행 중은 확정 + 기간 안으로 계산' }),
  PROMOTION_END_REASON_TYPE: G('조기 종료 사유 구분', 'BENEFIT', 'MISTAKE:오입력, QUALITY:품질 문제, ETC:기타'),
  ADD_SOURCE_TYPE: G('대상 추가 근거 구분', 'BENEFIT', 'MANUAL:관리자 직접, BULK_CONDITION:조건 일괄 추가'),
  PROMOTION_PRODUCT_STATUS: G('행사 대상 상품 상태', 'BENEFIT', 'APPLIED:적용, EXCLUDED:제외'),
  COUPON_PURPOSE_TYPE: G('쿠폰 용도 구분', 'BENEFIT', 'SIGNUP:가입, BIRTHDAY:생일, REGULAR:회원 정기, COMPENSATION:보상, PROMOTION:행사'),
  COUPON_KIND_TYPE: G('쿠폰 종류 구분', 'BENEFIT', 'ORDER:주문 쿠폰, SHIPPING:배송비 쿠폰'),
  COUPON_DISCOUNT_TYPE: G('쿠폰 할인 방식 구분', 'BENEFIT', 'RATE:정률, AMOUNT:정액, FREE_SHIPPING:배송비 전액'),
  COUPON_SCOPE_TYPE: G('쿠폰 대상 범위 구분', 'BENEFIT', 'ALL:전체, TARGETED:지정 대상'),
  COUPON_TARGET_TYPE: G('쿠폰 지정 대상 구분', 'BENEFIT', 'CATEGORY:카테고리, PRODUCT:상품, SEASON:시즌'),
  VALIDITY_TYPE: G('유효기간 방식 구분', 'BENEFIT', 'DAYS_FROM_ISSUE:발급일 기준, FIXED_PERIOD:고정 기간'),
  ISSUE_LIMIT_TYPE: G('1인 발급 한도 구분', 'BENEFIT', 'ONCE:평생 1회, YEARLY:연 1회, MONTHLY:월 1회, UNLIMITED:제한 없음'),
  COUPON_POLICY_STATUS: G('쿠폰 정책 상태', 'BENEFIT', 'DRAFT:작성 중, ISSUING:발급 중, PAUSED:발급 중지, ENDED:종료'),
  INCLUDE_TYPE: G('포함·제외 구분', 'BENEFIT', 'INCLUDE:포함, EXCLUDE:제외'),
  ISSUE_CHANNEL_TYPE: G('발급 경로 구분', 'BENEFIT', 'AUTO:자동, DOWNLOAD:다운로드, ADMIN:관리자 지급'),
  COUPON_ISSUE_STATUS: G('쿠폰 발급 상태', 'BENEFIT', 'AVAILABLE:사용 가능, RESERVED:사용 예정, USED:사용 완료, EXPIRED:만료, VOIDED_WITHDRAW:소멸(탈퇴), REVOKED:회수(관리자)'),
  COUPON_USE_STATUS: G('주문 쿠폰 사용 상태', 'BENEFIT', 'RESERVED:사용 예정, USED:사용 완료, RESTORED:복원'),
  COUPON_RESTORE_REASON_TYPE: G('쿠폰 복원 사유 구분', 'BENEFIT', 'PAYMENT_FAILED:결제 실패·만료, CUSTOMER_FULL_CANCEL:고객 전체 취소·반품, SELLER_FAULT:판매자 사유, PARTIAL_RETURN_UNMET:부분 반품 조건 미달'),
  POINT_BALANCE_STATUS: G('포인트 잔고 상태', 'BENEFIT', 'ACTIVE:사용, WITHDRAWN:탈퇴 소멸'),
  POINT_EARN_TYPE: G('포인트 적립 구분', 'BENEFIT', 'PURCHASE:구매, REVIEW:리뷰, EVENT:이벤트, COMPENSATION:보상, ADMIN:관리자, USAGE_RESTORE:사용 환원'),
  POINT_EARNING_STATUS: G('포인트 적립 건 상태', 'BENEFIT', 'PENDING:적립 예정, CONFIRMED:적립 확정, CANCELED:적립 취소, CLAWED_BACK:회수, USED_UP:사용 완료, EXPIRED:만료, VOIDED_WITHDRAW:탈퇴 소멸'),
  CLAWBACK_SHORTFALL_TYPE: G('회수 부족 처리 구분', 'BENEFIT', 'REFUND_DEDUCT:환불 차감, WAIVED:면제'),
  POINT_TX_TYPE: G('포인트 거래 구분', 'BENEFIT', 'EARN_CONFIRM:적립 확정, USE:사용, USE_RESTORE:사용 환원, CLAWBACK:적립 회수, EXPIRE:소멸, WITHDRAW_VOID:탈퇴 소멸, ADMIN_DEDUCT:관리자 차감'),
};

const specs = {
  promotion: {
    auto: 'promotion_id',
    cols: {
      target_customer_type: C('PROMOTION_TARGET_CUSTOMER_TYPE', { nn: true }), discount_type: C('DISCOUNT_TYPE', { nn: true }), status: C('PROMOTION_STATUS', { def: 'DRAFT' }),
      end_reason_type: C('PROMOTION_END_REASON_TYPE', { nn: false }),
      promotion_code: 'VARCHAR(30)', promotion_name: 'VARCHAR(100) NOT NULL', discount_value: 'INT NOT NULL', display_text: 'VARCHAR(200) NULL', end_reason: 'VARCHAR(300) NULL',
    },
    nn: ['start_at', 'end_at'],
    uk: [{ cols: ['promotion_code'] }],
    idx: ['status, start_at, end_at'],
    checks: [
      ['value', "(discount_type = 'DISCOUNT_TYPE.RATE' AND discount_value BETWEEN 1 AND 90) OR (discount_type = 'DISCOUNT_TYPE.AMOUNT' AND discount_value >= 10 AND MOD(discount_value, 10) = 0)", 'BN-06'],
      ['period', 'end_at > start_at'],
      ['approve', "discount_type <> 'DISCOUNT_TYPE.RATE' OR discount_value <= 50 OR status IN ('PROMOTION_STATUS.DRAFT','PROMOTION_STATUS.PENDING_APPROVAL','PROMOTION_STATUS.CANCELED') OR (approved_by_id IS NOT NULL AND approved_at IS NOT NULL)", 'BN-08 (50% = V-52 설정값)'],
      ['not_self', NOT_SELF('approved_by_id'), 'BN-08 승인자 ≠ 생성자'],
      ['early_end', "(status = 'PROMOTION_STATUS.EARLY_ENDED') = (end_reason_type IS NOT NULL AND end_reason IS NOT NULL)"],
    ],
    fks: [['approved_by_id', 'admin', 'admin_id', 'approved_by']],
  },
  promotion_product: {
    cols: { add_source_type: C('ADD_SOURCE_TYPE', { nn: true }), status: C('PROMOTION_PRODUCT_STATUS', { def: 'APPLIED' }) },
    idx: ['product_id, status'],
    checks: [['excluded', "(status = 'PROMOTION_PRODUCT_STATUS.EXCLUDED') = (excluded_at IS NOT NULL)", 'BN-15']],
    fks: [['promotion_id', 'promotion', 'promotion_id', 'promotion'], ['product_id', 'product', 'product_id', 'product']],
  },
  coupon_policy: {
    auto: 'coupon_policy_id',
    cols: {
      coupon_purpose_type: C(CP, { nn: true }), coupon_kind_type: C(CK, { nn: true }), discount_type: C(CD, { nn: true }), target_scope_type: C('COUPON_SCOPE_TYPE', { nn: true }),
      validity_type: C('VALIDITY_TYPE', { nn: true }), issue_limit_type: C('ISSUE_LIMIT_TYPE', { nn: true }), status: C('COUPON_POLICY_STATUS', { def: 'DRAFT' }),
      // V31: 보상은 종류(주문·배송비)마다 1개 → '용도:종류'
      live_issue_purpose_key: `VARCHAR(150) GENERATED ALWAYS AS (CASE WHEN status = 'COUPON_POLICY_STATUS.ISSUING' AND coupon_purpose_type IN ${SINGLE_PURPOSE} THEN coupon_purpose_type WHEN status = 'COUPON_POLICY_STATUS.ISSUING' AND coupon_purpose_type = '${CP}.COMPENSATION' THEN CONCAT(coupon_purpose_type, ':', coupon_kind_type) END) STORED`,
      coupon_policy_code: 'VARCHAR(30)', coupon_name: 'VARCHAR(100) NOT NULL', discount_value: 'INT NULL', max_discount_amount: 'BIGINT NULL', min_order_amount: 'BIGINT NOT NULL DEFAULT 0',
      is_sale_item_allowed: 'TINYINT(1) NOT NULL DEFAULT 0', is_first_purchase_only: 'TINYINT(1) NOT NULL DEFAULT 0', valid_days: 'INT NULL', display_text: 'VARCHAR(300) NULL',
    },
    uk: [{ cols: ['coupon_policy_code'] }, { cols: ['live_issue_purpose_key'], note: 'BN-26 용도마다(보상은 종류마다) 발급 중 정책 1개' }, { cols: ['coupon_policy_id', 'coupon_purpose_type'], note: '발급 복합 FK 대상' }],
    ukNull: ['live_issue_purpose_key'],
    checks: [
      ['kind_discount', `(coupon_kind_type = '${CK}.SHIPPING' AND discount_type IN ('${CD}.AMOUNT','${CD}.FREE_SHIPPING')) OR (coupon_kind_type = '${CK}.ORDER' AND discount_type IN ('${CD}.RATE','${CD}.AMOUNT'))`, 'BN-18'],
      ['value', `(discount_type = '${CD}.RATE' AND discount_value BETWEEN 1 AND 90 AND max_discount_amount > 0) OR (discount_type = '${CD}.AMOUNT' AND discount_value >= 10 AND MOD(discount_value, 10) = 0) OR (discount_type = '${CD}.FREE_SHIPPING' AND discount_value IS NULL)`, 'BN-19'],
      ['validity', "(validity_type = 'VALIDITY_TYPE.DAYS_FROM_ISSUE' AND valid_days >= 1 AND valid_from IS NULL AND valid_to IS NULL) OR (validity_type = 'VALIDITY_TYPE.FIXED_PERIOD' AND valid_days IS NULL AND valid_from IS NOT NULL AND valid_to > valid_from)", 'BN-20'],
      ['issue_period', 'issue_start_at IS NULL OR issue_end_at IS NULL OR issue_end_at > issue_start_at', 'BN-21'],
      ['limit_purpose', `(coupon_purpose_type <> '${CP}.SIGNUP' OR issue_limit_type = 'ISSUE_LIMIT_TYPE.ONCE') AND (coupon_purpose_type <> '${CP}.BIRTHDAY' OR issue_limit_type = 'ISSUE_LIMIT_TYPE.YEARLY') AND (coupon_purpose_type <> '${CP}.REGULAR' OR issue_limit_type = 'ISSUE_LIMIT_TYPE.MONTHLY') AND (coupon_purpose_type <> '${CP}.COMPENSATION' OR issue_limit_type = 'ISSUE_LIMIT_TYPE.UNLIMITED')`, 'BN-22'],
      ['promotion', `(coupon_purpose_type = '${CP}.PROMOTION') = (promotion_id IS NOT NULL)`, 'BN-24'],
      ['first_purchase', `is_first_purchase_only = 0 OR coupon_kind_type = '${CK}.ORDER'`, 'BN-29'],
      ['min_amount', 'min_order_amount >= 0'],
    ],
    fks: [['promotion_id', 'promotion', 'promotion_id', 'promotion']],
  },
  coupon_policy_target: {
    cols: {
      include_type: C('INCLUDE_TYPE', { nn: true }), target_scope_type: C('COUPON_TARGET_TYPE', { nn: true }), season_term: C('SEASON_TERM', { nn: false }),
      is_include_children: 'TINYINT(1) NOT NULL DEFAULT 0', season_year: 'SMALLINT NULL',
      target_key: "VARCHAR(200) GENERATED ALWAYS AS (CONCAT_WS(':', include_type, target_scope_type, IFNULL(category_id, ''), IFNULL(product_id, ''), IFNULL(season_year, ''), IFNULL(season_term, ''))) STORED",
    },
    uk: [{ cols: ['coupon_policy_id', 'target_key'], note: 'BN-31 같은 대상 중복 금지' }],
    ukNull: ['target_key'],
    checks: [
      ['scope_fields', "(target_scope_type = 'COUPON_TARGET_TYPE.CATEGORY' AND category_id IS NOT NULL AND product_id IS NULL AND season_year IS NULL AND season_term IS NULL) OR (target_scope_type = 'COUPON_TARGET_TYPE.PRODUCT' AND product_id IS NOT NULL AND category_id IS NULL AND season_year IS NULL AND season_term IS NULL) OR (target_scope_type = 'COUPON_TARGET_TYPE.SEASON' AND season_year IS NOT NULL AND season_term IS NOT NULL AND category_id IS NULL AND product_id IS NULL)", 'BN-30'],
      ['children', "is_include_children = 0 OR target_scope_type = 'COUPON_TARGET_TYPE.CATEGORY'"],
    ],
    fks: [['coupon_policy_id', 'coupon_policy', 'coupon_policy_id', 'policy'], ['category_id', 'category', 'category_id', 'category'], ['product_id', 'product', 'product_id', 'product']],
  },
  coupon_issue: {
    auto: 'coupon_issue_id',
    cols: {
      coupon_purpose_type: C(CP, { nn: true }), issue_channel_type: C('ISSUE_CHANNEL_TYPE', { nn: true }), status: C('COUPON_ISSUE_STATUS', { def: 'AVAILABLE' }),
      issue_round: 'VARCHAR(50)', issue_reason: 'VARCHAR(300) NULL', expiry_change_reason: 'VARCHAR(300) NULL', void_reason: 'VARCHAR(300) NULL',
      purpose_round_key: `VARCHAR(200) GENERATED ALWAYS AS (CASE WHEN coupon_purpose_type IN ${ROUND_PURPOSE} THEN CONCAT(member_id, ':', coupon_purpose_type, ':', issue_round) END) STORED`,
    },
    nn: ['valid_from', 'expires_at', 'original_expires_at', 'status_changed_at'],
    uk: [{ cols: ['coupon_policy_id', 'member_id', 'issue_round'], note: 'BN-37' }, { cols: ['purpose_round_key'], note: 'BN-38' }],
    ukNull: ['purpose_round_key'],
    idx: ['member_id, status, expires_at'],
    checks: [
      ['admin_reason', "issue_channel_type <> 'ISSUE_CHANNEL_TYPE.ADMIN' OR issue_reason IS NOT NULL", 'BN-42'],
      ['not_self', NOT_SELF('approved_by_id'), 'BN-42'],
      ['expiry', 'expires_at > valid_from AND original_expires_at <= expires_at AND (expires_at = original_expires_at OR expiry_change_reason IS NOT NULL)', 'BN-43'],
      ['void', "status NOT IN ('COUPON_ISSUE_STATUS.VOIDED_WITHDRAW','COUPON_ISSUE_STATUS.REVOKED') OR void_reason IS NOT NULL", 'BN-46'],
    ],
    fks: [['coupon_policy_id, coupon_purpose_type', 'coupon_policy', 'coupon_policy_id, coupon_purpose_type', 'policy'], ['member_id', 'member', 'member_id', 'member'], ['approved_by_id', 'admin', 'admin_id', 'approved_by']],
  },
  order_coupon_use: {
    cols: {
      coupon_kind_type: C(CK, { nn: true }), status: C('COUPON_USE_STATUS', { def: 'RESERVED' }), restore_reason_type: C('COUPON_RESTORE_REASON_TYPE', { nn: false }),
      eligible_amount: 'BIGINT NOT NULL', discount_amount: 'BIGINT NOT NULL', clawback_amount: 'BIGINT NOT NULL DEFAULT 0', clawback_returned_amount: 'BIGINT NOT NULL DEFAULT 0',
    },
    nn: ['coupon_issue_id'],
    uk: [
      { cols: "((CASE WHEN status IN ('COUPON_USE_STATUS.RESERVED','COUPON_USE_STATUS.USED') THEN coupon_issue_id END))", note: 'BN-49 살아 있는 사용은 쿠폰마다 1개' },
      { cols: ["(CASE WHEN status IN ('COUPON_USE_STATUS.RESERVED','COUPON_USE_STATUS.USED') THEN order_id END)", "(CASE WHEN status IN ('COUPON_USE_STATUS.RESERVED','COUPON_USE_STATUS.USED') THEN coupon_kind_type END)"], note: 'BN-50 주문마다 종류별 1장' },
    ],
    ukOk: ['coupon_issue_id', 'coupon_kind_type'],
    idx: ['coupon_issue_id'],
    checks: [
      ['amount', 'eligible_amount >= 0 AND discount_amount > 0 AND discount_amount <= eligible_amount', 'BN-53'],
      ['restored', "(status = 'COUPON_USE_STATUS.RESTORED') = (restored_at IS NOT NULL AND restore_reason_type IS NOT NULL)", 'BN-58'],
      ['clawback', 'clawback_returned_amount >= 0 AND clawback_returned_amount <= clawback_amount AND clawback_amount <= discount_amount', 'BN-59'],
    ],
    fks: [['order_id', 'orders', 'order_id', 'orders'], ['coupon_issue_id', 'coupon_issue', 'coupon_issue_id', 'coupon_issue']],
  },
  member_point_balance: {
    cols: { status: C('POINT_BALANCE_STATUS', { def: 'ACTIVE' }), balance_point: 'BIGINT NOT NULL DEFAULT 0', reserved_point: 'BIGINT NOT NULL DEFAULT 0', pending_point: 'BIGINT NOT NULL DEFAULT 0' },
    checks: [
      ['balance', 'balance_point >= 0 AND reserved_point >= 0 AND reserved_point <= balance_point AND pending_point >= 0', 'BN-64 같은 포인트 두 주문 동시 사용 차단'],
      ['withdrawn', "status <> 'POINT_BALANCE_STATUS.WITHDRAWN' OR (balance_point = 0 AND reserved_point = 0 AND pending_point = 0)", 'BN-68'],
    ],
    fks: [['member_id', 'member', 'member_id', 'member'], ['last_ledger_id', 'point_ledger', 'point_ledger_id', 'last_ledger']],
  },
  point_earning: {
    auto: 'point_earning_id',
    cols: {
      earn_type: C(ET, { nn: true }), status: C('POINT_EARNING_STATUS', { def: 'PENDING' }), clawback_shortfall_type: C('CLAWBACK_SHORTFALL_TYPE', { nn: false }),
      earn_amount: 'BIGINT NOT NULL', remaining_amount: 'BIGINT NOT NULL DEFAULT 0', base_amount: 'BIGINT NULL', applied_rate: 'DECIMAL(5,2) NULL',
      earn_reason: 'VARCHAR(300) NULL', clawback_shortfall_amount: 'BIGINT NOT NULL DEFAULT 0',
    },
    nn: ['member_id'],
    uk: [{ cols: ['order_id', 'order_item_seq', 'earn_type'], note: 'BN-70 줄마다 구매·리뷰 적립 각 1건' }, { cols: ['review_id'], note: 'BN-110' }],
    ukNull: ['order_id', 'order_item_seq', 'review_id'],
    idx: ['member_id, status, expires_at'],
    checks: [
      ['amount', 'earn_amount >= 1 AND remaining_amount >= 0 AND remaining_amount <= earn_amount', 'BN-69'],
      ['purchase', `earn_type <> '${ET}.PURCHASE' OR (order_id IS NOT NULL AND base_amount IS NOT NULL AND applied_rate IS NOT NULL AND earn_amount = FLOOR(base_amount * applied_rate / 100))`, 'BN-70, BN-72'],
      ['review', `(earn_type = '${ET}.REVIEW' AND review_id IS NOT NULL AND order_id IS NOT NULL AND base_amount IS NULL AND applied_rate IS NULL) OR (earn_type <> '${ET}.REVIEW' AND review_id IS NULL)`, 'BN-110'],
      ['order_pair', '(order_id IS NULL) = (order_item_seq IS NULL)'],
      ['restore', `(earn_type = '${ET}.USAGE_RESTORE') = (source_ledger_id IS NOT NULL)`, 'BN-73'],
      ['reason', `earn_type NOT IN ('${ET}.ADMIN','${ET}.EVENT','${ET}.COMPENSATION') OR earn_reason IS NOT NULL`, 'BN-74'],
      ['not_self', NOT_SELF('approved_by_id'), 'BN-74'],
      ['confirmed', "status IN ('POINT_EARNING_STATUS.PENDING','POINT_EARNING_STATUS.CANCELED') OR (confirmed_at IS NOT NULL AND expires_at IS NOT NULL)", 'BN-75'],
      ['expires_eod', END_OF_DAY('expires_at'), 'BN-75 그날 23:59:59'],
      ['shortfall', 'clawback_shortfall_amount >= 0 AND (clawback_shortfall_amount = 0 OR clawback_shortfall_type IS NOT NULL)', 'BN-77'],
    ],
    fks: [
      ['member_id', 'member', 'member_id', 'member'],
      ['order_id, order_item_seq', 'order_item', 'order_id, order_item_seq', 'order_item'],
      ['review_id', 'review', 'review_id', 'review'],
      ['source_ledger_id', 'point_ledger', 'point_ledger_id', 'source_ledger'],
      ['approved_by_id', 'admin', 'admin_id', 'approved_by'],
    ],
  },
  point_ledger: {
    auto: 'point_ledger_id',
    cols: { tx_type: C(TX, { nn: true }), change_point: 'BIGINT NOT NULL', balance_after: 'BIGINT NOT NULL DEFAULT 0', tx_reason: 'VARCHAR(300) NULL' },
    nn: ['member_id'],
    uk: [{ cols: ['point_ledger_id', 'member_id'], note: '원래 원장 복합 FK 대상' }],
    idx: ['member_id, point_ledger_id', 'order_id'],
    checks: [
      ['sign', `(tx_type IN ('${TX}.EARN_CONFIRM','${TX}.USE_RESTORE') AND change_point > 0) OR (tx_type NOT IN ('${TX}.EARN_CONFIRM','${TX}.USE_RESTORE') AND change_point < 0)`, 'BN-79'],
      ['order', `tx_type NOT IN ('${TX}.USE','${TX}.USE_RESTORE','${TX}.CLAWBACK') OR order_id IS NOT NULL`],
      ['earning', `(tx_type NOT IN ('${TX}.EARN_CONFIRM','${TX}.CLAWBACK','${TX}.EXPIRE','${TX}.USE_RESTORE') OR point_earning_id IS NOT NULL) AND (tx_type <> '${TX}.USE' OR point_earning_id IS NULL)`, 'BN-80'],
      ['restore', `tx_type <> '${TX}.USE_RESTORE' OR original_ledger_id IS NOT NULL`, 'BN-80'],
      ['admin_reason', `tx_type <> '${TX}.ADMIN_DEDUCT' OR tx_reason IS NOT NULL`],
    ],
    fks: [
      ['member_id', 'member', 'member_id', 'member'],
      ['order_id', 'orders', 'order_id', 'orders'],
      ['point_earning_id', 'point_earning', 'point_earning_id', 'earning'],
      ['original_ledger_id, member_id', 'point_ledger', 'point_ledger_id, member_id', 'original'],
    ],
  },
  point_usage_allocation: {
    cols: { allocated_amount: 'BIGINT NOT NULL', restored_amount: 'BIGINT NOT NULL DEFAULT 0' },
    checks: [['amount', 'allocated_amount > 0 AND restored_amount >= 0 AND restored_amount <= allocated_amount', 'BN-87']],
    fks: [['point_ledger_id', 'point_ledger', 'point_ledger_id', 'ledger'], ['point_earning_id', 'point_earning', 'point_earning_id', 'earning']],
  },
};
module.exports = { groups, specs };
