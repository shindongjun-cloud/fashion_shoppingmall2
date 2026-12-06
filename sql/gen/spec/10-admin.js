// 관리자·보안 도메인 8개 (docs/design/reduced/10-admin.md, AD 조건, 원본 유지 조건은 docs/design/10-admin/03-integrity.md)
const { C, G } = require('./h');
const AT = 'ADMIN_TYPE', AS = 'ADMIN_STATUS', NT = 'NOTIFICATION_TYPE';

const groups = {
  ADMIN_TYPE: G('관리자 구분', 'ADMIN', 'STAFF:직원, SYSTEM:시스템'),
  ADMIN_STATUS: G('관리자 상태', 'ADMIN', 'REGISTERED:등록, ACTIVE:사용, LOCKED:잠금, SUSPENDED:정지, LEFT:퇴사'),
  ADMIN_SESSION_STATUS: G('관리자 세션 상태', 'ADMIN', 'ACTIVE:사용, LOGGED_OUT:로그아웃, EXPIRED:만료, FORCE_ENDED:강제 종료'),
  PERMISSION_GROUP: G('권한 묶음', 'ADMIN', 'PRODUCT:상품, ORDER:주문, PAYMENT:결제, DELIVERY:배송, INVENTORY:재고, BENEFIT:혜택, REFUND:환불, AGENT:에이전트, CUSTOMER:고객, ADMIN:관리자'),
  LIMIT_UNIT: G('한도 단위', 'ADMIN', 'NONE:없음, AMOUNT:금액, RATE:할인율, POINT:포인트, COUNT:건수'),
  ROLE_PERMISSION_STATUS: G('역할 권한 상태', 'ADMIN', 'GRANTED:부여, REVOKED:회수'),
  PRIVACY_TARGET_TYPE: G('열람 대상 구분', 'ADMIN', 'CUSTOMER_PRIVACY:고객 개인정보, MEMBER_ADDRESS:회원 배송지 주소록, ORDER_ORDERER:주문자 정보, ORDER_SHIPPING_ADDRESS:주문 배송지, DELIVERY:배송(대리 수령자), RETURN_SHIPMENT:회수(수거지), REFUND:환불(계좌), SEPARATED:분리 보관 정보'),
  ACCESS_REASON_TYPE: G('열람 사유 구분', 'ADMIN', 'INQUIRY:문의 응대, DELIVERY_ISSUE:배송 문제, REFUND:환불 처리, ETC:기타'),
  AUDIT_TARGET_TABLE: G('감사 대상 테이블', 'ADMIN', 'COMMON_CODE:공통 코드, TERMS:약관, CATEGORY:카테고리, SHOP_BUSINESS_INFO:사업자 정보, BUSINESS_CALENDAR:영업일 달력, SHIPPING_FEE_POLICY:배송비 정책, DELIVERY_ZONE:배송 구역, PROMOTION:할인 행사, COUPON_POLICY:쿠폰 정책, CLAIM_REASON:클레임 사유, AGENT_CLIENT:에이전트 클라이언트, ADMIN:관리자, ADMIN_ROLE:관리자 역할, ADMIN_ROLE_PERMISSION:역할 권한, PRODUCT:상품, PRODUCT_PRICE:상품 가격, PRODUCT_INFO_NOTICE:고시 내용, PRODUCT_MEDIA:상품 미디어', { desc: 'T25가 감사 로그를 남기는 테이블 고정 목록(AD-57)' }),
  AUDIT_ACTION_TYPE: G('변경 동작 구분', 'ADMIN', 'CREATE:생성, UPDATE:수정, DELETE:삭제, STATUS_CHANGE:상태 변경'),
  NOTIFICATION_TYPE: G('회원 알림 구분', 'ADMIN', 'DORMANT_NOTICE:휴면 예정, DORMANT:휴면 전환, WITHDRAW_DONE:탈퇴 완료, PASSWORD_CHANGED:비밀번호 변경, NEW_DEVICE_LOGIN:새 기기 로그인, MARKETING_RECONFIRM:마케팅 동의 2년 재확인, PAYMENT_DONE:결제 완료, PAYMENT_EXPIRED:결제 기한 만료, SHIPPED:출고, DELIVERED:배송 완료, CONFIRM_SOON:구매 확정 예정, SOLD_OUT_CANCEL:판매자 품절 취소, CLAIM_RECEIVED:클레임 접수, PICKUP_REGISTERED:회수 접수, RETURN_REJECTED:반품 거절, REFUND_DONE:환불 완료, REFUND_ACCOUNT_REQUEST:계좌 요청, POINT_EXPIRE_SOON:포인트 소멸 예정, REVIEW_REPLIED:리뷰 답변 등록, REVIEW_HIDDEN:리뷰 숨김, AGENT_GRANT_EXPIRE_SOON:위임 만료 예정, AGENT_SUSPENDED:에이전트 정지·해지'),
  NOTIFICATION_CHANNEL_TYPE: G('발송 채널 구분', 'ADMIN', 'EMAIL:이메일, ALIMTALK:알림톡, SMS:문자'),
  NOTIFICATION_STATUS: G('발송 상태', 'ADMIN', 'PENDING:대기, SENT:발송 완료, FAILED:실패'),
};
const ORDER_NT = ['PAYMENT_DONE', 'PAYMENT_EXPIRED', 'SHIPPED', 'DELIVERED', 'CONFIRM_SOON', 'SOLD_OUT_CANCEL', 'CLAIM_RECEIVED', 'PICKUP_REGISTERED', 'RETURN_REJECTED', 'REFUND_DONE', 'REFUND_ACCOUNT_REQUEST'];
const CLAIM_NT = ['CLAIM_RECEIVED', 'PICKUP_REGISTERED', 'RETURN_REJECTED'];
const N = (vs) => vs.map(v => `'${NT}.${v}'`).join(',');

