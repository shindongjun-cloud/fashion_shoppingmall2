// sql/ddl/91_triggers.sql 만들기
//   손으로 쓴 트리거(sql/gen/triggers/*.sql) + 감사 로그 트리거 T25(이 파일이 칸 목록으로 만듦)
// 사용: node sql/gen/build-triggers.js
const fs = require('fs');
const path = require('path');
const tables = require('./tables.json');

// T25 감사 대상(AD-57): [감사 대상 코드, 테이블, 동작, 변경 사유 필수 여부, 무시할 칸]
const SYS = ['created_at', 'created_by', 'updated_at', 'updated_by'];
const TARGETS = [
  ['COMMON_CODE', 'common_code', 'UD', true, []],            // 설정 값 변경은 사유 필수(X-41). 처음 넣는 코드 데이터는 감사하지 않음
  ['TERMS', 'terms', 'IUD', false, []],
  ['CATEGORY', 'category', 'IUD', false, []],
  ['SHOP_BUSINESS_INFO', 'shop_business_info', 'IUD', false, []],
  ['BUSINESS_CALENDAR', 'business_calendar', 'IUD', false, []],
  ['SHIPPING_FEE_POLICY', 'shipping_fee_policy', 'IUD', false, []],
  ['DELIVERY_ZONE', 'delivery_zone', 'IUD', false, []],
  ['PROMOTION', 'promotion', 'IUD', false, []],
  ['COUPON_POLICY', 'coupon_policy', 'IUD', false, ['live_issue_purpose_key']],
  ['CLAIM_REASON', 'claim_reason', 'IUD', false, []],
  ['AGENT_CLIENT', 'agent_client', 'IUD', false, []],
  ['ADMIN', 'admin', 'IUD', false, ['fail_count', 'last_login_at', 'locked_at']], // 로그인 실패·성공 기록은 감사 대상이 아님
  ['ADMIN_ROLE', 'admin_role', 'IUD', true, []],
  ['ADMIN_ROLE_PERMISSION', 'admin_role_permission', 'IUD', true, []],
  ['PRODUCT', 'product', 'IUD', false, []],
  ['PRODUCT_PRICE', 'product_price', 'IUD', false, []],
  ['PRODUCT_INFO_NOTICE', 'product_info_notice', 'IUD', false, []],
  ['PRODUCT_MEDIA', 'product_media', 'IUD', false, []],
];
// 트리거가 처음 만들어진(V14) 뒤에 더한 칸: 감사 트리거에서 아예 빼요(V14 트리거와 글자까지 같게). 칸을 감사하려면 V 파일로 트리거를 다시 만들어요
const ADDED_LATER = { admin: ['otp_last_used_step'] /* V32 OTP 재사용 방지 */ };
const SECRET = (c) => /_encrypted$|password_hash$|_hash$/.test(c);

