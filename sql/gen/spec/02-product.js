// 상품 도메인 13개 (docs/design/reduced/02-product.md, P 조건)
const { C, G } = require('./h');

const groups = {
  CATEGORY_STATUS: G('카테고리 상태', 'PRODUCT', 'ACTIVE:사용, HIDDEN:숨김'),
  PRODUCT_STATUS: G('상품 판매 상태', 'PRODUCT', 'DRAFT:작성 중, ON_SALE:판매 중, PAUSED:일시 중지, ENDED:판매 종료', { desc: '품절은 상태가 아니라 재고로 계산' }),
  SALE_STATUS: G('컬러·SKU 판매 상태', 'PRODUCT', 'ON_SALE:판매 중, PAUSED:일시 중지, ENDED:단종'),
  SEASON_TERM: G('시즌 구분', 'PRODUCT', 'SS:봄·여름, FW:가을·겨울'),
  NOTICE_CATEGORY: G('고시 품목', 'PRODUCT', 'CLOTHING:의류, SHOES:신발, BAG:가방, ACCESSORY:패션잡화'),
  MEASUREMENT_ITEM: G('실측 항목', 'PRODUCT', 'SHOULDER:어깨너비, CHEST:가슴단면, SLEEVE:소매길이, LENGTH:총장, WAIST:허리단면, HIP:엉덩이단면, THIGH:허벅지단면, RISE:밑위, HEM:밑단단면', { manage: 'OPERATION' }),
  PRICE_STATUS: G('상품 가격 상태', 'PRODUCT', 'DRAFT:작성 중, CONFIRMED:확정, CANCELED:취소'),
  USE_END_STATUS: G('사용·종료 상태', 'COMMON', 'ACTIVE:사용, ENDED:종료', { desc: '끝나서 다시 쓰지 않는 것(고시 항목 등)' }),
  PARTNER_STATUS: G('거래처 상태', 'PRODUCT', 'ACTIVE:거래 중, SUSPENDED:거래 중지'),
};

