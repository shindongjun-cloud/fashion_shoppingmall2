// sql/ddl + sql/data 를 백엔드 Flyway 폴더로 복사합니다. (sql/ 이 기준, 복사본은 손으로 고치지 않음)
// 사용: node sql/gen/to-flyway.js
// 순서: V1 00_common_code → V2~V12 01~11 → V13 90_foreign_keys → V14 91_triggers → V15 data/01_common_code
// V16 이후(기초 데이터 등)는 백엔드에만 있는 파일이라 건드리지 않아요.
const fs = require('fs');
const path = require('path');
const root = path.join(__dirname, '..');
const out = path.join(root, '..', 'backend', 'src', 'main', 'resources', 'db', 'migration');
fs.mkdirSync(out, { recursive: true });

const ddl = fs.readdirSync(path.join(root, 'ddl')).filter(f => f.endsWith('.sql')).sort();
const files = [...ddl.map(f => path.join('ddl', f)), path.join('data', '01_common_code.sql')];

// 예전에 복사한 V1~V15 지우기 (이름이 바뀌어도 남지 않게)
for (const f of fs.readdirSync(out)) {
  const m = f.match(/^V(\d+)__/);
  if (m && Number(m[1]) <= 15) fs.unlinkSync(path.join(out, f));
}
files.forEach((rel, i) => {
  const name = `V${i + 1}__${path.basename(rel, '.sql').replace(/^\d+_/, '')}${rel.startsWith('data') ? '_data' : ''}.sql`;
  const body = fs.readFileSync(path.join(root, rel), 'utf8');
  fs.writeFileSync(path.join(out, name), `-- 자동 복사본: sql/${rel.split(path.sep).join('/')} (node sql/gen/to-flyway.js). 여기서 고치지 마세요.\n` + body);
  console.log(name);
});
if (files.length !== 15) { console.error(`파일 수가 15개가 아니에요: ${files.length}`); process.exit(1); }
