// 고객 도메인 12개 (docs/design/reduced/01-customer.md, C 조건)
const { C, G, V } = require('./h');
const MS = 'MEMBER_STATUS';

const groups = {
  CUSTOMER_TYPE: G('고객 구분', 'CUSTOMER', 'MEMBER:회원, GUEST:비회원'),
  MEMBER_STATUS: G('회원 상태', 'CUSTOMER', 'ACTIVE:정상, SUSPENDED:정지, WITHDRAW_REQUESTED:탈퇴 요청, WITHDRAWN:탈퇴'),
  GUEST_STATUS: G('비회원 상태', 'CUSTOMER', 'ACTIVE:사용, CLAIMED:회원 연결됨, DESTROYED:개인정보 파기'),
  PRIVACY_STATUS: G('개인정보 상태', 'CUSTOMER', 'KEPT:보관, DESTROYED:파기'),
  LOGIN_METHOD_TYPE: G('로그인 수단 구분', 'CUSTOMER', 'OWN:자체, KAKAO:카카오, NAVER:네이버, GOOGLE:구글'),
  LOGIN_METHOD_STATUS: G('로그인 수단 상태', 'CUSTOMER', 'ACTIVE:사용, LOCKED:잠금'),
  SESSION_TYPE: G('세션 구분', 'CUSTOMER', 'LOGIN:로그인, GUEST_CHECKOUT:비회원 결제, GUEST_LOOKUP:비회원 조회'),
  SESSION_STATUS: G('세션 상태', 'CUSTOMER', 'ACTIVE:사용, ENDED:종료, REVOKED:강제 종료'),
  TERMS_TYPE: G('약관 구분', 'CUSTOMER', 'SERVICE:이용약관, PRIVACY:개인정보 수집·이용, GUEST_PRIVACY:비회원 개인정보, MARKETING:마케팅 수신, PURCHASE:구매 조건, AGENT:에이전트 이용 약관, ADMIN_PLEDGE:관리자 보안 서약'),
  TERMS_STATUS: G('약관 상태', 'CUSTOMER', 'DRAFT:작성 중, FINAL:확정'),
  CONSENT_ACTION_TYPE: G('동의 행위 구분', 'CUSTOMER', 'AGREE:동의, WITHDRAW:철회'),
  VERIFICATION_PURPOSE_TYPE: G('이메일 인증 목적 구분', 'CUSTOMER', 'SIGNUP:가입, PASSWORD_RESET:비밀번호 재설정, EMAIL_CHANGE:이메일 변경'),
  EMAIL_VERIFICATION_STATUS: G('이메일 인증 상태', 'CUSTOMER', 'PENDING:대기, DONE:완료, INVALID:무효'),
  MEMBER_STATUS_REASON_TYPE: G('회원 상태 변경 사유 구분', 'CUSTOMER', 'SIGNUP:가입, SELF_REQUEST:본인 신청, ABUSE:부정 이용, ADMIN_RELEASE:관리자 해제, WITHDRAW_CANCEL:탈퇴 철회, WITHDRAW_DONE:탈퇴 완료'),
  WITHDRAW_REASON_TYPE: G('탈퇴 사유 구분', 'CUSTOMER', 'PRODUCT:상품 불만, DELIVERY:배송 불만, LOW_USE:이용 빈도 낮음, PRIVACY:개인정보 우려, ETC:기타', { manage: 'OPERATION' }),
  WITHDRAWAL_STATUS: G('회원 탈퇴 상태', 'CUSTOMER', 'HOLD:보류, GRACE:유예, DONE:완료, CANCELED:철회'),
};

