// 메인 대시보드 "데이터 점검" 카드 점검. 사용: node integrity-check.mjs <출력폴더> <포트>
// 카드 글자·캡처, "지금 다시 점검" 버튼, 휴대폰 화면 넘침을 확인해요
import { adminLogin, base, launch } from './lib.mjs';
import fs from 'node:fs';
const [out, port] = [process.argv[2], process.argv[3] ?? '5173'];
fs.mkdirSync(out, { recursive: true });
const b = await launch();
const result = { errs: [] };
for (const [name, vp] of [['pc', { width: 1440, height: 900 }], ['mobile', { width: 390, height: 844 }]]) {
  const ctx = await b.newContext({ viewport: vp });
  const p = await ctx.newPage();
  p.on('response', (r) => { if (r.url().includes('/api/') && r.status() >= 400 && !r.url().endsWith('/api/me')) result.errs.push(`${name} ${r.status()} ${r.url().replace(base(port), '')}`); });
  p.on('pageerror', (e) => result.errs.push(`${name} pageerror: ` + String(e).slice(0, 160)));
  await adminLogin(p, port);
  await p.goto(base(port) + '/admin/orders'); 
  const card = p.locator('.integrity-card');
  await card.waitFor({ timeout: 60000 });
  await p.waitForSelector('.integrity-card h2 small:not(:has-text("불러오는 중"))', { timeout: 60000 });
  if (name === 'pc') {
    const t0 = Date.now();
    await p.click('.integrity-run');
    await p.waitForSelector('.integrity-run:not([disabled])', { timeout: 60000 });
    result.rerunMs = Date.now() - t0;
    await p.click('.integrity-ok summary');
  }
  await card.scrollIntoViewIfNeeded();
  result[name] = (await card.innerText()).slice(0, 1500);
  await p.screenshot({ path: `${out}/integrity-${name}.png`, clip: await card.boundingBox() });
  result[name + 'ScrollWidth'] = await p.evaluate(() => document.documentElement.scrollWidth);
  await ctx.close();
}
await b.close();
fs.writeFileSync(`${out}/result.json`, JSON.stringify(result, null, 2));
console.log(JSON.stringify(result, null, 2));