function block(code, table, ev, reasonRequired, ignore) {
  const t = tables.find(x => x.table === table);
  if (!t) throw new Error('테이블 없음: ' + table);
  const cols = t.columns.map(c => c.col).filter(c => !SYS.includes(c) && !(ADDED_LATER[table] || []).includes(c));
  const pk = t.columns.filter(c => /PK/.test(c.key)).map(c => c.col);
  const watched = cols.filter(c => !ignore.includes(c));
  const R = ev === 'D' ? 'OLD' : 'NEW';
  const keyText = `CONCAT_WS(', ', ${pk.map(k => `CONCAT('${k}=', ${R}.${k})`).join(', ')})`;
  const val = (row, c) => SECRET(c) ? `IF(${row}.${c} IS NULL, NULL, '***')` : `${row}.${c}`;
  const full = (row) => `JSON_OBJECT(${cols.map(c => `'${c}', ${val(row, c)}`).join(', ')})`;
  const name = `trg_t25_${table}_${{ I: 'ai', U: 'au', D: 'ad' }[ev]}`;
  const evName = { I: 'INSERT', U: 'UPDATE', D: 'DELETE' }[ev];
  const by = ev === 'D' ? 'OLD.updated_by' : 'NEW.updated_by';
  let body = '';
  body += `  DECLARE v_before JSON DEFAULT NULL;\n  DECLARE v_after JSON DEFAULT NULL;\n  DECLARE v_admin BIGINT UNSIGNED DEFAULT @admin_id;\n`;
  if (ev === 'U') {
    body += `  -- 감사 대상 칸이 하나도 안 바뀌었으면 남기지 않아요\n  IF NOT (${watched.map(c => `(NEW.${c} <=> OLD.${c})`).join(' AND ')}) THEN\n`;
    body += `  SET v_before = JSON_OBJECT(), v_after = JSON_OBJECT();\n`;
    for (const c of cols) {
      body += `  IF NOT (NEW.${c} <=> OLD.${c}) THEN SET v_before = JSON_SET(v_before, '$.${c}', ${val('OLD', c)}), v_after = JSON_SET(v_after, '$.${c}', ${val('NEW', c)}); END IF;\n`;
    }
  } else if (ev === 'I') {
    body += `  SET v_after = ${full('NEW')};\n`;
  } else {
    body += `  SET v_before = ${full('OLD')};\n`;
  }
  if (table === 'admin' && ev === 'I') {
    body += `  IF v_admin IS NULL AND (SELECT COUNT(*) FROM admin) = 1 THEN SET v_admin = NEW.admin_id; END IF; -- 처음 설치: 첫 관리자 행\n`;
  }
  body += `  IF v_admin IS NULL THEN\n    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] @admin_id(처리 관리자ID)가 없으면 ${t.logical}을(를) 바꿀 수 없어요';\n  END IF;\n`;
  const needReason = reasonRequired || (table === 'admin' && ev === 'U');
  if (needReason) {
    const cond = table === 'admin' ? 'NOT (NEW.role_id <=> OLD.role_id) AND ' : (table === 'common_code' ? (ev === 'U' ? 'NOT (NEW.setting_value <=> OLD.setting_value) AND ' : '') : '');
    body += `  IF ${cond}@audit_reason IS NULL THEN\n    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '[T25] 이 변경은 @audit_reason(변경 사유)이 필요해요 (AD-37, X-41)';\n  END IF;\n`;
  }
  body += `  INSERT INTO audit_log (admin_id, admin_session_id, target_table, target_key_text, action_type, before_value_json, after_value_json, change_reason, ip_masked, created_by, updated_by)\n`;
  const action = ev === 'I' ? 'CREATE' : 'DELETE';
  const actionExpr = ev === 'U'
    ? (cols.includes('status') ? `IF(NOT (NEW.status <=> OLD.status), 'AUDIT_ACTION_TYPE.STATUS_CHANGE', 'AUDIT_ACTION_TYPE.UPDATE')` : `'AUDIT_ACTION_TYPE.UPDATE'`)
    : `'AUDIT_ACTION_TYPE.${action}'`;
  body += `  VALUES (v_admin, @admin_session_id, 'AUDIT_TARGET_TABLE.${code}', ${keyText}, ${actionExpr}, v_before, v_after, @audit_reason, @admin_ip_masked, IFNULL(${by}, CONCAT('ADMIN:', v_admin)), IFNULL(${by}, CONCAT('ADMIN:', v_admin)));\n`;
  if (ev === 'U') body += `  END IF;\n`;
  return `CREATE TRIGGER ${name} AFTER ${evName} ON ${table} FOR EACH ROW\nBEGIN\n${body}END$$\n`;
}

let t25 = `-- =====================================================================
-- 관리자 T25: 감사 로그 (build-triggers.js가 칸 목록으로 만들어요. 손으로 고치지 마세요)
--   고정 목록 ${TARGETS.length}개 테이블이 바뀌면 반드시 1행을 남겨요(앱이 빠뜨릴 수 없음, AD-57·AD-64)
--   앱이 넣어 주는 값: @admin_id(필수, 시스템 작업은 시스템 계정), @admin_session_id, @admin_ip_masked, @audit_reason
--   수정은 바뀐 칸만, 생성·삭제는 행 전체. 암호문·해시 칸은 '***'로 가려요
-- =====================================================================\n`;
for (const [code, table, evs, reason, ignore] of TARGETS) {
  for (const ev of evs) t25 += block(code, table, ev, reason, ignore) + '\n';
}

const dir = path.join(__dirname, 'triggers');
const hand = fs.readdirSync(dir).filter(f => f.endsWith('.sql')).sort().map(f => fs.readFileSync(path.join(dir, f), 'utf8'));
const header = `-- =====================================================================
-- 91_triggers.sql : 축소 설계 트리거 28개 (MySQL 8.4)
--   고객 5 (C-04, C-08, C-28, C-48, C-60) · 상품 1 (P-65)
--   주문 T1~T3 · 결제 T6~T8 · 배송 T10~T12 · 재고 T14~T17 · 혜택 T18~T20
--   환불 T21~T23 · 에이전트 T24 · 관리자 T25(감사 로그), T26(역할 변경)
-- 트리거 하나(예: T1)가 MySQL 트리거 여러 개(삽입 전·수정 후 등)로 나뉘어 있어요. 이름 = trg_<번호>_<테이블>_<시점>
-- 만드는 법: node sql/gen/build-triggers.js (손으로 쓴 부분은 sql/gen/triggers/*.sql)
-- 실행 순서: 00 → 01~11 → 90_foreign_keys → 이 파일 → data
-- =====================================================================
SET NAMES utf8mb4;
DELIMITER $$
`;
const out = header + hand.join('\n') + '\n' + t25 + 'DELIMITER ;\n';
fs.writeFileSync(path.join(__dirname, '..', 'ddl', '91_triggers.sql'), out);
console.log('91_triggers.sql', out.split('\n').length, 'lines,', (out.match(/^CREATE TRIGGER/gm) || []).length, 'MySQL triggers');
