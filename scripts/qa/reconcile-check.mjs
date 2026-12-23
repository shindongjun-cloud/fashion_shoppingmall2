// 결제 확인 화면 "매일 대사" 점검. 사용: node reconcile-check.mjs <출력폴더> <포트>
// "지금 대사"를 눌러(토스 테스트 서버에 조회만, 돈은 움직이지 않음) 결과 글자·캡처, 휴대폰 화면 넘침을 확인해요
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
  await p.goto(base(port) + '/admin/payments');
  await p.waitForSelector('h2:has-text("매일 대사")', { timeout: 60000 });
  if (name === 'pc') {
    const t0 = Date.now();
    await p.click('button:has-text("지금 대사")');
    await p.waitForSelector('.welcome, .form-error', { timeout: 120000 });
    result.runMs = Date.now() - t0;
    result.notice = await p.locator('.welcome, .form-error').first().innerText();
    await p.waitForTimeout(800);
  }
  const h = p.locator('h2:has-text("매일 대사")');
  await h.scrollIntoViewIfNeeded();
  result[name] = (await p.locator('section.pay-issue').innerText()).split('매일 대사')[1]?.slice(0, 1200);
  await p.screenshot({ path: `${out}/reconcile-${name}.png`, fullPage: name === 'pc' });
  result[name + 'ScrollWidth'] = await p.evaluate(() => document.documentElement.scrollWidth);
  await ctx.close();
}
await b.close();
fs.writeFileSync(`${out}/result.json`, JSON.stringify(result, null, 2));
console.log(JSON.stringify(result, null, 2));