const specs = {
  category: {
    auto: 'category_id',
    cols: { status: C('CATEGORY_STATUS', { def: 'ACTIVE' }), category_name: 'VARCHAR(50) NOT NULL', display_order: 'INT NOT NULL DEFAULT 0' },
    uk: [{ cols: ['category_code'] }],
    checks: [['code', "REGEXP_LIKE(category_code, '^[A-Z0-9][A-Z0-9-]*$', 'c')"], ['order', 'display_order >= 0']],
    fks: [['parent_category_id', 'category', 'category_id', 'parent']],
  },
  color: {
    auto: 'color_id',
    cols: { status: C('USE_STATUS', { def: 'ACTIVE' }), color_code: 'VARCHAR(10)', color_name: 'VARCHAR(50) NOT NULL', color_hex: 'CHAR(7) NOT NULL', color_family: 'VARCHAR(20) NULL', display_order: 'INT NOT NULL DEFAULT 0' },
    uk: [{ cols: ['color_code'] }],
    checks: [['hex', "REGEXP_LIKE(color_hex, '^#[0-9A-Fa-f]{6}$')", 'P-08'], ['code', "REGEXP_LIKE(color_code, '^[A-Z0-9]{1,10}$', 'c')"]],
  },
  size_group: {
    auto: 'size_group_id',
    cols: { status: C('USE_STATUS', { def: 'ACTIVE' }), size_group_name: 'VARCHAR(50) NOT NULL' },
  },
  size: {
    auto: 'size_id',
    cols: { status: C('USE_STATUS', { def: 'ACTIVE' }), size_code: 'VARCHAR(10)', size_name: 'VARCHAR(30) NOT NULL', display_order: 'INT' },
    uk: [{ cols: ['size_group_id', 'size_id'], note: '복합 FK 대상' }, { cols: ['size_group_id', 'size_code'], note: 'P-10' }, { cols: ['size_group_id', 'display_order'], note: 'P-10' }],
    fks: [['size_group_id', 'size_group', 'size_group_id', 'size_group']],
  },
  product: {
    auto: 'product_id',
    cols: {
      status: C('PRODUCT_STATUS', { def: 'DRAFT' }), season_term: C('SEASON_TERM', { nn: false }), notice_category_code: C('NOTICE_CATEGORY', { nn: true }),
      product_code: 'VARCHAR(30)', product_name: 'VARCHAR(200) NOT NULL', season_year: 'SMALLINT NULL', product_description: 'MEDIUMTEXT NULL',
      max_order_quantity: 'INT NOT NULL DEFAULT 1', is_returnable: 'TINYINT(1) NOT NULL DEFAULT 1',
    },
    nn: ['category_id', 'size_group_id'],
    uk: [{ cols: ['product_code'] }, { cols: ['product_id', 'size_group_id'], note: 'SKU·실측 복합 FK 대상' }, { cols: ['product_id', 'notice_category_code'], note: '고시 내용 복합 FK 대상' }],
    idx: ['status, sale_start_at'],
    checks: [
      ['code', "REGEXP_LIKE(product_code, '^[A-Z0-9][A-Z0-9-]*$', 'c')"],
      ['season_pair', '(season_year IS NULL) = (season_term IS NULL)', 'P-05'],
      ['season_year', 'season_year IS NULL OR season_year BETWEEN 2000 AND 2100', 'P-05'],
      ['max_qty', 'max_order_quantity >= 1', 'P-24'],
      ['return_reason', '(is_returnable = 1 AND return_limit_reason IS NULL) OR (is_returnable = 0 AND return_limit_reason IS NOT NULL)', 'P-25'],
      ['on_sale_start', "status <> 'PRODUCT_STATUS.ON_SALE' OR sale_start_at IS NOT NULL", 'P-73'],
    ],
    fks: [['category_id', 'category', 'category_id', 'category'], ['size_group_id', 'size_group', 'size_group_id', 'size_group']],
  },
  product_color: {
    auto: 'product_color_id',
    cols: { status: C('SALE_STATUS', { def: 'ON_SALE' }), display_order: 'INT' },
    uk: [{ cols: ['product_id', 'color_id'], note: 'P-31' }, { cols: ['product_id', 'display_order'], note: 'P-31, 1번 = 대표 컬러' }, { cols: ['product_id', 'product_color_id'], note: '복합 FK 대상' }],
    checks: [['order', 'display_order >= 1']],
    fks: [['product_id', 'product', 'product_id', 'product'], ['color_id', 'color', 'color_id', 'color']],
  },
  sku: {
    auto: 'sku_id',
    cols: { status: C('SALE_STATUS', { def: 'ON_SALE' }), sku_code: 'VARCHAR(60)' },
    nn: ['product_id', 'size_group_id'],
    uk: [{ cols: ['sku_id', 'product_id'], note: '주문 상품·리뷰 복합 FK 대상' }, { cols: ['product_color_id', 'size_id'], note: 'P-34' }, { cols: ['sku_code'] }],
    fks: [
      ['product_id, product_color_id', 'product_color', 'product_id, product_color_id', 'product_color'],
      ['product_id, size_group_id', 'product', 'product_id, size_group_id', 'product_size_group', ''],
      ['size_group_id, size_id', 'size', 'size_group_id, size_id', 'size'],
    ],
  },
  product_media: {
    cols: { media_url: 'VARCHAR(1000) NOT NULL', alt_text: 'VARCHAR(300) NOT NULL', display_order: 'INT' },
    uk: [{ cols: ['product_id', '(IFNULL(product_color_id, 0))', 'display_order'], note: 'P-70 (상품, 컬러) 안에서 순서 중복 금지' }],
    ukOk: ['display_order'],
    checks: [['url', "media_url LIKE 'https://%' OR media_url LIKE '/%'", 'P-42'], ['alt', 'CHAR_LENGTH(TRIM(alt_text)) > 0', 'P-42'], ['order', 'display_order >= 1']],
    fks: [['product_id', 'product', 'product_id', 'product'], ['product_id, product_color_id', 'product_color', 'product_id, product_color_id', 'product_color']],
  },
  product_price: {
    cols: { status: C('PRICE_STATUS', { def: 'DRAFT' }), list_price: 'BIGINT NOT NULL', price_reason: 'VARCHAR(300) NULL' },
    checks: [
      ['price', 'list_price > 0 AND MOD(list_price, 10) = 0', 'P-62'],
      ['confirmed_by', "status <> 'PRICE_STATUS.CONFIRMED' OR (price_confirmed_by_id IS NOT NULL AND created_by <> CONCAT('ADMIN:', price_confirmed_by_id))", 'P-67'],
      ['confirmed_start', "status <> 'PRICE_STATUS.CONFIRMED' OR start_at >= updated_at - INTERVAL 1 SECOND", 'P-69 시작 ≥ 확정 시각'],
    ],
    fks: [['product_id', 'product', 'product_id', 'product'], ['price_confirmed_by_id', 'admin', 'admin_id', 'confirmed_by']],
  },
  product_measurement: {
    cols: { measurement_item_code: C('MEASUREMENT_ITEM', { nn: true }), measured_value: 'DECIMAL(5,1) NOT NULL' },
    nn: ['size_group_id'],
    checks: [['value', 'measured_value > 0', 'P-46']],
    fks: [
      ['product_id, size_group_id', 'product', 'product_id, size_group_id', 'product_size_group'],
      ['size_group_id, size_id', 'size', 'size_group_id, size_id', 'size'],
    ],
  },
  product_info_notice_item: {
    auto: 'notice_item_id',
    cols: { notice_category_code: C('NOTICE_CATEGORY', { nn: true }), status: C('USE_END_STATUS', { def: 'ACTIVE' }), law_item_no: 'INT', notice_item_name: 'VARCHAR(100) NOT NULL', is_required: 'TINYINT(1) NOT NULL DEFAULT 1' },
    uk: [{ cols: ['notice_category_code', 'law_item_no'], note: 'P-17' }, { cols: ['notice_category_code', 'notice_item_id'], note: '복합 FK 대상' }],
  },
  product_info_notice: {
    cols: { notice_category_code: C('NOTICE_CATEGORY', { nn: true }), notice_value: 'VARCHAR(1000) NOT NULL' },
    checks: [['value', 'CHAR_LENGTH(TRIM(notice_value)) > 0', 'P-52']],
    fks: [
      ['product_id, notice_category_code', 'product', 'product_id, notice_category_code', 'product_category'],
      ['notice_category_code, notice_item_id', 'product_info_notice_item', 'notice_category_code, notice_item_id', 'item'],
    ],
  },
  partner: {
    auto: 'partner_id',
    cols: { status: C('PARTNER_STATUS', { def: 'ACTIVE' }), business_no: 'CHAR(10)', partner_name: 'VARCHAR(100) NOT NULL', main_phone: 'VARCHAR(20) NULL', main_email: 'VARCHAR(200) NULL' },
    uk: [{ cols: ['business_no'], note: 'P-20 값이 있을 때만' }],
    ukNull: ['business_no'],
    checks: [['business_no', "business_no IS NULL OR REGEXP_LIKE(business_no, '^[0-9]{10}$')", 'P-20 (검증 숫자는 앱)']],
  },
};
module.exports = { groups, specs };
