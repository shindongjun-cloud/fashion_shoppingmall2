// 축소 설계 → MySQL 8.4 DDL·FK·공통 코드 데이터 생성기
// 사용: node sql/gen/parse-docs.js && node sql/gen/generate.js
//   tables.json(문서의 컬럼 표) + spec/*.js(타입·코드·키·CHECK) → sql/ddl/01~11, 90, sql/data/01
// 문서에 있는 칸만 만듭니다. 칸 수가 문서와 다르면 멈춥니다.
const fs = require('fs');
const path = require('path');
const ROOT = path.join(__dirname, '..');
const tables = JSON.parse(fs.readFileSync(path.join(__dirname, 'tables.json'), 'utf8'));
const { groups, specs } = require('./spec');

const DOMAIN_FILE = {
  '01-customer': '01_customer', '02-product': '02_product', '03-order': '03_order', '04-payment': '04_payment',
  '05-delivery': '05_delivery', '06-inventory': '06_inventory', '07-benefit': '07_benefit', '08-refund': '08_refund',
  '09-agent': '09_agent', '10-admin': '10_admin', '11-review': '11_review',
};
const SYS = ['created_at', 'created_by', 'updated_at', 'updated_by'];
const warnings = [];
const esc = s => s.replace(/\\/g, '\\\\').replace(/'/g, "''");
const short = s => s.replace(/\*\*/g, '').replace(/`/g, '').replace(/\s+/g, ' ').slice(0, 180);

// ---- 타입 추론 (spec에서 덮어쓸 수 있음) ----
function inferType(c) {
  const n = c.col;
  if (n === 'created_at') return "DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)";
  if (n === 'updated_at') return "DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)";
  if (n === 'created_by' || n === 'updated_by') return 'VARCHAR(50) NOT NULL';
  if (/^is_/.test(n)) return 'TINYINT(1) NOT NULL DEFAULT 0';
  if (/_seq$/.test(n)) return 'INT UNSIGNED';
  if (/_by_id$/.test(n) && !/approved_by_id|admin/.test(n)) return 'BIGINT UNSIGNED';
  if (/_id$/.test(n)) return 'BIGINT UNSIGNED';
  if (/_at$|^valid_(from|to)$/.test(n)) return 'DATETIME(3)';
  if (/_date$/.test(n)) return 'DATE';
  if (/password_hash$/.test(n)) return 'VARCHAR(255)';
  if (/_hash$/.test(n)) return 'CHAR(64)';
  if (/_encrypted$/.test(n)) return 'VARBINARY(1024)';
  if (/_masked$/.test(n)) return 'VARCHAR(100)';
  if (/_count$|_quantity$|_days$|_minutes$|_hours$/.test(n)) return 'INT NOT NULL DEFAULT 0';
  if (/amount$|_fee$|_price$|_point$|_points$|_balance$|_total$/.test(n)) return 'BIGINT';
  if (/_rate$/.test(n)) return 'DECIMAL(5,2)';
  if (/_no$/.test(n)) return 'VARCHAR(40)';
  if (/_code$/.test(n)) return 'VARCHAR(40)';
  if (/_key$/.test(n)) return 'VARCHAR(100)';
  if (/_url$/.test(n)) return 'VARCHAR(1000)';
  if (/_name$/.test(n)) return 'VARCHAR(100)';
  if (/reason$|description$|_note$|_memo$|guide$/.test(n)) return 'VARCHAR(500)';
  if (/content$|_body/.test(n)) return 'TEXT';
  if (/value$/.test(n)) return 'VARCHAR(500)';
  return null;
}

const codeGroupsUsed = new Map(); // group -> [{table, col}]
const fkLines = [];
const out = {};

for (const t of tables) {
  if (t.domain === '00-common-code') continue;
  const sp = specs[t.table];
  if (!sp) { warnings.push(`spec 없음: ${t.table}`); continue; }
  const cols = sp.cols || {};
  const lines = [];
  const cons = [];
  const pk = t.columns.filter(c => /PK/.test(c.key)).map(c => c.col);
  const docCols = new Set(t.columns.map(c => c.col));
  for (const k of Object.keys(cols)) if (!docCols.has(k)) warnings.push(`spec에만 있는 칸: ${t.table}.${k}`);

  for (const c of t.columns) {
    const o = cols[c.col];
    let type, code = null, nn = false;
    if (o && typeof o === 'object' && o.group) {
      code = o; type = `VARCHAR(71)`;
      nn = o.nn !== false && (o.nn === true || c.col === 'status' || pk.includes(c.col));
      if (o.def) type += ` DEFAULT '${o.group}.${o.def}'`;
    } else if (typeof o === 'string') {
      type = o;
    } else {
      type = inferType(c);
      if (!type) { warnings.push(`타입 모름: ${t.table}.${c.col} (${c.logical})`); type = 'VARCHAR(200)'; }
    }
    const inUk = (sp.uk || []).some(u => Array.isArray(u.cols || u) && (u.cols || u).includes(c.col)) && !(sp.ukNull || []).includes(c.col);
    if (pk.includes(c.col) || (sp.nn || []).includes(c.col) || nn || inUk) {
      if (!/NOT NULL/.test(type)) type = type.replace(/^(\S+(?:\([^)]*\))?(?: UNSIGNED)?)/, '$1 NOT NULL');
    }
    if (!/NOT NULL|\bNULL\b|GENERATED/.test(type)) type += ' NULL';
    if (sp.auto === c.col) type = type.replace('NOT NULL', 'NOT NULL AUTO_INCREMENT');
    lines.push(`  ${c.col.padEnd(32)} ${type} COMMENT '${esc(c.logical + (c.desc ? ': ' + short(c.desc) : ''))}'`);
    if (code) {
      const g = code.group;
      if (!groups[g]) warnings.push(`그룹 정의 없음: ${g} (${t.table}.${c.col})`);
      if (!codeGroupsUsed.has(g)) codeGroupsUsed.set(g, []);
      codeGroupsUsed.get(g).push(`${t.table}.${c.col}`);
      const p = g + '.';
      cons.push(`  CONSTRAINT ck_${t.table}_${c.col}_grp CHECK (${c.col} IS NULL OR LEFT(${c.col}, ${p.length}) = '${p}')`);
      if (code.only) cons.push(`  CONSTRAINT ck_${t.table}_${c.col}_in CHECK (${c.col} IS NULL OR ${c.col} IN (${code.only.map(v => `'${g}.${v}'`).join(',')}))`);
      fkLines.push(`ALTER TABLE ${t.table} ADD CONSTRAINT fk_${t.table}_${c.col}_code FOREIGN KEY (${c.col}) REFERENCES common_code (code_id) ON DELETE RESTRICT ON UPDATE RESTRICT;`);
    }
    if (/^TINYINT\(1\)/.test(type)) cons.push(`  CONSTRAINT ck_${t.table}_${c.col}_bool CHECK (${c.col} IN (0, 1))`);
  }

  const keys = [`  PRIMARY KEY (${pk.join(', ')})`];
  const ukCols = new Set();
  (sp.uk || []).forEach((u, i) => {
    const [colsU, note] = Array.isArray(u) ? [u, ''] : [u.cols, u.note || ''];
    if (typeof colsU === 'string') { keys.push(`  UNIQUE KEY uk_${t.table}_${i + 1} (${colsU})${note ? ' /* ' + note + ' */' : ''}`); return; }
    colsU.forEach(x => ukCols.add(x));
    keys.push(`  UNIQUE KEY uk_${t.table}_${i + 1} (${colsU.join(', ')})${note ? ' /* ' + note + ' */' : ''}`);
  });
  t.columns.filter(c => /UK/.test(c.key) && !ukCols.has(c.col) && !(sp.ukOk || []).includes(c.col))
    .forEach(c => warnings.push(`UK 표시인데 UK 정의 없음: ${t.table}.${c.col}`));
  (sp.idx || []).forEach((x, i) => keys.push(`  KEY ix_${t.table}_${i + 1} (${x})`));
  (sp.checks || []).forEach(([name, expr, note]) => cons.push(`  CONSTRAINT ck_${t.table}_${name} CHECK (${expr})${note ? ' /* ' + note + ' */' : ''}`));

  // FK
  const fkCovered = new Set();
  (sp.fks || []).forEach(([fcols, ref, rcols, name, opt]) => {
    const fc = fcols.split(',').map(s => s.trim()); fc.forEach(x => fkCovered.add(x));
    fkLines.push(`ALTER TABLE ${t.table} ADD CONSTRAINT fk_${t.table}_${name} FOREIGN KEY (${fcols}) REFERENCES ${ref} (${rcols}) ON DELETE ${opt || 'RESTRICT'} ON UPDATE RESTRICT;`);
  });
  t.columns.filter(c => /FK/.test(c.key) && !fkCovered.has(c.col) && !(cols[c.col] && cols[c.col].group) && !(sp.fkOk || []).includes(c.col))
    .forEach(c => warnings.push(`FK 표시인데 FK 정의 없음: ${t.table}.${c.col}`));

  const body = [...lines, ...keys, ...cons].join(',\n');
  const ddl = `-- ${t.logical} (${t.columns.length}칸)${sp.note ? ': ' + sp.note : ''}\nCREATE TABLE ${t.table} (\n${body}\n) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='${esc(t.logical)}';\n`;
  const f = DOMAIN_FILE[t.domain];
  (out[f] = out[f] || []).push({ ddl, n: t.columns.length });
}

// ---- 파일 쓰기 ----
for (const [f, list] of Object.entries(out)) {
  const total = list.reduce((a, b) => a + b.n, 0);
  const head = `-- =====================================================================\n-- ${f}.sql : 테이블 ${list.length}개 · ${total}칸 (MySQL 8.4, 축소 설계)\n-- 설계: docs/design/reduced/${f.replace('_', '-')}.md\n-- 이 파일은 sql/gen/generate.js가 만듭니다. 직접 고치지 말고 문서·spec을 고친 뒤 다시 만드세요.\n-- FK는 90_foreign_keys.sql, 트리거는 91_triggers.sql에 있습니다.\n-- =====================================================================\nSET NAMES utf8mb4;\n\n`;
  fs.writeFileSync(path.join(ROOT, 'ddl', f + '.sql'), head + list.map(x => x.ddl).join('\n'));
}
fs.writeFileSync(path.join(ROOT, 'ddl', '90_foreign_keys.sql'),
  `-- =====================================================================\n-- 90_foreign_keys.sql : 모든 FK (테이블을 다 만든 뒤 겁니다. 도메인끼리 서로 가리키기 때문)\n-- 이 파일은 sql/gen/generate.js가 만듭니다.\n-- FK 검사를 잠시 꺼요: 빈 테이블이라 검사할 행이 없고, 켜 두면 FK마다 테이블을 통째로 복사해서 아주 느려요(404개에 약 2분).\n-- ⚠️ 데이터가 들어 있는 DB에 FK를 새로 걸 때는 이 방법을 쓰지 마세요(기존 행을 검사하지 않음).\n-- =====================================================================\nSET FOREIGN_KEY_CHECKS = 0;\n` + fkLines.join('\n') + '\nSET FOREIGN_KEY_CHECKS = 1;\n');

// ---- 공통 코드 데이터 ----
const gl = [], cl = [];
let gi = 0;
for (const [g, def] of Object.entries(groups)) {
  gi += 10;
  if (!codeGroupsUsed.has(g) && !def.setting && !def.keep) warnings.push(`쓰는 칸 없는 그룹: ${g}`);
  gl.push(`('${g}','${esc(def.name)}','${def.domain}','${def.manage || 'SYSTEM'}','COMMON_CODE',NULL,'${def.setting || 'NONE'}',${def.desc ? `'${esc(def.desc)}'` : 'NULL'},${gi},@by,@by)`);
  let ci = 0;
  for (const v of def.values) {
    const [val, adminName, extra] = v;
    // order를 준 값은 그 순서로(뒤 값의 순서는 그대로), 아니면 10씩
    const order = extra && extra.order != null ? extra.order : (ci += 10);
    const setting = extra && extra.setting != null ? `'${esc(String(extra.setting))}'` : 'NULL';
    const desc = extra && extra.desc ? `'${esc(extra.desc)}'` : 'NULL';
    const cust = extra && extra.customer ? `'${esc(extra.customer)}'` : 'NULL';
    cl.push(`('${g}.${val}','${g}','${val}','${esc(adminName)}',${cust},${desc},${order},${setting},@by,@by)`);
  }
}
fs.writeFileSync(path.join(ROOT, 'data', '01_common_code.sql'),
`-- =====================================================================
-- 01_common_code.sql : 공통 코드 그룹 ${gl.length}개 · 코드 ${cl.length}개 (축소 설계)
-- 이 파일은 sql/gen/generate.js가 sql/gen/spec 의 groups에서 만듭니다.
-- 실행 순서: ddl 00 → 01~11 → 90 → 91 → 이 파일
-- =====================================================================
SET NAMES utf8mb4;
SET @by = 'SYSTEM';

INSERT INTO common_code_group
  (code_group_id, code_group_name, domain_type, manage_type, code_location_type, reference_table_name, setting_value_type, code_group_description, display_order, created_by, updated_by)
VALUES
${gl.join(',\n')};

INSERT INTO common_code
  (code_id, code_group_id, code_value, admin_code_name, customer_code_name, code_description, display_order, setting_value, created_by, updated_by)
VALUES
${cl.join(',\n')};
`);

const totalCols = Object.values(out).flat().reduce((a, b) => a + b.n, 0) + 28;
console.log('domains', Object.keys(out).length, 'tables', Object.values(out).flat().length + 2, 'columns', totalCols, 'fk lines', fkLines.length, 'groups', gl.length, 'codes', cl.length);
if (warnings.length) { console.log('WARN ' + warnings.length); warnings.forEach(w => console.log(' - ' + w)); }
