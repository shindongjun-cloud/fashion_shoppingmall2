// 재고 도메인 14개 (docs/design/reduced/06-inventory.md, IV 조건, 원본 유지 조건은 docs/design/06-inventory/03-integrity.md)
const { C, G, S } = require('./h');
const MV = (vs) => vs.map(v => `'STOCK_MOVEMENT_TYPE.${v}'`).join(',');
const PLUS = ['RECEIPT', 'RETURN_RECEIPT', 'RETURN_INSPECT_IN', 'MOVE_IN', 'GRADE_IN'];
const MINUS = ['SHIPMENT', 'RETURN_BACK', 'RETURN_INSPECT_OUT', 'MOVE_OUT', 'GRADE_OUT', 'LOST', 'DAMAGED', 'DISPOSAL', 'PARTNER_RETURN', 'LIQUIDATION'];
const ADJ = ['MOVE_OUT', 'MOVE_IN', 'GRADE_OUT', 'GRADE_IN', 'LOST', 'DAMAGED', 'DISPOSAL', 'PARTNER_RETURN', 'LIQUIDATION', 'STOCKTAKE_DIFF'];
const AT = 'STOCK_ADJUSTMENT_TYPE';
const ADMIN = (col, name) => [col, 'admin', 'admin_id', name];

const groups = {
  INVENTORY_SETTING: S('재고 설정', 'INVENTORY', 'INTEGER', [['SAFETY_STOCK', '안전 재고', '0', '결제 대기 주문 예약 때 남겨 둘 개수(IV-161). T15가 읽어요']], { manage: 'OPERATION' }),
  STOCK_LOCATION_TYPE: G('재고 보관 위치 구분', 'INVENTORY', 'WAREHOUSE:출고 창고, RETURN_CENTER:반품 센터, DEFECT:불량 보관, SAMPLE:촬영·샘플'),
  STOCK_GRADE: G('재고 등급 구분', 'INVENTORY', 'NORMAL:정상, INSPECTION:검수 대기, DEFECT:불량, HOLD:보류'),
  STOCK_MOVEMENT_TYPE: G('재고 변동 구분', 'INVENTORY', 'RECEIPT:입고, SHIPMENT:출고, RETURN_RECEIPT:반품 입고, RETURN_INSPECT_OUT:반품 검수 빼기, RETURN_INSPECT_IN:반품 검수 더하기, RETURN_BACK:반품 반송, MOVE_OUT:위치 이동 빼기, MOVE_IN:위치 이동 더하기, GRADE_OUT:등급 변경 빼기, GRADE_IN:등급 변경 더하기, LOST:분실, DAMAGED:파손, DISPOSAL:폐기, PARTNER_RETURN:협력사 반품, LIQUIDATION:재고 처분, STOCKTAKE_DIFF:실사 차이'),
  RESERVATION_PURPOSE_TYPE: G('예약 목적 구분', 'INVENTORY', 'ORDER:주문, RESEND:재발송, EXCHANGE:교환'),
  RESERVATION_STATUS: G('재고 예약 상태', 'INVENTORY', 'RESERVED:예약 중, CONFIRMED:확정, RELEASED:해제, EXPIRED:만료'),
  RESERVATION_RELEASE_REASON_TYPE: G('예약 해제 사유 구분', 'INVENTORY', 'PAYMENT_FAILED:결제 실패, PAYMENT_EXPIRED:결제 기한 만료, ORDER_CANCELED:주문 취소, ITEM_CANCELED:주문 상품 취소, CLAIM_WITHDRAWN:클레임 철회, ADMIN:관리자 해제'),
  PURCHASE_ORDER_STATUS: G('완제품 발주 상태', 'INVENTORY', 'DRAFT:작성 중, CONFIRMED:발주 확정, PARTIAL_RECEIVED:부분 입고, RECEIVED:입고 완료, CLOSED:발주 마감, CANCELED:발주 취소'),
  PURCHASE_ORDER_ITEM_STATUS: G('발주 품목 상태', 'INVENTORY', 'WAITING:입고 대기, PARTIAL_RECEIVED:부분 입고, RECEIVED:입고 완료, CLOSED:마감'),
  RECEIPT_TYPE: G('입고 구분', 'INVENTORY', 'PURCHASE:발주 입고, OPENING:기초 재고, ETC:기타 입고'),
  RECEIPT_STATUS: G('입고 상태', 'INVENTORY', 'INSPECTING:검수 중, CONFIRMED:입고 확정, CANCELED:입고 취소'),
  RETURN_BACK_REASON_TYPE: G('반품 반송 사유 구분', 'INVENTORY', 'REJECTED:거절, WITHDRAWN:철회'),
  BOX_SIZE_TYPE: G('상자 규격 구분', 'INVENTORY', 'XS:극소, S:소, M:중, L:대'),
  INSTRUCTION_ROUND_TYPE: G('출고 지시 회차 구분', 'INVENTORY', 'AM:오전, PM:오후'),
  SHIPMENT_STATUS: G('출고 상태', 'INVENTORY', 'INSTRUCTED:출고 지시, PICKING:피킹 중, PACKED:포장 완료, SHIPPED:출고 완료, CANCELED:출고 취소'),
  PICK_CONFIRM_TYPE: G('피킹 확인 방식 구분', 'INVENTORY', 'BARCODE:바코드 스캔, MANUAL:수동 입력'),
  SHIPMENT_ITEM_STATUS: G('출고 상품 상태', 'INVENTORY', 'WAITING:출고 대기, SHIPPED:출고됨, LOST:분실, DAMAGED:파손, RETURNING:회수 중, RETURNED:회수됨, BOUNCED:반송됨, CANCELED:출고 취소'),
  RETURN_RECEIPT_STATUS: G('반품 입고 상태', 'INVENTORY', 'WAITING:검수 대기, INSPECTING:검수 중, GRADED:등급 처리 완료, CANCELED:취소'),
  INSPECTION_RESULT_TYPE: G('반품 검수 결과 구분', 'INVENTORY', 'RESELLABLE:재판매 가능, SELLER_DEFECT:판매자 하자, CUSTOMER_DAMAGE:고객 책임 훼손, WRONG_ITEM:다른 상품 도착, NOT_OURS:우리 상품 아님'),
  RETURN_RECEIPT_ITEM_STATUS: G('반품 입고 품목 상태', 'INVENTORY', 'WAITING:검수 대기, GRADED:등급 처리 완료, SENT_BACK:고객 반송, NOT_STOCK:재고 아님'),
  STOCK_ADJUSTMENT_TYPE: G('재고 조정 구분', 'INVENTORY', 'MOVE:위치 이동, GRADE_CHANGE:등급 변경, LOST:분실, DAMAGED:파손, DISPOSAL:폐기, PARTNER_RETURN:협력사 반품, LIQUIDATION:재고 처분, STOCKTAKE_DIFF:실사 차이'),
  STOCK_ADJUSTMENT_STATUS: G('재고 조정 상태', 'INVENTORY', 'DRAFT:작성 중, PENDING_APPROVAL:승인 대기, DONE:완료, CANCELED:취소'),
};

