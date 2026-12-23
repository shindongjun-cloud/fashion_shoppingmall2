// 기준 정보 화면 점검 (관리자 계정 > 기준 정보). 보기만 하고 저장하지 않아요. 사용: node master-data-check.mjs <출력폴더> [포트]
import { adminLogin, base, launch } from './lib.mjs';
import fs from 'node:fs';
const [out, port] = [process.argv[2], process.argv[3] ?? '5173'];
fs.mkdirSync(out, { recursive: true });
const b = await launch();
const result = { errs: [] };
const tabs = ['영업일 달력', '공통 코드', '약관', '사업자 정보', '배송비 · 배송 구역'];
for (const [name, vp] of [['pc', { width: 1440, height: 900 }], ['mobile', { width: 390, height: 844 }]]) {
  const ctx = await b.newContext({ viewport: vp });
  const p = await ctx.newPage();
  p.on('response', (r) => { if (r.url().includes('/api/') && r.status() >= 400 && !r.url().endsWith('/api/me')) result.errs.push(`${name} ${r.status()} ${r.url().replace(base(port), '')}`); });
  p.on('pageerror', (e) => result.errs.push(`${name} pageerror: ` + String(e).slice(0, 160)));
  await adminLogin(p, port);
  await p.goto(base(port) + '/admin/staff?view=MASTER');
  await p.waitForSelector('.master', { timeout: 60000 });
  for (const [i, t] of tabs.entries()) {
    await p.click(`.master .order-tabs button:has-text("${t}")`);
    await p.waitForTimeout(1200);
    if (t === '영업일 달력') { await p.locator('.master-day').nth(9).click(); await p.waitForTimeout(300); }
    if (t === '약관') { await p.locator('button:has-text("새 버전")').first().click(); await p.waitForTimeout(800); }
    result[`${name}-${i}`] = { text: (await p.locator('.master').innerText()).slice(0, 300), scroll: await p.evaluate(() => document.documentElement.scrollWidth) };
    await p.screenshot({ path: `${out}/master-${i}-${name}.png`, fullPage: true });
  }
  await ctx.close();
}
await b.close();
fs.writeFileSync(`${out}/result.json`, JSON.stringify(result, null, 2));
console.log(JSON.stringify(result, null, 2));
