// 관리자 계정 화면 "역할 권한" 표 점검. 사용: node role-perm-check.mjs <출력폴더> <포트>
// 표 캡처(PC·휴대폰), 칸을 눌렀을 때 창, 휴대폰 화면 넘침, 왼쪽 메뉴 글자를 확인해요. 권한은 바꾸지 않아요(창만 열고 닫아요)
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
  await p.goto(base(port) + '/admin/staff');
  const sec = p.locator('.role-perm');
  await p.waitForSelector('.role-perm-table', { timeout: 60000 });
  if (name === 'pc') {
    result.menu = (await p.locator('nav, aside').first().innerText()).replace(/\s+/g, ' ').slice(0, 800);
    await sec.screenshot({ path: `${out}/role-perm-pc.png` });
    await p.click('button[aria-label="고객센터 쿠폰 발급 부여됨"]');
    const dlg = p.locator('.reason-dialog');
    await dlg.waitFor();
    result.dialog = (await dlg.innerText()).slice(0, 400);
    await dlg.screenshot({ path: `${out}/role-perm-dialog.png` });
    await p.click('.reason-dialog button:has-text("닫기")');
    await p.click('button[aria-label="고객센터 적립금 지급·차감 부여됨"]');
    result.dialogLimit = (await p.locator('.reason-dialog').innerText()).slice(0, 400);
    await p.click('.reason-dialog button:has-text("닫기")');
  } else {
    await sec.scrollIntoViewIfNeeded();
    await p.screenshot({ path: `${out}/role-perm-mobile.png` });
  }
  result[name + 'Cells'] = await p.locator('.role-perm-cell').count();
  result[name + 'ScrollWidth'] = await p.evaluate(() => document.documentElement.scrollWidth);
  await ctx.close();
}
await b.close();
fs.writeFileSync(`${out}/result.json`, JSON.stringify(result, null, 2));
console.log(JSON.stringify(result, null, 2));