const specs = {
  stock_location: {
    auto: 'stock_location_id',
    cols: {
      location_type: C('STOCK_LOCATION_TYPE', { nn: true }), status: C('USE_STATUS', { def: 'ACTIVE' }),
      location_code: 'VARCHAR(20)', location_name: 'VARCHAR(100) NOT NULL', is_sellable: 'TINYINT(1) NOT NULL DEFAULT 0', is_shippable: 'TINYINT(1) NOT NULL DEFAULT 0',
      zip_code: 'CHAR(5) NOT NULL', address: 'VARCHAR(300) NOT NULL', detail_address: 'VARCHAR(200) NULL',
    },
    uk: [{ cols: ['location_code'] }, { cols: "((CASE WHEN location_type = 'STOCK_LOCATION_TYPE.RETURN_CENTER' THEN location_type END))", note: 'IV-182 반품 센터 1곳' }],
    checks: [
      ['sellable', "is_sellable = 0 OR location_type = 'STOCK_LOCATION_TYPE.WAREHOUSE'", 'IV-04'],
      ['shippable', "is_shippable = 0 OR location_type IN ('STOCK_LOCATION_TYPE.WAREHOUSE','STOCK_LOCATION_TYPE.RETURN_CENTER')"],
      ['zip', "REGEXP_LIKE(zip_code, '^[0-9]{5}$')", 'IV-02'],
    ],
  },
  stock_balance: {
    cols: {
      grade_type: C('STOCK_GRADE', { nn: true }), status: C('USE_STATUS', { def: 'ACTIVE' }),
      on_hand_quantity: 'INT NOT NULL DEFAULT 0', reserved_quantity: 'INT NOT NULL DEFAULT 0',
    },
    checks: [
      ['on_hand', 'on_hand_quantity >= 0', 'IV-11'],
      ['reserved', 'reserved_quantity >= 0 AND reserved_quantity <= on_hand_quantity', 'IV-12 마지막 1개 동시 결제 차단'],
      ['reserved_grade', "reserved_quantity = 0 OR grade_type = 'STOCK_GRADE.NORMAL'", 'IV-13'],
      ['disabled_zero', "status <> 'USE_STATUS.DISABLED' OR (on_hand_quantity = 0 AND reserved_quantity = 0)", 'IV-17'],
    ],
    fks: [['sku_id', 'sku', 'sku_id', 'sku'], ['stock_location_id', 'stock_location', 'stock_location_id', 'location'], ['last_ledger_id', 'stock_ledger', 'stock_ledger_id', 'last_ledger']],
  },
  stock_ledger: {
    auto: 'stock_ledger_id',
    cols: {
      grade_type: C('STOCK_GRADE', { nn: true }), movement_type: C('STOCK_MOVEMENT_TYPE', { nn: true }),
      change_quantity: 'INT NOT NULL', balance_after_quantity: 'INT NOT NULL DEFAULT 0',
    },
    nn: ['sku_id', 'stock_location_id', 'occurred_at'],
    idx: ['sku_id, stock_location_id, grade_type, stock_ledger_id', 'occurred_at'],
    checks: [
      ['qty', 'change_quantity <> 0', 'IV-19'],
      ['pairs', '(receipt_id IS NULL) = (receipt_item_seq IS NULL) AND (shipment_id IS NULL) = (shipment_item_seq IS NULL) AND (return_receipt_id IS NULL) = (return_receipt_item_seq IS NULL) AND (stock_adjustment_id IS NULL) = (stock_adjustment_item_seq IS NULL) AND (lot_receipt_id IS NULL) = (lot_receipt_item_seq IS NULL)', 'IV-20, IV-25 짝 칸'],
      ['one_voucher', '(receipt_id IS NOT NULL) + (shipment_id IS NOT NULL) + (return_receipt_id IS NOT NULL) + (stock_adjustment_id IS NOT NULL) = 1', 'IV-20 전표 4종 중 하나'],
      ['voucher_type', `(movement_type <> 'STOCK_MOVEMENT_TYPE.RECEIPT' OR receipt_id IS NOT NULL) AND (movement_type NOT IN (${MV(['SHIPMENT', 'RETURN_BACK'])}) OR shipment_id IS NOT NULL) AND (movement_type NOT IN (${MV(['RETURN_RECEIPT', 'RETURN_INSPECT_OUT', 'RETURN_INSPECT_IN'])}) OR return_receipt_id IS NOT NULL) AND (movement_type NOT IN (${MV(ADJ)}) OR stock_adjustment_id IS NOT NULL)`, 'IV-21'],
      ['sign', `(movement_type NOT IN (${MV(PLUS)}) OR change_quantity > 0) AND (movement_type NOT IN (${MV(MINUS)}) OR change_quantity < 0)`, 'IV-22'],
      ['lot_receipt', "movement_type <> 'STOCK_MOVEMENT_TYPE.RECEIPT' OR (lot_receipt_id = receipt_id AND lot_receipt_item_seq = receipt_item_seq)", 'IV-25'],
    ],
    fks: [
      ['sku_id, stock_location_id, grade_type', 'stock_balance', 'sku_id, stock_location_id, grade_type', 'balance'],
      ['receipt_id, receipt_item_seq', 'receipt_item', 'receipt_id, receipt_item_seq', 'receipt_item'],
      ['shipment_id, shipment_item_seq', 'shipment_item', 'shipment_id, shipment_item_seq', 'shipment_item'],
      ['return_receipt_id, return_receipt_item_seq', 'return_receipt_item', 'return_receipt_id, return_receipt_item_seq', 'return_item'],
      ['stock_adjustment_id, stock_adjustment_item_seq', 'stock_adjustment_item', 'stock_adjustment_id, adjustment_item_seq', 'adjustment_item'],
      ['lot_receipt_id, lot_receipt_item_seq', 'receipt_item', 'receipt_id, receipt_item_seq', 'lot'],
    ],
  },
  stock_reservation: {
    auto: 'stock_reservation_id',
    cols: {
      reservation_purpose_type: C('RESERVATION_PURPOSE_TYPE', { nn: true }), grade_type: C('STOCK_GRADE', { nn: true, def: 'NORMAL' }),
      status: C('RESERVATION_STATUS', { def: 'RESERVED' }), release_reason_type: C('RESERVATION_RELEASE_REASON_TYPE', { nn: false }),
    },
    nn: ['sku_id', 'stock_location_id', 'status_changed_at'],
    uk: [{ cols: ["(CASE WHEN status = 'RESERVATION_STATUS.RESERVED' THEN order_id END)", "(CASE WHEN status = 'RESERVATION_STATUS.RESERVED' THEN order_item_seq END)"], note: 'IV-34 예약 중은 주문 상품마다 1개' }],
    ukOk: ['order_id', 'order_item_seq'],
    idx: ['status, expires_at', 'order_id, order_item_seq'],
    checks: [
      ['grade', "grade_type = 'STOCK_GRADE.NORMAL'", 'IV-36'],
      ['release', "(status IN ('RESERVATION_STATUS.RELEASED','RESERVATION_STATUS.EXPIRED')) = (release_reason_type IS NOT NULL)", 'IV-43'],
      ['confirmed', "(status = 'RESERVATION_STATUS.CONFIRMED') = (confirmed_shipment_id IS NOT NULL AND confirmed_shipment_item_seq IS NOT NULL)", 'IV-44'],
      ['purpose_expiry', "reservation_purpose_type = 'RESERVATION_PURPOSE_TYPE.ORDER' OR expires_at IS NULL", 'IV-160'],
    ],
    fks: [
      ['order_id, order_item_seq', 'order_item', 'order_id, order_item_seq', 'order_item'],
      ['sku_id, stock_location_id, grade_type', 'stock_balance', 'sku_id, stock_location_id, grade_type', 'balance'],
      ['confirmed_shipment_id, confirmed_shipment_item_seq', 'shipment_item', 'shipment_id, shipment_item_seq', 'shipment_item'],
    ],
  },
  purchase_order: {
    auto: 'purchase_order_id',
    cols: { status: C('PURCHASE_ORDER_STATUS', { def: 'DRAFT' }), purchase_order_no: 'VARCHAR(30)', close_reason: 'VARCHAR(300) NULL', purchase_order_memo: 'VARCHAR(1000) NULL' },
    nn: ['supplier_partner_id', 'receive_location_id', 'ordered_date'],
    uk: [{ cols: ['purchase_order_no'] }, { cols: ['purchase_order_id', 'supplier_partner_id'], note: '입고 복합 FK 대상' }],
    checks: [
      ['confirmed', "status IN ('PURCHASE_ORDER_STATUS.DRAFT','PURCHASE_ORDER_STATUS.CANCELED') OR confirmed_at IS NOT NULL", 'IV-51'],
      ['closed', "status <> 'PURCHASE_ORDER_STATUS.CLOSED' OR close_reason IS NOT NULL", 'IV-51'],
    ],
    fks: [['supplier_partner_id', 'partner', 'partner_id', 'supplier'], ['receive_location_id', 'stock_location', 'stock_location_id', 'location']],
  },
  purchase_order_item: {
    cols: {
      status: C('PURCHASE_ORDER_ITEM_STATUS', { def: 'WAITING' }), order_quantity: 'INT NOT NULL', received_quantity: 'INT NOT NULL DEFAULT 0',
      order_unit_price: 'BIGINT NOT NULL', expected_date_change_reason: 'VARCHAR(300) NULL',
    },
    nn: ['expected_receipt_date'],
    uk: [{ cols: ['purchase_order_id', 'sku_id'], note: 'IV-54' }, { cols: ['purchase_order_id', 'purchase_order_item_seq', 'sku_id'], note: '입고 품목 복합 FK 대상' }],
    checks: [
      ['qty', 'order_quantity >= 1', 'IV-54'],
      ['received', 'received_quantity >= 0 AND received_quantity <= order_quantity', 'IV-55 초과 입고 거부'],
      ['price', 'order_unit_price >= 0'],
    ],
    fks: [['purchase_order_id', 'purchase_order', 'purchase_order_id', 'purchase_order'], ['sku_id', 'sku', 'sku_id', 'sku']],
  },
  receipt: {
    auto: 'receipt_id',
    cols: { receipt_type: C('RECEIPT_TYPE', { nn: true }), status: C('RECEIPT_STATUS', { def: 'INSPECTING' }), receipt_no: 'VARCHAR(30)', supplier_invoice_no: 'VARCHAR(50) NULL', receipt_memo: 'VARCHAR(1000) NULL' },
    nn: ['receive_location_id', 'arrived_at'],
    uk: [{ cols: ['receipt_no'] }, { cols: ['receipt_id', 'purchase_order_id'], note: '입고 품목 복합 FK 대상' }],
    ukNull: ['purchase_order_id'],
    checks: [
      ['po', "(receipt_type = 'RECEIPT_TYPE.PURCHASE') = (purchase_order_id IS NOT NULL)", 'IV-61'],
      ['confirmed', "status <> 'RECEIPT_STATUS.CONFIRMED' OR (confirmed_at IS NOT NULL AND inspected_by_id IS NOT NULL AND arrived_at <= confirmed_at)", 'IV-63'],
    ],
    fks: [
      ['purchase_order_id, supplier_partner_id', 'purchase_order', 'purchase_order_id, supplier_partner_id', 'purchase_order'],
      ['supplier_partner_id', 'partner', 'partner_id', 'supplier'],
      ['receive_location_id', 'stock_location', 'stock_location_id', 'location'],
      ADMIN('inspected_by_id', 'inspected_by'),
    ],
  },
  receipt_item: {
    cols: { received_quantity: 'INT NOT NULL', normal_quantity: 'INT NOT NULL', defect_quantity: 'INT NOT NULL DEFAULT 0' },
    nn: ['sku_id'],
    checks: [
      ['qty', 'received_quantity >= 1 AND normal_quantity >= 0 AND defect_quantity >= 0 AND normal_quantity + defect_quantity = received_quantity', 'IV-66'],
      ['po_pair', '(purchase_order_id IS NULL) = (purchase_order_item_seq IS NULL)'],
    ],
    fks: [
      ['receipt_id', 'receipt', 'receipt_id', 'receipt'],
      ['receipt_id, purchase_order_id', 'receipt', 'receipt_id, purchase_order_id', 'receipt_po'],
      ['purchase_order_id, purchase_order_item_seq, sku_id', 'purchase_order_item', 'purchase_order_id, purchase_order_item_seq, sku_id', 'po_item'],
      ['sku_id', 'sku', 'sku_id', 'sku'],
    ],
  },
  shipment: {
    auto: 'shipment_id',
    cols: {
      shipment_type: C('DELIVERY_TYPE', { nn: true }), return_back_reason_type: C('RETURN_BACK_REASON_TYPE', { nn: false }),
      box_size_type: C('BOX_SIZE_TYPE', { nn: false }), instruction_round_type: C('INSTRUCTION_ROUND_TYPE', { nn: false }), status: C('SHIPMENT_STATUS', { def: 'INSTRUCTED' }),
      shipment_no: 'VARCHAR(30)', packing_photo_url: 'VARCHAR(1000) NULL', cancel_reason: 'VARCHAR(300) NULL',
    },
    nn: ['order_id', 'ship_from_location_id'],
    uk: [{ cols: ['shipment_no'] }, { cols: ['shipment_id', 'order_id'], note: '출고 상품 복합 FK 대상(합포장 금지)' }],
    idx: ['order_id', 'status', 'packing_photo_delete_due_date'],
    checks: [
      ['original', "(shipment_type = 'DELIVERY_TYPE.NORMAL') = (original_shipment_id IS NULL)", 'IV-69'],
      ['back_reason', "(shipment_type = 'DELIVERY_TYPE.RETURN_BOUNCE') = (return_back_reason_type IS NOT NULL)"],
      ['photo', "status NOT IN ('SHIPMENT_STATUS.PACKED','SHIPMENT_STATUS.SHIPPED') OR (packed_at IS NOT NULL AND (packing_photo_url IS NOT NULL OR packing_photo_destroyed_at IS NOT NULL))", 'IV-76, IV-80'],
      ['photo_destroyed', 'packing_photo_destroyed_at IS NULL OR packing_photo_url IS NULL', 'IV-80'],
      ['time_order', '(packed_at IS NULL OR packed_at >= created_at) AND (shipped_at IS NULL OR (packed_at IS NOT NULL AND shipped_at >= packed_at))', 'IV-77'],
      ['shipped', "(status = 'SHIPMENT_STATUS.SHIPPED') = (shipped_at IS NOT NULL)", 'IV-78 출고 일시 = 집하'],
      ['canceled', "status <> 'SHIPMENT_STATUS.CANCELED' OR (canceled_at IS NOT NULL AND cancel_reason IS NOT NULL AND shipped_at IS NULL)"],
    ],
    fks: [
      ['order_id', 'orders', 'order_id', 'orders'],
      ['original_shipment_id, order_id', 'shipment', 'shipment_id, order_id', 'original'],
      ['ship_from_location_id', 'stock_location', 'stock_location_id', 'location'],
    ],
  },
  shipment_item: {
    cols: { pick_confirm_type: C('PICK_CONFIRM_TYPE', { nn: false }), status: C('SHIPMENT_ITEM_STATUS', { def: 'WAITING' }), manual_pick_reason: 'VARCHAR(300) NULL' },
    nn: ['order_id', 'order_item_seq', 'shipped_sku_id', 'pick_location_id'],
    uk: [{ cols: ["(CASE WHEN status IN ('SHIPMENT_ITEM_STATUS.WAITING','SHIPMENT_ITEM_STATUS.SHIPPED') THEN order_id END)", "(CASE WHEN status IN ('SHIPMENT_ITEM_STATUS.WAITING','SHIPMENT_ITEM_STATUS.SHIPPED') THEN order_item_seq END)"], note: 'IV-83 같은 물건 두 번 발송 금지' }],
    ukOk: ['order_item_seq'],
    idx: ['order_id, order_item_seq'],
    checks: [
      ['manual', "pick_confirm_type <> 'PICK_CONFIRM_TYPE.MANUAL' OR manual_pick_reason IS NOT NULL", 'IV-85'],
      ['claim_pair', '(claim_id IS NULL) = (claim_item_seq IS NULL) AND (return_target_receipt_id IS NULL) = (return_target_receipt_item_seq IS NULL)'],
      ['picked', "pick_confirm_type IS NULL OR (picked_at IS NOT NULL AND picked_by_id IS NOT NULL)"],
    ],
    fks: [
      ['shipment_id, order_id', 'shipment', 'shipment_id, order_id', 'shipment'],
      ['order_id, order_item_seq', 'order_item', 'order_id, order_item_seq', 'order_item'],
      ['shipped_sku_id', 'sku', 'sku_id', 'sku'],
      ['stock_reservation_id', 'stock_reservation', 'stock_reservation_id', 'reservation'],
      ['claim_id, claim_item_seq, order_id', 'claim_item', 'claim_id, claim_item_seq, order_id', 'claim_item'],
      ['return_target_receipt_id, return_target_receipt_item_seq', 'return_receipt_item', 'return_receipt_id, return_receipt_item_seq', 'return_target'],
      ['pick_location_id', 'stock_location', 'stock_location_id', 'pick_location'],
      ADMIN('picked_by_id', 'picked_by'),
    ],
  },
  return_receipt: {
    auto: 'return_receipt_id',
    cols: { status: C('RETURN_RECEIPT_STATUS', { def: 'WAITING' }), return_receipt_no: 'VARCHAR(30)', return_receipt_memo: 'VARCHAR(1000) NULL' },
    nn: ['receive_location_id', 'inspection_due_at'],
    uk: [{ cols: ['return_receipt_no'] }, { cols: ['return_shipment_id'], note: 'IV-91 회수 1 = 반품 입고 1' }],
    checks: [
      ['due', 'inspection_due_at > created_at', 'IV-94'],
      ['graded', "status <> 'RETURN_RECEIPT_STATUS.GRADED' OR inspected_at IS NOT NULL", 'IV-96'],
    ],
    fks: [['return_shipment_id', 'return_shipment', 'return_shipment_id', 'return_shipment'], ['receive_location_id', 'stock_location', 'stock_location_id', 'location']],
  },
  return_receipt_item: {
    cols: {
      inspection_result_type: C('INSPECTION_RESULT_TYPE', { nn: false }), after_grade_type: C('STOCK_GRADE', { nn: false }), status: C('RETURN_RECEIPT_ITEM_STATUS', { def: 'WAITING' }),
      inspection_memo: 'VARCHAR(1000) NULL',
    },
    nn: ['received_sku_id'],
    checks: [
      ['memo', "inspection_result_type NOT IN ('INSPECTION_RESULT_TYPE.SELLER_DEFECT','INSPECTION_RESULT_TYPE.CUSTOMER_DAMAGE') OR inspection_memo IS NOT NULL", 'IV-99'],
      ['grade', "inspection_result_type IS NULL OR (inspection_result_type = 'INSPECTION_RESULT_TYPE.RESELLABLE' AND after_grade_type = 'STOCK_GRADE.NORMAL') OR (inspection_result_type = 'INSPECTION_RESULT_TYPE.SELLER_DEFECT' AND after_grade_type = 'STOCK_GRADE.DEFECT') OR (inspection_result_type IN ('INSPECTION_RESULT_TYPE.CUSTOMER_DAMAGE','INSPECTION_RESULT_TYPE.WRONG_ITEM') AND after_grade_type = 'STOCK_GRADE.HOLD') OR (inspection_result_type = 'INSPECTION_RESULT_TYPE.NOT_OURS' AND after_grade_type IS NULL)", 'IV-100'],
      ['graded', "status <> 'RETURN_RECEIPT_ITEM_STATUS.GRADED' OR (graded_at IS NOT NULL AND inspected_by_id IS NOT NULL AND inspection_result_type IS NOT NULL)", 'IV-101'],
      ['original_pair', '(original_shipment_id IS NULL) = (original_shipment_item_seq IS NULL)'],
    ],
    fks: [
      ['return_receipt_id', 'return_receipt', 'return_receipt_id', 'return_receipt'],
      ['original_shipment_id, original_shipment_item_seq', 'shipment_item', 'shipment_id, shipment_item_seq', 'original'],
      ['received_sku_id', 'sku', 'sku_id', 'sku'],
      ADMIN('inspected_by_id', 'inspected_by'),
    ],
  },
  stock_adjustment: {
    auto: 'stock_adjustment_id',
    cols: { adjustment_type: C(AT, { nn: true }), status: C('STOCK_ADJUSTMENT_STATUS', { def: 'DRAFT' }), adjustment_no: 'VARCHAR(30)', adjustment_reason: 'VARCHAR(500) NOT NULL' },
    nn: ['from_location_id'],
    uk: [{ cols: ['adjustment_no'] }, { cols: ['stock_adjustment_id', 'adjustment_type'], note: '조정 품목 복합 FK 대상' }],
    checks: [
      ['move', `(adjustment_type = '${AT}.MOVE' AND to_location_id IS NOT NULL AND to_location_id <> from_location_id) OR (adjustment_type <> '${AT}.MOVE' AND to_location_id IS NULL)`, 'IV-104'],
      ['approve', `adjustment_type IN ('${AT}.MOVE','${AT}.GRADE_CHANGE') OR status IN ('STOCK_ADJUSTMENT_STATUS.DRAFT','STOCK_ADJUSTMENT_STATUS.PENDING_APPROVAL','STOCK_ADJUSTMENT_STATUS.CANCELED') OR (approved_by_id IS NOT NULL AND approved_at IS NOT NULL)`, 'IV-106'],
      ['self_approve', "approved_by_id IS NULL OR created_by <> CONCAT('ADMIN:', approved_by_id)", 'IV-107 승인자 ≠ 생성자'],
      ['partner', `(adjustment_type = '${AT}.PARTNER_RETURN') = (partner_id IS NOT NULL)`, 'IV-183'],
    ],
    fks: [
      ['from_location_id', 'stock_location', 'stock_location_id', 'from_location'],
      ['to_location_id', 'stock_location', 'stock_location_id', 'to_location'],
      ['partner_id', 'partner', 'partner_id', 'partner'],
      ADMIN('approved_by_id', 'approved_by'),
    ],
  },
  stock_adjustment_item: {
    cols: { adjustment_type: C(AT, { nn: true }), from_grade_type: C('STOCK_GRADE', { nn: true }), to_grade_type: C('STOCK_GRADE', { nn: false }), adjust_quantity: 'INT NOT NULL' },
    uk: [{ cols: ['stock_adjustment_id', 'sku_id', 'from_grade_type'], note: 'IV-115' }],
    checks: [
      ['to_grade', `(adjustment_type = '${AT}.GRADE_CHANGE' AND to_grade_type IS NOT NULL AND to_grade_type <> from_grade_type) OR (adjustment_type = '${AT}.MOVE' AND to_grade_type = from_grade_type) OR (adjustment_type NOT IN ('${AT}.GRADE_CHANGE','${AT}.MOVE') AND to_grade_type IS NULL)`, 'IV-113'],
      ['qty', `(adjustment_type = '${AT}.STOCKTAKE_DIFF' AND adjust_quantity <> 0) OR (adjustment_type <> '${AT}.STOCKTAKE_DIFF' AND adjust_quantity >= 1)`, 'IV-114'],
      ['hold_source', "from_grade_type <> 'STOCK_GRADE.HOLD' OR source_return_receipt_id IS NOT NULL", 'IV-184'],
      ['source_pair', '(source_return_receipt_id IS NULL) = (source_return_receipt_item_seq IS NULL)'],
    ],
    fks: [
      ['stock_adjustment_id, adjustment_type', 'stock_adjustment', 'stock_adjustment_id, adjustment_type', 'adjustment'],
      ['sku_id', 'sku', 'sku_id', 'sku'],
      ['source_return_receipt_id, source_return_receipt_item_seq', 'return_receipt_item', 'return_receipt_id, return_receipt_item_seq', 'source'],
    ],
  },
};
module.exports = { groups, specs };
