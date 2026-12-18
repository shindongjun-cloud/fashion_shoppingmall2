// 캡처를 6장씩 한 장에 모아요(sheet00.png …). 사용: node sheet2.mjs <캡처폴더>
import { launch } from './lib.mjs';
import fs from 'node:fs'; import path from 'node:path';
const dir = path.resolve(process.argv[2]);
const files = fs.readdirSync(dir).filter(f => f.endsWith('.png') && !f.startsWith('sheet')).sort();
const b = await launch();
const p = await (await b.newContext({ viewport: { width: 1500, height: 1500 } })).newPage();
for (let k = 0; k < files.length; k += 6) {
  const cells = files.slice(k, k + 6).map(f => `<div><b>${f}</b><div class=c><img src="${f}"></div></div>`).join('');
  fs.writeFileSync(`${dir}/sheet.html`, `<style>body{margin:0;display:grid;grid-template-columns:1fr 1fr;gap:6px;font:14px sans-serif}b{color:red}.c{height:470px;overflow:hidden;border:1px solid #999}.c img{width:740px}</style>${cells}`);
  await p.goto('file:///' + dir.replace(/\\/g, '/') + '/sheet.html'); await p.waitForTimeout(700);
  await p.screenshot({ path: `${dir}/sheet${String(k / 6).padStart(2, '0')}.png`, fullPage: true });
}
await b.close(); console.log(files.length);
