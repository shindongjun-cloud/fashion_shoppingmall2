// 배송 도메인 5개 (docs/design/reduced/05-delivery.md, DL 조건, 원본 유지 조건은 docs/design/05-delivery/03-integrity.md)
const { C, G } = require('./h');
const DS = 'DELIVERY_STATUS', RS = 'RETURN_SHIPMENT_STATUS', RT = 'RETURN_SHIPMENT_TYPE';

const groups = {
  CARRIER: G('택배사', 'DELIVERY', 'CJ:CJ대한통운, HANJIN:한진택배, LOTTE:롯데택배, LOGEN:로젠택배, POST:우체국택배', { manage: 'OPERATION', desc: '조회 주소·코드는 실제 계약 택배사 자료와 대조(검증 필요)' }),
  DELIVERY_ZONE_TYPE: G('배송 구역 구분', 'DELIVERY', 'JEJU:제주, REMOTE:도서산간, UNAVAILABLE:배송 불가'),
  DELIVERY_TYPE: G('배송·출고 구분', 'DELIVERY', 'NORMAL:일반, RESEND:재발송, EXCHANGE:교환, RETURN_BOUNCE:반품 반송', { desc: '배송 구분 = 출고 구분(DL-151)' }),
  DELIVERY_STATUS: G('배송 상태', 'DELIVERY', 'WAITING:배송 대기, PICKED_UP:집하 완료, IN_TRANSIT:이동 중, OUT_FOR_DELIVERY:배송 출발, DELIVERED:배송 완료, BOUNCED:반송, LOST:분실, CANCELED:배송 취소'),
  DELIVERY_SOURCE_TYPE: G('배송 근거 구분', 'DELIVERY', 'CARRIER_QUERY:업체 조회, ADMIN_INPUT:관리자 입력, CUSTOMER_CONFIRM:고객 확인'),
  DELIVERED_PLACE_TYPE: G('수령 장소 구분', 'DELIVERY', 'SELF:본인, DOOR:문 앞, SECURITY:경비실, LOCKER:택배함, PROXY:대리 수령'),
  RETURN_SHIPMENT_TYPE: G('회수 구분', 'DELIVERY', 'RETURN_PICKUP:반품 수거, EXCHANGE_PICKUP:교환 수거, MISDELIVERY_PICKUP:오배송 회수, BOUNCE:반송, UNREQUESTED_RETURN:신청 없는 반품'),
  PICKUP_REQUEST_TYPE: G('회수 접수 방식 구분', 'DELIVERY', 'EASY_PICKUP:간편 수거, ADMIN_MANUAL:관리자 수동, CUSTOMER_SEND:고객 직접 발송'),
  PICKUP_PLACE_TYPE: G('회수 장소 구분', 'DELIVERY', 'DOOR:문 앞, SECURITY:경비실, HAND_OVER:직접 전달'),
  BOUNCE_REASON_TYPE: G('반송 사유 구분', 'DELIVERY', 'REFUSED:수취 거부, UNKNOWN_ADDRESS:주소 불명, LONG_ABSENCE:장기 부재'),
  RETURN_SHIPMENT_STATUS: G('회수 상태', 'DELIVERY', 'WAITING:접수 대기, REGISTERED:접수 완료, PICKED_UP:수거 완료, IN_TRANSIT:이동 중, ARRIVED:도착, CANCELED:접수 취소, FAILED:회수 실패'),
};

