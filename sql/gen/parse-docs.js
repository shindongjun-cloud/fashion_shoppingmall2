// 축소 설계 문서(docs/design/reduced/*.md)의 컬럼 표를 읽어 tables.json으로 만듭니다.
// 사용: node sql/gen/parse-docs.js
const fs = require('fs');
const path = require('path');

const DOC_DIR = path.join(__dirname, '..', '..', 'docs', 'design', 'reduced');
const FILES = ['00-common-code', '01-customer', '02-product', '03-order', '04-payment', '05-delivery',
  '06-inventory', '07-benefit', '08-refund', '09-agent', '10-admin', '11-review'];

// 설계 확정(94개) 뒤에 추가한 테이블은 자기 Flyway 파일(V16 이후)로 이미 만들어져 있어요.
// 여기서 읽으면 V1~V15(이미 적용됨)가 바뀌어서 서버가 안 켜지니까 건너뛰어요 (2026-12-23 설계 개정)
const LATER_MIGRATION = { PhoneVerification: 'V35', AgentRequestLog: 'V39' };

const snake = s => s.replace(/([a-z0-9])([A-Z])/g, '$1_$2').replace(/([A-Z])([A-Z][a-z])/g, '$1_$2').toLowerCase();

const out = [];
for (const f of FILES) {
  const lines = fs.readFileSync(path.join(DOC_DIR, f + '.md'), 'utf8').split(/\r?\n/);
  let cur = null;
  for (const line of lines) {
    const h = line.match(/^#{3,4}\s+\d+\.\s+(.+?)\s+\(([A-Za-z]+)\)\s+·\s+(\d+)칸/);
    if (h && LATER_MIGRATION[h[2]]) { cur = null; continue; }
    if (h) {
      cur = { domain: f, logical: h[1].replace(/[🆕✏️]/gu, '').trim(), entity: h[2], table: snake(h[2]), declared: +h[3], columns: [] };
      out.push(cur);
      continue;
    }
    if (!cur) continue;
    if (/^#{1,4}\s/.test(line) && !h) { cur = null; continue; }
    const m = line.match(/^\|\s*([^|]*)\|\s*([^|]+)\|\s*([A-Za-z0-9]+)\s*\|\s*(.*)\|\s*$/);
    if (!m || m[3] === '물리명') continue;
    cur.columns.push({ key: m[1].trim(), logical: m[2].replace(/[🆕✏️*]/gu, '').trim(), name: m[3].trim(), col: snake(m[3].trim()), desc: m[4].trim() });
  }
}
out.forEach(t => { if (t.table === 'order') t.table = 'orders'; });
fs.writeFileSync(path.join(__dirname, 'tables.json'), JSON.stringify(out, null, 1));
let total = 0;
for (const t of out) {
  total += t.columns.length;
  if (t.columns.length !== t.declared) console.log('MISMATCH', t.domain, t.entity, 'declared', t.declared, 'parsed', t.columns.length);
}
console.log('tables', out.length, 'columns', total);
