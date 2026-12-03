// 도메인 spec 모으기
const fs = require('fs');
const path = require('path');
const groups = {}, specs = {};
for (const f of fs.readdirSync(__dirname).filter(f => /^\d\d-.*\.js$/.test(f)).sort()) {
  const m = require(path.join(__dirname, f));
  for (const [k, v] of Object.entries(m.groups || {})) {
    if (groups[k]) throw new Error(`그룹 중복: ${k} (${f})`);
    groups[k] = v;
  }
  for (const [k, v] of Object.entries(m.specs || {})) {
    if (specs[k]) throw new Error(`테이블 spec 중복: ${k} (${f})`);
    specs[k] = v;
  }
}
module.exports = { groups, specs };