const specs = {
  shipping_fee_policy: {
    cols: {
      status: C('VERSION_STATUS', { def: 'DRAFT' }),
      base_shipping_fee: 'BIGINT NOT NULL', free_shipping_threshold_amount: 'BIGINT NOT NULL', jeju_surcharge_fee: 'BIGINT NOT NULL', remote_surcharge_fee: 'BIGINT NOT NULL',
      return_one_way_fee: 'BIGINT NOT NULL', exchange_round_trip_fee: 'BIGINT NOT NULL', bounce_back_fee: 'BIGINT NOT NULL', size_exchange_free_count: 'INT NOT NULL DEFAULT 1', change_reason: 'VARCHAR(300) NULL',
    },
    checks: [
      ['amounts', 'base_shipping_fee >= 0 AND free_shipping_threshold_amount >= 0 AND jeju_surcharge_fee >= 0 AND remote_surcharge_fee >= 0 AND return_one_way_fee >= 0 AND exchange_round_trip_fee >= 0 AND bounce_back_fee >= 0', 'DL-13'],
      ['free_exchange', 'size_exchange_free_count BETWEEN 0 AND 3', 'DL-14'],
    ],
  },
  delivery_zone: {
    cols: { zone_type: C('DELIVERY_ZONE_TYPE', { nn: true }), zip_code_from: 'CHAR(5) NOT NULL', zip_code_to: 'CHAR(5) NOT NULL', zone_name: 'VARCHAR(100) NOT NULL' },
    idx: ['zip_code_from, zip_code_to'],
    checks: [['zip', "REGEXP_LIKE(zip_code_from, '^[0-9]{5}$') AND REGEXP_LIKE(zip_code_to, '^[0-9]{5}$') AND zip_code_from <= zip_code_to", 'DL-17']],
    fks: [['policy_start_at', 'shipping_fee_policy', 'start_at', 'policy']],
  },
  delivery: {
    auto: 'delivery_id',
    cols: {
      delivery_type: C('DELIVERY_TYPE', { nn: true }), carrier_code: C('CARRIER', { nn: false }), status: C(DS, { def: 'WAITING' }),
      delivered_evidence_type: C('DELIVERY_SOURCE_TYPE', { nn: false }), delivered_place_type: C('DELIVERED_PLACE_TYPE', { nn: false }),
      delivery_no: 'VARCHAR(30)', address_version: 'INT UNSIGNED NOT NULL', tracking_no: 'VARCHAR(30)', delivered_photo_url: 'VARCHAR(1000) NULL', cancel_reason: 'VARCHAR(300) NULL',
    },
    nn: ['order_id', 'shipment_id'],
    uk: [{ cols: ['delivery_no'] }, { cols: ['shipment_id'], note: '출고 1 : 배송 1' }, { cols: ['carrier_code', 'tracking_no'], note: 'DL-86' }, { cols: ['delivery_id', 'order_id'], note: '메모·회수 복합 FK 대상' }],
    ukNull: ['carrier_code', 'tracking_no'],
    idx: ['order_id', 'status'],
    checks: [
      ['original', "(delivery_type IN ('DELIVERY_TYPE.NORMAL','DELIVERY_TYPE.RETURN_BOUNCE') AND original_delivery_id IS NULL) OR (delivery_type IN ('DELIVERY_TYPE.RESEND','DELIVERY_TYPE.EXCHANGE') AND original_delivery_id IS NOT NULL)", 'DL-38 (반품 반송은 원래 배송 없음으로 봄)'],
      ['delivered', `(status = '${DS}.DELIVERED') = (delivered_at IS NOT NULL AND delivered_evidence_type IS NOT NULL)`, 'DL-44'],
      ['order_time', 'picked_up_at IS NULL OR delivered_at IS NULL OR picked_up_at <= delivered_at', 'DL-45'],
      ['place_photo', `(delivered_place_type IS NULL AND delivered_photo_url IS NULL) OR status = '${DS}.DELIVERED'`, 'DL-51'],
      ['photo_https', "delivered_photo_url IS NULL OR delivered_photo_url LIKE 'https://%'", 'DL-51'],
      ['not_received', 'not_received_reported_at IS NULL OR (picked_up_at IS NOT NULL AND not_received_reported_at >= picked_up_at)', 'DL-52'],
      ['cancel_reason', `status <> '${DS}.CANCELED' OR cancel_reason IS NOT NULL`, 'DL-54'],
      ['tracking', "tracking_no IS NULL OR REGEXP_LIKE(tracking_no, '^[0-9-]{8,30}$')", 'DL-90'],
      ['carrier_pair', '(carrier_code IS NULL) = (tracking_no IS NULL)'],
    ],
    fks: [
      ['order_id', 'orders', 'order_id', 'orders'],
      ['order_id, address_version', 'order_shipping_address', 'order_id, address_version', 'address'],
      ['original_delivery_id, order_id', 'delivery', 'delivery_id, order_id', 'original'],
      ['shipment_id', 'shipment', 'shipment_id', 'shipment'],
    ],
  },
  delivery_status_history: {
    cols: {
      before_status: C(DS, { nn: false }), after_status: C(DS, { nn: true }), changed_by_type: C('ACTOR_TYPE', { nn: true, only: ['CUSTOMER', 'ADMIN', 'SYSTEM'] }),
      change_source_type: C('DELIVERY_SOURCE_TYPE', { nn: true }), change_reason: 'VARCHAR(500) NULL',
    },
    nn: ['changed_at'],
    checks: [['admin_reason', "changed_by_type <> 'ACTOR_TYPE.ADMIN' OR change_reason IS NOT NULL"]],
    fks: [['delivery_id', 'delivery', 'delivery_id', 'delivery']],
  },
  return_shipment: {
    auto: 'return_shipment_id',
    cols: {
      return_type: C(RT, { nn: true }), pickup_request_type: C('PICKUP_REQUEST_TYPE', { nn: true }), pickup_place_type: C('PICKUP_PLACE_TYPE', { nn: false }),
      bounce_reason_type: C('BOUNCE_REASON_TYPE', { nn: false }), carrier_code: C('CARRIER', { nn: false }), status: C(RS, { def: 'WAITING' }),
      return_shipment_no: 'VARCHAR(30)', pickup_request_key: 'VARCHAR(100)', pickup_zip_code: 'CHAR(5) NULL', tracking_no: 'VARCHAR(30)',
      pickup_fail_count: 'INT NOT NULL DEFAULT 0', last_pickup_fail_reason: 'VARCHAR(300) NULL',
    },
    uk: [{ cols: ['return_shipment_no'] }, { cols: ['pickup_request_key'], note: 'DL-64' }, { cols: ['carrier_code', 'tracking_no'], note: 'DL-86' }, { cols: ['return_shipment_id', 'order_id'], note: '메모·클레임 복합 FK 대상' }],
    ukNull: ['pickup_request_key', 'carrier_code', 'tracking_no', 'order_id'],   // 신청 없는 반품은 주문ID가 처음에 비어요(V42, 2026-12-23)
    idx: ['order_id', 'status'],
    checks: [
      ['request_key', "pickup_request_type <> 'PICKUP_REQUEST_TYPE.EASY_PICKUP' OR pickup_request_key IS NOT NULL", 'DL-64'],
      ['order', `order_id IS NOT NULL OR return_type = '${RT}.UNREQUESTED_RETURN'`, 'DL-65'],
      ['bounce', `return_type <> '${RT}.BOUNCE' OR (original_delivery_id IS NOT NULL AND bounce_reason_type IS NOT NULL)`, 'DL-67'],
      ['bounce_only', `bounce_reason_type IS NULL OR return_type = '${RT}.BOUNCE'`],
      ['pickup_info', `return_type NOT IN ('${RT}.RETURN_PICKUP','${RT}.EXCHANGE_PICKUP','${RT}.MISDELIVERY_PICKUP') OR pickup_info_destroyed_at IS NOT NULL OR (pickup_name_encrypted IS NOT NULL AND pickup_address_encrypted IS NOT NULL AND pickup_phone_encrypted IS NOT NULL)`, 'DL-69'],
      ['place', `pickup_place_type IS NULL OR (return_type <> '${RT}.BOUNCE' AND pickup_request_type <> 'PICKUP_REQUEST_TYPE.CUSTOMER_SEND')`, '반송·직접 발송은 회수 장소 없음'],
      ['zip', "pickup_zip_code IS NULL OR REGEXP_LIKE(pickup_zip_code, '^[0-9]{5}$')", 'DL-70'],
      ['time_order', `(registered_at IS NULL OR picked_up_at IS NULL OR registered_at <= picked_up_at) AND (picked_up_at IS NULL OR arrived_at IS NULL OR picked_up_at <= arrived_at) AND (status <> '${RS}.ARRIVED' OR arrived_at IS NOT NULL)`, 'DL-72'],
      ['fail_count', 'pickup_fail_count >= 0 AND (last_pickup_fail_reason IS NULL OR pickup_fail_count >= 1)', 'DL-73'],
      ['linked', `order_linked_at IS NULL OR (return_type = '${RT}.UNREQUESTED_RETURN' AND order_id IS NOT NULL)`, 'DL-75'],
      ['entrance', 'picked_up_at IS NULL OR entrance_access_encrypted IS NULL', 'DL-77 출입 정보는 수거 즉시 파기'],
      ['destroyed', 'pickup_info_destroyed_at IS NULL OR (pickup_name_encrypted IS NULL AND pickup_address_encrypted IS NULL AND pickup_detail_address_encrypted IS NULL AND pickup_phone_encrypted IS NULL AND entrance_access_encrypted IS NULL)', 'DL-77'],
      ['tracking', "tracking_no IS NULL OR REGEXP_LIKE(tracking_no, '^[0-9-]{8,30}$')", 'DL-90'],
    ],
    fks: [['order_id', 'orders', 'order_id', 'orders'], ['original_delivery_id, order_id', 'delivery', 'delivery_id, order_id', 'original']],
  },
};
module.exports = { groups, specs };
