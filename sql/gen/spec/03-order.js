// 주문 도메인 10개 (docs/design/reduced/03-order.md, O 조건, 원본 유지 조건은 docs/design/03-order/03-integrity.md)
const { C, G } = require('./h');
const OS = 'ORDER_STATUS', IS = 'ORDER_ITEM_STATUS';
const ACT3 = { nn: true, only: ['CUSTOMER', 'ADMIN', 'SYSTEM'] };

const groups = {
  CART_SOURCE_TYPE: G('장바구니 담은 경로 구분', 'ORDER', 'CUSTOMER:고객, AGENT:에이전트, DIRECT:바로 구매'),
  ORDER_STATUS: G('주문 상태', 'ORDER', 'PENDING:결제 대기, PAID:결제 완료, CANCELED:결제 전 취소, EXPIRED:결제 만료', { desc: '주문의 돈 상태(물건 상태는 주문 상품 상태)' }),
  ORDER_ITEM_STATUS: G('주문 상품 상태', 'ORDER', 'AWAITING_PAYMENT:결제 대기, PAID:결제 완료, PREPARING:상품 준비 중, SHIPPED:출고 완료, DELIVERED:배송 완료, CONFIRMED:구매 확정, CANCELED:취소, RETURNED:반품 완료, EXCHANGED:교환 완료', { desc: '물건 상태만' }),
  ORDER_PRIVACY_STATUS: G('주문 개인정보 상태', 'ORDER', 'KEPT:보관, SEPARATED:분리 보관, DESTROYED:파기'),
  SURCHARGE_ZONE_TYPE: G('지역 추가 배송비 구분', 'ORDER', 'NONE:없음, JEJU:제주, REMOTE:도서산간'),
  ADDRESS_CHANGE_REQUEST_TYPE: G('배송지 변경 요청 경로 구분', 'ORDER', 'ORDER_INPUT:주문 입력, CUSTOMER:고객 직접, CS_REQUEST:고객센터 요청, COURIER_REQUEST:택배사 정정 요청, ADMIN:관리자 판단'),
  ORDER_STATUS_REASON_TYPE: G('주문 상태 변경 사유 구분', 'ORDER', 'CREATED:주문 생성, PAYMENT_APPROVED:결제 승인, CUSTOMER_ABANDONED:고객 포기, REPLACED:새 주문으로 대체, PAYMENT_FAILED:결제 실패, PAYMENT_EXPIRED:결제 만료, ADMIN_CANCELED:관리자 취소, REVIVED:만료 후 결제 확인(되살림)'),
  // V20: 출고 취소(상품 준비 중 → 결제 완료)를 출고 준비 다음(순서 35)에 끼워 넣어요
  ORDER_ITEM_STATUS_REASON_TYPE: (g => (g.values.splice(3, 0, ['SHIPMENT_CANCEL', '출고 취소', { desc: '출고 지시를 취소해 상품 준비 중 → 결제 완료로 되돌림. 사유 상세 필수', order: 35 }]), g))(
    G('주문 상품 상태 변경 사유 구분', 'ORDER', 'CREATED:주문 생성, PAID:결제 완료, PREPARE:출고 준비, SHIPPED:출고, DELIVERED:배송 완료, CUSTOMER_CONFIRM:고객 확정, AUTO_CONFIRM:자동 확정, UNPAID_CANCEL:결제 전 취소, SOLD_OUT_CANCEL:품절 취소, SELLER_ERROR_CANCEL:판매자 오류 취소, CLAIM_CANCEL:클레임 취소, RETURN_DONE:반품 완료, EXCHANGE_DONE:교환 완료, LOST_REFUND:분실 환불, BOUNCE_REFUND:반송 환불')),
  MEMO_TYPE: G('메모 구분', 'ORDER', 'INQUIRY:고객 문의, DELIVERY_ISSUE:배송 문제, CLAIM_REFUND:클레임·환불, COMPLAINT:불만·분쟁, FRAUD_SUSPECT:부정 주문 의심, SHIP_HOLD:출고 보류, SOLD_OUT_AFTER_SALE:판매 후 품절, ETC:기타'),
  INQUIRY_CHANNEL_TYPE: G('문의 채널 구분', 'ORDER', 'PHONE:전화, QNA:1:1 문의, EMAIL:이메일, CHAT:채팅, NONE:해당 없음'),
  MEMO_STATUS: G('메모 처리 상태', 'ORDER', 'NEEDED:처리 필요, DONE:처리 완료, NA:해당 없음'),
  VERSION_STATUS: G('버전 상태', 'COMMON', 'DRAFT:작성 중, ACTIVE:사용', { desc: '버전 행. 사용 뒤에는 고치지 않고 새 버전' }),
  HOLIDAY_TYPE: G('휴일 구분', 'ORDER', 'NONE:해당 없음, WEEKEND:주말, PUBLIC:공휴일, SUBSTITUTE:대체공휴일, TEMPORARY:임시공휴일, COMPANY:회사 휴무, COURIER:택배 휴무'),
  CALENDAR_STATUS: G('달력 상태', 'ORDER', 'PLANNED:예정, CONFIRMED:확정'),
};

