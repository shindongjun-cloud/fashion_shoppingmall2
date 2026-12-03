// 도메인 칸 목록 보기: node sql/gen/dump.js 04-payment
const t = require('./tables.json');
t.filter(x => x.domain === process.argv[2]).forEach(x => {
  console.log('## ' + x.table);
  x.columns.forEach(c => { if (!/^(created|updated)_(at|by)$/.test(c.col)) console.log([c.key, c.col, c.logical, c.desc.slice(0, 150)].join(' | ')); });
});