const specs = {
  customer: {
    auto: 'customer_id',
    cols: { customer_type: C('CUSTOMER_TYPE', { nn: true }) },
    uk: [{ cols: ['customer_id', 'customer_type'], note: 'C-01 복합 FK 대상' }],
  },
  member: {
    cols: { status: C(MS, { def: 'ACTIVE' }), pg_customer_key: 'CHAR(36) NOT NULL' },
    uk: [{ cols: ['pg_customer_key'], note: 'C-81' }],
    checks: [
      ['pg_key_uuid', "REGEXP_LIKE(pg_customer_key, '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$', 'c')", 'C-81'],
      ['pg_key_not_id', 'pg_customer_key <> CAST(member_id AS CHAR)', 'C-81'],
    ],
    fks: [['member_id', 'customer', 'customer_id', 'customer']],
  },
  guest: {
    cols: { status: C('GUEST_STATUS', { def: 'ACTIVE' }), lookup_fail_count: 'INT NOT NULL DEFAULT 0' },
    nn: ['lookup_password_hash'],
    checks: [
      ['fail_range', 'lookup_fail_count BETWEEN 0 AND 5', 'C-10'],
      ['locked', 'lookup_fail_count < 5 OR lookup_locked_at IS NOT NULL', 'C-10'],
      ['claimed_pair', '(claimed_member_id IS NULL) = (claimed_at IS NULL)', 'C-08'],
      ['claimed_status', `status <> ${V('GUEST_STATUS', 'CLAIMED')} OR claimed_member_id IS NOT NULL`, 'C-08'],
    ],
    idx: ['destroy_scheduled_at'],
    fks: [['guest_id', 'customer', 'customer_id', 'customer'], ['claimed_member_id', 'member', 'member_id', 'claimed_member']],
  },
  customer_privacy: {
    cols: {
      customer_type: C('CUSTOMER_TYPE', { nn: true }), status: C('PRIVACY_STATUS', { def: 'KEPT' }),
      birth_month_day: 'CHAR(4)', name_masked: 'VARCHAR(50)', phone_masked: 'VARCHAR(20)', email_masked: 'VARCHAR(100)',
    },
    uk: [{ cols: `((CASE WHEN customer_type = 'CUSTOMER_TYPE.MEMBER' AND status = 'PRIVACY_STATUS.KEPT' THEN email_hash END))`, note: 'C-96 회원·보관 행만 이메일 중복 금지' }],
    ukOk: [],
    idx: ['phone_hash', 'email_hash'],
    checks: [
      ['member_required', `NOT (customer_type = 'CUSTOMER_TYPE.MEMBER' AND status = 'PRIVACY_STATUS.KEPT') OR (name_encrypted IS NOT NULL AND birth_date_encrypted IS NOT NULL AND birth_month_day IS NOT NULL AND phone_encrypted IS NOT NULL AND email_encrypted IS NOT NULL)`, 'C-12'],
      ['guest_no_birth', `customer_type <> 'CUSTOMER_TYPE.GUEST' OR (birth_date_encrypted IS NULL AND birth_month_day IS NULL)`, 'C-13'],
      ['guest_required', `NOT (customer_type = 'CUSTOMER_TYPE.GUEST' AND status = 'PRIVACY_STATUS.KEPT') OR (name_encrypted IS NOT NULL AND phone_encrypted IS NOT NULL AND email_encrypted IS NOT NULL)`, 'C-13'],
      ['destroyed', `(status = 'PRIVACY_STATUS.KEPT' AND destroyed_at IS NULL) OR (status = 'PRIVACY_STATUS.DESTROYED' AND destroyed_at IS NOT NULL AND name_encrypted IS NULL AND name_masked IS NULL AND birth_date_encrypted IS NULL AND birth_month_day IS NULL AND phone_encrypted IS NULL AND phone_hash IS NULL AND phone_masked IS NULL AND email_encrypted IS NULL AND email_hash IS NULL AND email_masked IS NULL)`, 'C-15'],
      ['month_day', "birth_month_day IS NULL OR (REGEXP_LIKE(birth_month_day, '^(0[1-9]|1[0-2])(0[1-9]|[12][0-9]|3[01])$') AND birth_month_day NOT IN ('0230','0231','0431','0631','0931','1131'))", 'C-16'],
    ],
    fks: [['customer_id, customer_type', 'customer', 'customer_id, customer_type', 'customer']],
  },
  login_method: {
    auto: 'login_method_id',
    cols: {
      login_method_type: C('LOGIN_METHOD_TYPE', { nn: true }), status: C('LOGIN_METHOD_STATUS', { def: 'ACTIVE' }),
      provider_account_id: 'VARCHAR(100)', login_id: 'VARCHAR(16)', fail_count: 'INT NOT NULL DEFAULT 0',
    },
    nn: ['member_id'],
    uk: [{ cols: ['member_id', 'login_method_type'], note: 'C-29' }, { cols: ['login_method_type', 'provider_account_id'], note: 'C-24' }, { cols: ['login_id'], note: 'C-23' }],
    ukNull: ['provider_account_id', 'login_id'],
    checks: [
      ['own_or_social', `(login_method_type = 'LOGIN_METHOD_TYPE.OWN' AND login_id IS NOT NULL AND password_hash IS NOT NULL AND provider_account_id IS NULL) OR (login_method_type <> 'LOGIN_METHOD_TYPE.OWN' AND login_id IS NULL AND password_hash IS NULL AND provider_account_id IS NOT NULL)`, 'C-22'],
      ['login_id', "login_id IS NULL OR REGEXP_LIKE(login_id, '^[a-z][a-z0-9]{3,15}$', 'c')", 'C-23, C-25'],
      ['pw_format', "password_hash IS NULL OR REGEXP_LIKE(password_hash, '^([$]2[aby][$]|[$]argon2(id|i|d)[$])', 'c')", 'C-26'],
      ['fail_range', 'fail_count BETWEEN 0 AND 10', 'C-27'],
      ['locked', `status <> 'LOGIN_METHOD_STATUS.LOCKED' OR (fail_count = 10 AND login_method_type = 'LOGIN_METHOD_TYPE.OWN')`, 'C-27'],
    ],
    fks: [['member_id', 'member', 'member_id', 'member']],
  },
  session: {
    auto: 'session_id',
    cols: {
      customer_type: C('CUSTOMER_TYPE', { nn: true }), session_type: C('SESSION_TYPE', { nn: true }),
      login_method_type: C('LOGIN_METHOD_TYPE', { nn: false }), status: C('SESSION_STATUS', { def: 'ACTIVE' }),
    },
    nn: ['customer_id', 'session_token_hash', 'expires_at'],
    uk: [{ cols: ['session_token_hash'], note: 'C-66' }],
    idx: ['customer_id, status', 'expires_at'],
    checks: [
      ['login_member', `session_type <> 'SESSION_TYPE.LOGIN' OR (customer_type = 'CUSTOMER_TYPE.MEMBER' AND login_method_type IS NOT NULL)`, 'C-30 로그인 세션은 회원만, 수단 필수'],
      ['guest_session', `session_type = 'SESSION_TYPE.LOGIN' OR (is_remember_login = 0 AND login_method_type IS NULL)`],
      ['expires_after', 'expires_at > created_at', 'C-30'],
      ['expires_limit', `(session_type = 'SESSION_TYPE.LOGIN' AND is_remember_login = 1 AND expires_at <= updated_at + INTERVAL 30 DAY) OR (session_type = 'SESSION_TYPE.LOGIN' AND is_remember_login = 0 AND expires_at <= created_at + INTERVAL 12 HOUR) OR (session_type = 'SESSION_TYPE.GUEST_CHECKOUT' AND expires_at <= created_at + INTERVAL 60 MINUTE) OR (session_type = 'SESSION_TYPE.GUEST_LOOKUP' AND expires_at <= created_at + INTERVAL 30 MINUTE)`, 'C-30, C-67'],
    ],
    fks: [['customer_id, customer_type', 'customer', 'customer_id, customer_type', 'customer']],
  },
  member_address: {
    cols: { zip_code: 'CHAR(5)', address_alias: 'VARCHAR(30)', road_address: 'VARCHAR(300)' },
    nn: ['recipient_name_encrypted', 'recipient_phone_encrypted', 'zip_code', 'road_address', 'detail_address_encrypted'],
    uk: [{ cols: `((CASE WHEN is_default = 1 THEN member_id END))`, note: 'C-39 기본 배송지 1개' }],
    checks: [['zip', "REGEXP_LIKE(zip_code, '^[0-9]{5}$')", 'C-40'], ['seq', 'address_seq BETWEEN 1 AND 20', 'C-38 (최대 20개는 앱)']],
    fks: [['member_id', 'member', 'member_id', 'member']],
  },
  terms: {
    auto: 'terms_id',
    cols: { terms_type: C('TERMS_TYPE', { nn: true }), status: C('TERMS_STATUS', { def: 'DRAFT' }), terms_version: 'VARCHAR(10) NOT NULL', terms_title: 'VARCHAR(200) NOT NULL', terms_content: 'MEDIUMTEXT NOT NULL' },
    nn: ['start_at'],
    uk: [{ cols: ['terms_type', 'terms_version'] }, { cols: ['terms_type', 'start_at'], note: 'C-60' }],
  },
  customer_consent: {
    auto: 'consent_id',
    cols: { consent_action_type: C('CONSENT_ACTION_TYPE', { nn: true }) },
    nn: ['customer_id', 'terms_id'],
    idx: ['customer_id, terms_id'],
    fks: [['customer_id', 'customer', 'customer_id', 'customer'], ['terms_id', 'terms', 'terms_id', 'terms']],
  },
  email_verification: {
    auto: 'email_verification_id',
    cols: { verification_purpose_type: C('VERIFICATION_PURPOSE_TYPE', { nn: true }), status: C('EMAIL_VERIFICATION_STATUS', { def: 'PENDING' }), fail_count: 'INT NOT NULL DEFAULT 0' },
    nn: ['email_hash', 'code_hash', 'expires_at'],
    uk: [{ cols: ["(CASE WHEN status = 'EMAIL_VERIFICATION_STATUS.PENDING' THEN email_hash END)", "(CASE WHEN status = 'EMAIL_VERIFICATION_STATUS.PENDING' THEN verification_purpose_type END)"], note: 'C-94 대기 인증은 (이메일, 목적)당 1개' }],
    idx: ['member_id', 'created_at'],
    checks: [
      ['member_required', `verification_purpose_type = 'VERIFICATION_PURPOSE_TYPE.SIGNUP' OR member_id IS NOT NULL`, 'C-92'],
      ['signup_done', `NOT (verification_purpose_type = 'VERIFICATION_PURPOSE_TYPE.SIGNUP' AND status = 'EMAIL_VERIFICATION_STATUS.DONE') OR member_id IS NOT NULL`, 'C-92'],
      ['fail_range', `fail_count BETWEEN 0 AND 5 AND (fail_count < 5 OR status = 'EMAIL_VERIFICATION_STATUS.INVALID')`, 'C-94'],
      ['expires', 'expires_at > created_at AND expires_at <= created_at + INTERVAL 10 MINUTE', 'C-94'],
    ],
    fks: [['member_id', 'member', 'member_id', 'member']],
  },
  member_status_history: {
    cols: {
      before_status: C(MS, { nn: false }), after_status: C(MS, { nn: true }),
      change_reason_type: C('MEMBER_STATUS_REASON_TYPE', { nn: true }),
      changed_by_type: C('ACTOR_TYPE', { nn: true, only: ['CUSTOMER', 'ADMIN', 'SYSTEM'] }),
    },
    checks: [
      ['allowed_pair', `(before_status IS NULL AND after_status = 'MEMBER_STATUS.ACTIVE') OR (before_status = 'MEMBER_STATUS.ACTIVE' AND after_status IN ('MEMBER_STATUS.SUSPENDED','MEMBER_STATUS.WITHDRAW_REQUESTED')) OR (before_status = 'MEMBER_STATUS.SUSPENDED' AND after_status = 'MEMBER_STATUS.ACTIVE') OR (before_status = 'MEMBER_STATUS.WITHDRAW_REQUESTED' AND after_status IN ('MEMBER_STATUS.ACTIVE','MEMBER_STATUS.WITHDRAWN'))`, 'C-03, C-88'],
      ['suspend_reason', `after_status <> 'MEMBER_STATUS.SUSPENDED' OR change_reason IS NOT NULL`, 'C-45'],
      ['actor_id', `(changed_by_type IN ('ACTOR_TYPE.CUSTOMER','ACTOR_TYPE.ADMIN') AND changed_by_id IS NOT NULL) OR (changed_by_type = 'ACTOR_TYPE.SYSTEM' AND changed_by_id IS NULL)`, 'C-46'],
    ],
    fks: [['member_id', 'member', 'member_id', 'member']],
  },
  member_withdrawal: {
    auto: 'withdrawal_id',
    cols: { withdraw_reason_type: C('WITHDRAW_REASON_TYPE', { nn: true }), status: C('WITHDRAWAL_STATUS', { nn: true }) },
    nn: ['member_id'],
    uk: [{ cols: `((CASE WHEN status IN ('WITHDRAWAL_STATUS.HOLD','WITHDRAWAL_STATUS.GRACE') THEN member_id END))`, note: 'C-47 진행 중 탈퇴 1건' }],
    idx: ['member_id', 'rejoin_email_hash', 'rejoin_login_key_hash', 'grace_end_at'],
    checks: [
      ['etc_reason', `withdraw_reason_type <> 'WITHDRAW_REASON_TYPE.ETC' OR withdraw_reason IS NOT NULL`],
      ['hold_reason', `status <> 'WITHDRAWAL_STATUS.HOLD' OR hold_reason IS NOT NULL`, 'C-49'],
      ['grace_end', `status NOT IN ('WITHDRAWAL_STATUS.GRACE','WITHDRAWAL_STATUS.DONE') OR grace_end_at IS NOT NULL`, 'C-49'],
      ['rejoin', `status <> 'WITHDRAWAL_STATUS.DONE' OR rejoin_check_end_at IS NOT NULL`, 'C-36'],
    ],
    fks: [['member_id', 'member', 'member_id', 'member']],
  },
};
module.exports = { groups, specs };