const specs = {
  cart_item: {
    cols: {
      cart_quantity: 'INT NOT NULL', first_added_by_type: C('ACTOR_TYPE', { nn: true, only: ['CUSTOMER', 'AGENT'] }),
      last_added_at: 'DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)', is_selected: 'TINYINT(1) NOT NULL DEFAULT 1',
    },
    idx: ['first_agent_grant_id, member_id'],
    checks: [
      ['qty', 'cart_quantity BETWEEN 1 AND 99', 'O-01'],
      ['agent_grant', "(first_added_by_type = 'ACTOR_TYPE.AGENT' AND first_agent_grant_id IS NOT NULL) OR (first_added_by_type = 'ACTOR_TYPE.CUSTOMER' AND first_agent_grant_id IS NULL AND is_agent_managed = 0)", 'O-168'],
      ['agent_managed', "is_agent_managed = 0 OR first_added_by_type = 'ACTOR_TYPE.AGENT'", 'O-169'],
    ],
    fks: [['member_id', 'member', 'member_id', 'member'], ['sku_id', 'sku', 'sku_id', 'sku'], ['first_agent_grant_id, member_id', 'member_agent_grant', 'agent_grant_id, member_id', 'grant']],
  },
  orders: {
    auto: 'order_id',
    cols: {
      orderer_type: C('CUSTOMER_TYPE', { nn: true }), status: C(OS, { def: 'PENDING' }),
      order_no: 'CHAR(17)', order_request_key: 'VARCHAR(64)', order_ip_hash: 'CHAR(64) NULL', order_ip_masked: 'VARCHAR(50) NULL',
      items_total_amount: 'BIGINT NOT NULL', coupon_discount_amount: 'BIGINT NOT NULL DEFAULT 0', point_used_amount: 'BIGINT NOT NULL DEFAULT 0',
      base_shipping_fee: 'BIGINT NOT NULL DEFAULT 0', surcharge_shipping_fee: 'BIGINT NOT NULL DEFAULT 0', shipping_discount_amount: 'BIGINT NOT NULL DEFAULT 0', final_payment_amount: 'BIGINT NOT NULL',
    },
    nn: ['customer_id', 'purchase_terms_id', 'purchase_agreed_at', 'shop_business_info_id', 'shipping_fee_policy_start_at', 'payment_expires_at'],
    uk: [{ cols: ['order_no'], note: 'O-06' }, { cols: ['order_request_key'], note: 'O-07' }, { cols: ['order_id', 'customer_id'], note: '대체 주문 복합 FK 대상' }],
    idx: ['customer_id, created_at', 'status, payment_expires_at', 'paid_at', 'order_ip_hash'],
    checks: [
      ['order_no', "REGEXP_LIKE(order_no, '^[0-9]{8}-[0-9]{8}$')", 'O-06'],
      ['guest_zero', "orderer_type <> 'CUSTOMER_TYPE.GUEST' OR (coupon_discount_amount = 0 AND point_used_amount = 0 AND shipping_discount_amount = 0)", 'O-09'],
      ['amount_min', 'items_total_amount >= 0 AND coupon_discount_amount >= 0 AND point_used_amount >= 0 AND base_shipping_fee >= 0 AND surcharge_shipping_fee >= 0 AND shipping_discount_amount >= 0'],
      ['amount_formula', 'final_payment_amount = items_total_amount - coupon_discount_amount - point_used_amount + base_shipping_fee + surcharge_shipping_fee - shipping_discount_amount', 'O-11'],
      ['final_min', 'final_payment_amount >= 100', 'O-12'],
      ['discount_limit', 'shipping_discount_amount <= base_shipping_fee AND coupon_discount_amount + point_used_amount <= items_total_amount', 'O-13'],
      ['expires', 'payment_expires_at > created_at', 'O-15'],
      ['paid_at', "(status = 'ORDER_STATUS.PAID' AND paid_at IS NOT NULL) OR (status <> 'ORDER_STATUS.PAID' AND paid_at IS NULL)", 'O-16'],
      ['replaced', "replaced_by_order_id IS NULL OR status = 'ORDER_STATUS.CANCELED'", 'O-17 (자기 자신 금지는 앱: 자동 번호 칸은 CHECK 불가)'],
    ],
    fks: [
      ['customer_id, orderer_type', 'customer', 'customer_id, customer_type', 'customer'],
      ['replaced_by_order_id, customer_id', 'orders', 'order_id, customer_id', 'replaced_by'],
      ['purchase_terms_id', 'terms', 'terms_id', 'purchase_terms'],
      ['shop_business_info_id', 'shop_business_info', 'shop_business_info_id', 'business_info'],
      ['shipping_fee_policy_start_at', 'shipping_fee_policy', 'start_at', 'shipping_fee_policy'],
    ],
  },
  order_item: {
    cols: {
      status: C(IS, { def: 'AWAITING_PAYMENT' }), cart_added_by_type: C('CART_SOURCE_TYPE', { nn: true }),
      product_code: 'VARCHAR(30) NOT NULL', sku_code: 'VARCHAR(60) NOT NULL', product_name: 'VARCHAR(200) NOT NULL', color_name: 'VARCHAR(50) NOT NULL', size_name: 'VARCHAR(30) NOT NULL',
      image_url: 'VARCHAR(1000) NULL', is_returnable: 'TINYINT(1) NOT NULL DEFAULT 1', return_limit_reason: 'VARCHAR(500) NULL',
      list_price: 'BIGINT NOT NULL', promotion_discount_amount: 'BIGINT NOT NULL DEFAULT 0', promotion_name: 'VARCHAR(100) NULL', sale_price: 'BIGINT NOT NULL',
      coupon_allocated_amount: 'BIGINT NOT NULL DEFAULT 0', point_allocated_amount: 'BIGINT NOT NULL DEFAULT 0', payment_amount: 'BIGINT NOT NULL',
    },
    nn: ['sku_id', 'product_id', 'price_start_at'],
    uk: [{ cols: ['order_id', 'order_item_seq', 'product_id'], note: 'O-180 리뷰 복합 FK 대상' }],
    idx: ['status, auto_confirm_at', 'status, ship_due_date', 'sku_id'],
    checks: [
      ['sale_price', 'list_price > 0 AND promotion_discount_amount >= 0 AND sale_price = list_price - promotion_discount_amount AND sale_price >= 1', 'O-37'],
      ['payment', 'coupon_allocated_amount >= 0 AND point_allocated_amount >= 0 AND payment_amount = sale_price - coupon_allocated_amount - point_allocated_amount AND payment_amount >= 0', 'O-38'],
      ['promotion', 'promotion_discount_amount = 0 OR (promotion_id IS NOT NULL AND promotion_name IS NOT NULL)', 'O-39, O-160'],
      ['return_reason', '(is_returnable = 1 AND return_limit_reason IS NULL) OR (is_returnable = 0 AND return_limit_reason IS NOT NULL)', 'P-25 스냅샷'],
      ['delivered_at', "status NOT IN ('ORDER_ITEM_STATUS.DELIVERED','ORDER_ITEM_STATUS.CONFIRMED') OR delivered_at IS NOT NULL", 'O-45'],
    ],
    fks: [
      ['order_id', 'orders', 'order_id', 'orders'],
      ['sku_id, product_id', 'sku', 'sku_id, product_id', 'sku'],
      ['product_id, price_start_at', 'product_price', 'product_id, start_at', 'price'],
      ['promotion_id', 'promotion', 'promotion_id', 'promotion'],
    ],
  },
  order_orderer: {
    cols: { status: C('ORDER_PRIVACY_STATUS', { def: 'KEPT' }), orderer_name_masked: 'VARCHAR(50) NULL', orderer_phone_masked: 'VARCHAR(20) NULL' },
    idx: ['orderer_phone_hash', 'status, destroy_scheduled_at'],
    checks: [
      ['kept', "status = 'ORDER_PRIVACY_STATUS.DESTROYED' OR (orderer_name_encrypted IS NOT NULL AND orderer_name_masked IS NOT NULL AND orderer_phone_encrypted IS NOT NULL AND orderer_phone_hash IS NOT NULL AND orderer_phone_masked IS NOT NULL AND orderer_email_encrypted IS NOT NULL AND orderer_email_masked IS NOT NULL)", 'O-55'],
      ['destroyed', "status <> 'ORDER_PRIVACY_STATUS.DESTROYED' OR (destroyed_at IS NOT NULL AND orderer_name_encrypted IS NULL AND orderer_name_masked IS NULL AND orderer_phone_encrypted IS NULL AND orderer_phone_hash IS NULL AND orderer_phone_masked IS NULL AND orderer_email_encrypted IS NULL AND orderer_email_masked IS NULL)", 'O-55'],
      ['separated', "status <> 'ORDER_PRIVACY_STATUS.SEPARATED' OR separated_at IS NOT NULL", 'O-56'],
      ['destroy_after', 'destroyed_at IS NULL OR destroy_scheduled_at IS NULL OR destroyed_at >= destroy_scheduled_at', 'O-57'],
    ],
    fks: [['order_id', 'orders', 'order_id', 'orders']],
  },
  order_shipping_address: {
    cols: {
      surcharge_zone_type: C('SURCHARGE_ZONE_TYPE', { nn: true }), change_request_type: C('ADDRESS_CHANGE_REQUEST_TYPE', { nn: true }),
      address_version: 'INT UNSIGNED NOT NULL', changed_by_type: C('ACTOR_TYPE', ACT3), zip_code: 'CHAR(5) NULL', road_address: 'VARCHAR(300) NULL',
      recipient_name_masked: 'VARCHAR(50) NULL', recipient_phone_masked: 'VARCHAR(20) NULL', is_current: 'TINYINT(1) NOT NULL DEFAULT 1',
    },
    uk: [{ cols: '((CASE WHEN is_current = 1 THEN order_id END))', note: 'O-63 현재 배송지 1행' }],
    ukOk: ['is_current'],
    idx: ['recipient_phone_hash'],
    checks: [
      ['required', 'destroyed_at IS NOT NULL OR (recipient_name_encrypted IS NOT NULL AND recipient_phone_encrypted IS NOT NULL AND zip_code IS NOT NULL AND road_address IS NOT NULL AND detail_address_encrypted IS NOT NULL)', 'O-65'],
      ['zip', "zip_code IS NULL OR REGEXP_LIKE(zip_code, '^[0-9]{5}$')", 'O-65'],
      ['request_destroyed', 'request_destroyed_at IS NULL OR delivery_request_encrypted IS NULL', 'O-66'],
      ['destroyed', 'destroyed_at IS NULL OR (recipient_name_encrypted IS NULL AND recipient_name_masked IS NULL AND recipient_phone_encrypted IS NULL AND recipient_phone_hash IS NULL AND recipient_phone_masked IS NULL AND road_address IS NULL AND detail_address_encrypted IS NULL AND delivery_request_encrypted IS NULL)', 'O-66'],
      ['destroy_order', 'request_destroyed_at IS NULL OR destroyed_at IS NULL OR request_destroyed_at <= destroyed_at', 'O-67'],
      ['first_version', "address_version <> 1 OR (change_reason IS NULL AND change_request_type = 'ADDRESS_CHANGE_REQUEST_TYPE.ORDER_INPUT')", 'O-68'],
      ['version', 'address_version >= 1'],
    ],
    fks: [['order_id', 'orders', 'order_id', 'orders']],
  },
  order_status_history: {
    cols: { before_status: C(OS, { nn: false }), after_status: C(OS, { nn: true }), change_reason_type: C('ORDER_STATUS_REASON_TYPE', { nn: true }), changed_by_type: C('ACTOR_TYPE', ACT3) },
    checks: [['admin_reason', "change_reason_type <> 'ORDER_STATUS_REASON_TYPE.ADMIN_CANCELED' OR change_reason IS NOT NULL", 'O-82']],
    fks: [['order_id', 'orders', 'order_id', 'orders']],
  },
  order_item_status_history: {
    cols: { before_status: C(IS, { nn: false }), after_status: C(IS, { nn: true }), change_reason_type: C('ORDER_ITEM_STATUS_REASON_TYPE', { nn: true }), changed_by_type: C('ACTOR_TYPE', ACT3) },
    checks: [['soldout_reason', "change_reason_type <> 'ORDER_ITEM_STATUS_REASON_TYPE.SOLD_OUT_CANCEL' OR change_reason IS NOT NULL", 'O-82']],
    fks: [['order_id, order_item_seq', 'order_item', 'order_id, order_item_seq', 'order_item']],
  },
  order_admin_memo: {
    cols: { memo_type: C('MEMO_TYPE', { nn: true }), inquiry_channel_type: C('INQUIRY_CHANNEL_TYPE', { nn: true, def: 'NONE' }), status: C('MEMO_STATUS', { def: 'NEEDED' }), memo_content: 'VARCHAR(2000) NULL' },
    nn: ['written_by_admin_id', 'destroy_scheduled_at'],
    idx: ['memo_type, status', 'destroy_scheduled_at'],
    checks: [
      ['claim', "memo_type <> 'MEMO_TYPE.CLAIM_REFUND' OR target_claim_id IS NOT NULL", 'O-175'],
      ['done', "status <> 'MEMO_STATUS.DONE' OR (processed_at IS NOT NULL AND processed_by_admin_id IS NOT NULL)", 'O-93, O-177'],
      ['content', '(destroyed_at IS NULL AND memo_content IS NOT NULL) OR (destroyed_at IS NOT NULL AND memo_content IS NULL)', 'O-94'],
      ['destroy_3y', 'destroy_scheduled_at >= created_at + INTERVAL 3 YEAR - INTERVAL 1 DAY', 'O-94 작성 + 3년'],
    ],
    fks: [
      ['order_id', 'orders', 'order_id', 'orders'],
      ['order_id, target_order_item_seq', 'order_item', 'order_id, order_item_seq', 'order_item'],
      ['target_delivery_id, order_id', 'delivery', 'delivery_id, order_id', 'delivery'],
      ['target_return_shipment_id, order_id', 'return_shipment', 'return_shipment_id, order_id', 'return_shipment'],
      ['target_claim_id, order_id', 'claim', 'claim_id, order_id', 'claim'],
      ['written_by_admin_id', 'admin', 'admin_id', 'written_by'],
      ['processed_by_admin_id', 'admin', 'admin_id', 'processed_by'],
    ],
  },
  shop_business_info: {
    auto: 'shop_business_info_id',
    cols: {
      status: C('VERSION_STATUS', { def: 'DRAFT' }), company_name: 'VARCHAR(100) NOT NULL', representative_name: 'VARCHAR(100) NOT NULL',
      business_address: 'VARCHAR(300) NOT NULL', complaint_address: 'VARCHAR(300) NULL', main_phone: 'VARCHAR(20) NOT NULL', main_email: 'VARCHAR(200) NOT NULL',
      business_no: 'CHAR(12) NOT NULL', mail_order_report_no: 'VARCHAR(50) NOT NULL', report_agency_name: 'VARCHAR(100) NULL', hosting_provider_name: 'VARCHAR(100) NULL',
      privacy_officer_name: 'VARCHAR(100) NULL', privacy_officer_contact: 'VARCHAR(200) NULL', escrow_provider_name: 'VARCHAR(100) NULL', escrow_confirm_no: 'VARCHAR(50) NULL',
    },
    uk: [{ cols: ['start_at'], note: 'O-121' }],
    checks: [['business_no', "REGEXP_LIKE(business_no, '^[0-9]{3}-[0-9]{2}-[0-9]{5}$')", 'O-120']],
  },
  business_calendar: {
    cols: {
      holiday_type: C('HOLIDAY_TYPE', { nn: true, def: 'NONE' }), status: C('CALENDAR_STATUS', { def: 'PLANNED' }),
      is_legal_business_day: 'TINYINT(1) NOT NULL DEFAULT 1', is_shipping_day: 'TINYINT(1) NOT NULL DEFAULT 1', is_courier_pickup_day: 'TINYINT(1) NOT NULL DEFAULT 1',
      legal_business_day_seq: 'INT UNSIGNED NOT NULL', holiday_name: 'VARCHAR(50) NULL',
    },
    idx: ['legal_business_day_seq'],
    checks: [
      ['legal_day', "(holiday_type IN ('HOLIDAY_TYPE.WEEKEND','HOLIDAY_TYPE.PUBLIC','HOLIDAY_TYPE.SUBSTITUTE','HOLIDAY_TYPE.TEMPORARY') AND is_legal_business_day = 0) OR (holiday_type IN ('HOLIDAY_TYPE.NONE','HOLIDAY_TYPE.COMPANY','HOLIDAY_TYPE.COURIER') AND is_legal_business_day = 1)", 'O-123 회사·택배 휴무는 법정 영업일'],
      ['weekend', "DAYOFWEEK(calendar_date) NOT IN (1, 7) OR holiday_type <> 'HOLIDAY_TYPE.NONE'", 'O-124'],
      ['company_holiday', "holiday_type <> 'HOLIDAY_TYPE.COMPANY' OR is_shipping_day = 0"],
    ],
  },
};
module.exports = { groups, specs };