const specs = {
  admin: {
    auto: 'admin_id',
    cols: {
      admin_type: C(AT, { nn: true }), status: C(AS, { def: 'REGISTERED' }),
      system_job_code: 'VARCHAR(50)', login_email: 'VARCHAR(200)', admin_name: 'VARCHAR(100) NOT NULL', department_name: 'VARCHAR(100) NULL',
      fail_count: 'INT NOT NULL DEFAULT 0', suspend_reason: 'VARCHAR(300) NULL', otp_last_used_step: 'BIGINT NULL',
    },
    uk: [{ cols: ['system_job_code'] }, { cols: ['login_email'], note: 'AD-06' }],
    ukNull: ['system_job_code', 'login_email'],
    checks: [
      ['type_pair', `(admin_type = '${AT}.STAFF' AND login_email IS NOT NULL AND system_job_code IS NULL) OR (admin_type = '${AT}.SYSTEM' AND system_job_code IS NOT NULL AND login_email IS NULL)`, 'AD-02'],
      ['staff_active', `admin_type <> '${AT}.STAFF' OR status <> '${AS}.ACTIVE' OR (password_hash IS NOT NULL AND security_pledge_terms_id IS NOT NULL AND security_pledge_agreed_at IS NOT NULL AND otp_secret_encrypted IS NOT NULL AND role_id IS NOT NULL)`, 'AD-03, AD-17'],
      ['system_empty', `admin_type <> '${AT}.SYSTEM' OR (password_hash IS NULL AND security_pledge_terms_id IS NULL AND otp_secret_encrypted IS NULL AND role_id IS NULL AND locked_at IS NULL AND last_login_at IS NULL)`, 'AD-04, AD-41'],
      ['reason', `(status <> '${AS}.SUSPENDED' OR suspend_reason IS NOT NULL) AND (status <> '${AS}.LEFT' OR left_at IS NOT NULL)`, 'AD-08'],
      ['fail', 'fail_count BETWEEN 0 AND 5', 'AD-09'],
      ['temp_password', 'temp_password_expires_at IS NULL OR is_password_reset_required = 1', 'AD-14'],
      ['left_empty', `status <> '${AS}.LEFT' OR (role_id IS NULL AND otp_secret_encrypted IS NULL)`, 'AD-12'],
    ],
    fks: [['role_id', 'admin_role', 'role_id', 'role'], ['security_pledge_terms_id', 'terms', 'terms_id', 'pledge_terms']],
  },
  admin_session: {
    auto: 'admin_session_id',
    cols: { status: C('ADMIN_SESSION_STATUS', { def: 'ACTIVE' }), device_name: 'VARCHAR(200) NULL', ip_masked: 'VARCHAR(50) NULL', is_allowed_ip: 'TINYINT(1) NOT NULL DEFAULT 0' },
    nn: ['admin_id', 'ip_hash', 'last_activity_at', 'expires_at'],
    uk: [{ cols: ['session_token_hash'] }],
    idx: ['admin_id, status'],
    checks: [
      ['expires', 'expires_at <= created_at + INTERVAL 8 HOUR', 'AD-25'],
      ['ended', "status = 'ADMIN_SESSION_STATUS.ACTIVE' OR ended_at IS NOT NULL"],
    ],
    fks: [['admin_id', 'admin', 'admin_id', 'admin']],
  },
  admin_role: {
    auto: 'role_id',
    cols: { status: C('USE_STATUS', { def: 'ACTIVE' }), role_code: 'VARCHAR(30)', role_name: 'VARCHAR(50) NOT NULL', role_description: 'VARCHAR(500) NULL' },
    uk: [{ cols: ['role_code'] }],
    checks: [['code', "REGEXP_LIKE(role_code, '^[A-Z][A-Z0-9_]*$', 'c')"]],
  },
  admin_permission: {
    auto: 'permission_id',
    cols: {
      permission_group_type: C('PERMISSION_GROUP', { nn: true }), limit_unit_type: C('LIMIT_UNIT', { nn: true, def: 'NONE' }), status: C('USE_STATUS', { def: 'ACTIVE' }),
      permission_code: 'VARCHAR(100)', permission_name: 'VARCHAR(100) NOT NULL', permission_description: 'VARCHAR(500) NULL',
    },
    uk: [{ cols: ['permission_code'], note: 'AD-28' }],
    checks: [
      ['code', "REGEXP_LIKE(permission_code, '^[a-z]+(\\\\.[a-z_]+)+$', 'c')", 'AD-28 대상.행위'],
      ['limit', "is_approval_permission = 1 OR limit_unit_type = 'LIMIT_UNIT.NONE'", 'AD-29'],
    ],
  },
  admin_role_permission: {
    cols: { status: C('ROLE_PERMISSION_STATUS', { def: 'GRANTED' }), limit_value: 'DECIMAL(15,2) NULL' },
    checks: [['limit', 'limit_value IS NULL OR limit_value > 0']],
    fks: [['role_id', 'admin_role', 'role_id', 'role'], ['permission_id', 'admin_permission', 'permission_id', 'permission']],
  },
  privacy_access_log: {
    auto: 'privacy_access_id',
    cols: {
      target_type: C('PRIVACY_TARGET_TYPE', { nn: true }), access_reason_type: C('ACCESS_REASON_TYPE', { nn: true }),
      target_ref_text: 'VARCHAR(200) NOT NULL', accessed_fields_text: 'VARCHAR(300) NOT NULL', access_reason_detail: 'VARCHAR(500) NULL', ip_masked: 'VARCHAR(50) NOT NULL',
    },
    nn: ['admin_id', 'admin_session_id', 'ip_hash'],
    idx: ['admin_id, created_at', 'target_customer_id'],
    checks: [['etc_detail', "access_reason_type <> 'ACCESS_REASON_TYPE.ETC' OR access_reason_detail IS NOT NULL", 'AD-47']],
    fks: [['admin_id', 'admin', 'admin_id', 'admin'], ['admin_session_id', 'admin_session', 'admin_session_id', 'session'], ['target_customer_id', 'customer', 'customer_id', 'customer']],
  },
  audit_log: {
    auto: 'audit_log_id',
    cols: {
      target_table: C('AUDIT_TARGET_TABLE', { nn: true }), action_type: C('AUDIT_ACTION_TYPE', { nn: true }),
      target_key_text: 'VARCHAR(200) NOT NULL', before_value_json: 'JSON NULL', after_value_json: 'JSON NULL', change_reason: 'VARCHAR(500) NULL', ip_masked: 'VARCHAR(50) NULL',
    },
    nn: ['admin_id'],
    idx: ['target_table, target_key_text', 'admin_id, created_at'],
    checks: [['values', "(action_type <> 'AUDIT_ACTION_TYPE.CREATE' OR before_value_json IS NULL) AND (action_type <> 'AUDIT_ACTION_TYPE.DELETE' OR after_value_json IS NULL)", 'AD-59']],
    fks: [['admin_id', 'admin', 'admin_id', 'admin'], ['admin_session_id', 'admin_session', 'admin_session_id', 'session']],
  },
  member_notification: {
    auto: 'member_notification_id',
    cols: {
      notification_type: C(NT, { nn: true }), channel_type: C('NOTIFICATION_CHANNEL_TYPE', { nn: true }), status: C('NOTIFICATION_STATUS', { def: 'PENDING' }),
      recipient_masked: 'VARCHAR(200) NOT NULL', template_code: 'VARCHAR(50) NOT NULL', template_version: 'INT NOT NULL DEFAULT 1',
      related_target_text: 'VARCHAR(200) NULL', provider_message_id: 'VARCHAR(100) NULL', fail_reason: 'VARCHAR(500) NULL',
    },
    nn: ['customer_id'],
    uk: [{ cols: [`(CASE WHEN notification_type = '${NT}.POINT_EXPIRE_SOON' THEN customer_id END)`, `(CASE WHEN notification_type = '${NT}.POINT_EXPIRE_SOON' THEN notice_base_date END)`], note: 'AD-76 소멸 예정 알림은 한 번만' },
      // V26: 구매 확정 예정 알림은 주문·기준일마다 한 번만
      { cols: [`(CASE WHEN notification_type = '${NT}.CONFIRM_SOON' THEN order_id END)`, `(CASE WHEN notification_type = '${NT}.CONFIRM_SOON' THEN notice_base_date END)`], note: 'O-140 확정 예정 알림은 한 번만' }],
    ukOk: ['notice_base_date', 'order_id'],
    idx: ['customer_id, created_at', 'order_id', 'claim_id'],
    checks: [
      ['state', "(status <> 'NOTIFICATION_STATUS.SENT' OR sent_at IS NOT NULL) AND (status <> 'NOTIFICATION_STATUS.FAILED' OR fail_reason IS NOT NULL)", 'AD-62'],
      ['order', `notification_type NOT IN (${N(ORDER_NT)}) OR order_id IS NOT NULL`],
      ['claim', `notification_type NOT IN (${N(CLAIM_NT)}) OR claim_id IS NOT NULL`, 'AD-76'],
      ['item', 'order_item_seq IS NULL OR order_id IS NOT NULL', 'AD-76'],
      ['point_date', `notification_type <> '${NT}.POINT_EXPIRE_SOON' OR notice_base_date IS NOT NULL`, 'AD-76'],
    ],
    fks: [
      ['customer_id', 'customer', 'customer_id', 'customer'],
      ['order_id', 'orders', 'order_id', 'orders'],
      ['order_id, order_item_seq', 'order_item', 'order_id, order_item_seq', 'order_item'],
      ['claim_id, order_id', 'claim', 'claim_id, order_id', 'claim'],
    ],
  },
};
module.exports = { groups, specs };
