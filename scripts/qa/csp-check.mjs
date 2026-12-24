// CSP(콘텐츠 보안 정책) 확인 (2026-12-24): 빌드한 화면(vite preview, 4173)에서
//  1) 주문서의 토스 결제 위젯이 CSP에 막히지 않고 뜨는지
//  2) CSP가 진짜로 막는지: 몰래 넣은 inline 스크립트·다른 사이트 스크립트가 실행되지 않는지
// 사용: cd frontend && npm run build && BACKEND_PORT=8081 npx vite preview   →   node csp-check.mjs <출력폴더> 4173
// 장바구니 선택을 잠깐 "정상 상품 1개"로 바꾸고 끝나면 원래대로 돌려놔요 (주문은 만들지 않아요)
import { base, customerLogin, launch } from './lib.mjs';
import fs from 'node:fs';
const [out, port] = [process.argv[2], process.argv[3] ?? '4173'];
fs.mkdirSync(out, { recursive: true });
const b = await launch();
const p = await (await b.newContext({ viewport: { width: 1440, height: 900 } })).newPage();
const cspConsole = [];
p.on('console', (m) => { if (/Content Security Policy|Refused to/i.test(m.text())) cspConsole.push(m.text().slice(0, 200)); });
await customerLogin(p, port);
await p.goto(base(port) + '/cart'); await p.waitForTimeout(1000);
const api = (url, body) => p.evaluate(async ([u, b]) => {
  const tok = () => decodeURIComponent((document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN=')) ?? '=').split('=')[1] ?? '');
  if (!tok()) await fetch('/api/csrf');
  const r = await fetch(u, b === undefined ? {} : { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': tok() }, body: JSON.stringify(b) });
  return r.json();
}, [url, body]);
const before = (await api('/api/cart')).lines;
const pick = [...before].filter((l) => l.state === 'OK' && l.price).sort((x, y) => x.price - y.price)[0];
await api('/api/cart/selection', { selected: false });
if (pick) await api('/api/cart/items/' + encodeURIComponent(pick.skuCode), { quantity: 1, selected: true });

const result = {};
const res = await p.goto(base(port) + '/checkout');
result.cspHeader = (res.headers()['content-security-policy'] ?? '').includes("frame-ancestors 'none'");
result.cspMeta = await p.locator('meta[http-equiv="Content-Security-Policy"]').count();
// 토스 위젯: 결제 수단 iframe이 생기고 안에 내용이 그려질 때까지
await p.waitForTimeout(6000);
result.tossFrames = p.frames().filter((f) => f.url().includes('tosspayments.com')).map((f) => new URL(f.url()).host);
// 위젯 안의 글자를 읽어 실제로 그려졌는지 봐요 (전체 페이지 캡처는 iframe을 비워서 찍을 때가 있어서, 결제 수단 칸으로 스크롤해 화면만 찍어요)
result.tossText = [];
for (const f of p.frames().filter((f) => f.url().includes('tosspayments.com'))) {
  result.tossText.push((await f.locator('body').innerText().catch(() => '')).replace(/\s+/g, ' ').slice(0, 80));
}
await p.locator('h2:has-text("결제 수단"), h3:has-text("결제 수단")').first().scrollIntoViewIfNeeded().catch(() => {});
await p.waitForTimeout(800);
await p.screenshot({ path: `${out}/checkout-csp.png` });

// 막히는지: 위반 이벤트를 모아 두고, inline 스크립트·다른 사이트 스크립트를 넣어 봐요
result.blocked = await p.evaluate(async () => {
  const v = [];
  document.addEventListener('securitypolicyviolation', (e) => v.push(`${e.violatedDirective} ${e.blockedURI}`));
  window.__inlineRan = false;
  const s1 = document.createElement('script'); s1.textContent = 'window.__inlineRan = true'; document.body.appendChild(s1);
  const s2 = document.createElement('script'); s2.src = 'https://example.com/evil.js'; document.body.appendChild(s2);
  let evalRan = false; try { eval('1'); evalRan = true; } catch { /* 막힘 */ }
  await new Promise((r) => setTimeout(r, 1500));
  return { inlineRan: window.__inlineRan, evalRan, violations: v };
});
result.cspConsoleBeforeTest = cspConsole.filter((t) => !/example\.com|inline|eval/i.test(t));

// 장바구니 원래대로
await api('/api/cart/selection', { selected: false });
for (const l of before) await api('/api/cart/items/' + encodeURIComponent(l.skuCode), { quantity: l.quantity, selected: l.selected });
const after = (await api('/api/cart')).lines;
result.cartRestored = JSON.stringify(after.map((l) => [l.skuCode, l.quantity, l.selected]).sort()) === JSON.stringify(before.map((l) => [l.skuCode, l.quantity, l.selected]).sort());
console.log(JSON.stringify(result, null, 2));
fs.writeFileSync(`${out}/csp-result.json`, JSON.stringify(result, null, 2));
await b.close();
