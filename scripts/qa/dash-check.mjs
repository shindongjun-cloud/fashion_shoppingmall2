// 메인 대시보드 점검: 로그인 직후 도착 화면, 기간 탭 3개 캡처, API 응답 시간, 마우스 올림 설명, 휴대폰 화면. 사용: node dash-check.mjs <출력폴더> <포트>
import { adminLogin, base, launch } from './lib.mjs';
import fs from 'node:fs';
const [out, port] = [process.argv[2], process.argv[3] ?? '5173'];
fs.mkdirSync(out, { recursive: true });
const b = await launch();
const ctx = await b.newContext({ viewport: { width: 1440, height: 900 } });
const p = await ctx.newPage();
const errs = [];
p.on('response', (r) => { if (r.url().includes('/api/') && r.status() >= 400) errs.push(`${r.status()} ${r.url().replace(base(port), '')}`); });
p.on('pageerror', (e) => errs.push('pageerror: ' + String(e).slice(0, 160)));
p.on('console', (m) => { if (m.type() === 'error') errs.push('console: ' + m.text().slice(0, 160)); });
await adminLogin(p, port);
const landed = new URL(p.url()).pathname;
await p.waitForTimeout(1500);
const result = { landed, timings: {}, errs };
for (const [period, tab] of [['DAY', '오늘'], ['MONTH', '이번 달'], ['YEAR', '올해 누적']]) {
  const t0 = Date.now();
  const r = await p.request.get(base(port) + '/api/admin/stats/overview?period=' + period);
  result.timings[period] = Date.now() - t0;
  fs.writeFileSync(`${out}/overview-${period}.json`, await r.text());
  await p.click(`.seg button:has-text("${tab}")`); await p.waitForTimeout(1200);
  await p.screenshot({ fullPage: true, path: `${out}/dash-${period}.png` });
}
// 마우스 올림: 오늘 탭에서 그래프 가운데 칸
await p.click('.seg button:has-text("이번 달")'); await p.waitForTimeout(1000);
const box = await p.locator('.viz-wrap svg').first().boundingBox();
await p.mouse.move(box.x + box.width * 0.4, box.y + box.height * 0.6); await p.waitForTimeout(400);
result.tip = await p.locator('.viz-tip').first().innerText().catch(() => null);
await p.screenshot({ path: `${out}/hover-bar.png`, clip: { x: box.x - 60, y: box.y - 60, width: box.width + 80, height: box.height + 80 } });
// 도넛: 고리 위쪽(첫 조각이 12시부터 시작)에 마우스를 올려요. 조각 상자의 가운데는 구멍일 수 있어서 좌표로 움직여요
const dsvg = p.locator('.donut-svg svg').first();
if (await dsvg.count()) {
  await dsvg.scrollIntoViewIfNeeded(); const db = await dsvg.boundingBox();
  await p.mouse.move(db.x + db.width / 2 + 10, db.y + db.height / 2 - 52); await p.waitForTimeout(300);
  result.donutTip = await p.locator('.donut .viz-tip').first().innerText().catch(() => null);
  const g = await p.locator('.dash-grid').boundingBox();
  await p.screenshot({ path: `${out}/hover-donut.png`, clip: g });
}
// 휴대폰
const m = await (await b.newContext({ viewport: { width: 390, height: 844 }, storageState: await ctx.storageState() })).newPage();
await m.goto(base(port) + '/admin/orders'); await m.waitForTimeout(2000);
await m.screenshot({ fullPage: true, path: `${out}/mobile.png` });
await b.close();
fs.writeFileSync(`${out}/result.json`, JSON.stringify(result, null, 1));
console.log(JSON.stringify(result, null, 1));
