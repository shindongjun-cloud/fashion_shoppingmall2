// 적립금 주문당 사용 비율 상한(V43) 확인: 데모 고객 주문서에서 "모두 사용" → 상한까지만 들어가는지, 안내 문구, 마이페이지 안내
// 사용: node point-cap-check.mjs <출력폴더> <포트> [cheap]   (주문은 만들지 않고, 끝나면 장바구니를 원래대로 돌려놔요)
//   cheap: 가장 싼 상품 1개를 잠깐 담아서 비율 상한이 보유보다 작게 걸리는 경우를 봐요(끝나면 빼요)
import { base, customerLogin, launch } from './lib.mjs';
import fs from 'node:fs';
const [out, port, mode] = [process.argv[2], process.argv[3] ?? '5173', process.argv[4]];
fs.mkdirSync(out, { recursive: true });
const b = await launch();
const errs = [];
const p = await (await b.newContext({ viewport: { width: 1440, height: 900 } })).newPage();
p.on('response', (r) => { if (r.url().includes('/api/') && r.status() >= 400) errs.push(`${r.status()} ${r.request().method()} ${r.url().replace(base(port), '')}`); });
p.on('pageerror', (e) => errs.push('pageerror: ' + String(e).slice(0, 160)));
await customerLogin(p, port);
await p.goto(base(port) + '/cart'); await p.waitForTimeout(1200);
// 장바구니 선택을 잠깐 "문제없는 상품 1개"로 바꿔요. 끝나면 원래대로 돌려놔요 (주문은 만들지 않아요)
const api = (url, body) => p.evaluate(async ([u, b]) => {
  const tok = () => decodeURIComponent((document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN=')) ?? '=').split('=')[1] ?? '');
  if (!tok()) await fetch('/api/csrf');
  const r = await fetch(u, b === undefined ? {} : { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': tok() }, body: JSON.stringify(b) });
  return r.json();
}, [url, body]);
const before = (await api('/api/cart')).lines;
let added = null;
if (mode === 'cheap') {
  const cheap = (await api('/api/products?sort=priceAsc')).items[0];
  const detail = await api('/api/products/' + cheap.productCode);
  const sku = detail.colors.flatMap((c) => c.sizes).find((z) => !z.soldOut)?.skuCode;
  if (sku && !before.some((l) => l.skuCode === sku)) { await api('/api/cart/items', { skuCode: sku, quantity: 1 }); added = sku; }
}
const lines = (await api('/api/cart')).lines;
// 비율이 실제로 걸리게 가장 싼 정상 상품을 골라요
const pick = [...lines].filter((l) => l.state === 'OK' && l.price).sort((x, y) => x.price - y.price)[0] ?? lines[0];
await api('/api/cart/selection', { selected: false });
if (pick) await api('/api/cart/items/' + encodeURIComponent(pick.skuCode), { quantity: 1, selected: true });
const raw = await (await p.request.get(base(port) + '/api/checkout')).json();
const ck = raw.checkout ?? raw;
const bn = ck.benefits;
const expectRule = Math.max(0, Math.floor(Math.min(ck.itemsTotal - 100, Math.floor(ck.itemsTotal * bn.pointRate / 100)) / 10) * 10);
const result = { itemsTotal: ck.itemsTotal, pointBalance: bn.pointBalance, pointRate: bn.pointRate, pointMax: bn.pointMax,
  expectedMax: Math.min(Math.floor(bn.pointBalance / 10) * 10, expectRule), problems: ck.problems };
await p.goto(base(port) + '/checkout'); await p.waitForTimeout(1800);
if (!bn.pointNote) {
  await p.click('button:has-text("모두 사용")'); await p.waitForTimeout(500);
  result.inputAfterAll = Number(await p.locator('.point-input input').inputValue());
}
result.hint = (await p.locator('.point-input').locator('xpath=ancestor::label/following-sibling::p[1]').allInnerTexts().catch(() => [])).join(' / ');
await p.locator('.point-input').scrollIntoViewIfNeeded();
await p.screenshot({ path: `${out}/checkout-point.png` });
await p.goto(base(port) + '/my/points'); await p.waitForTimeout(1500);
result.myNote = (await p.locator('.my-notes li').allInnerTexts()).find((t) => t.includes('%')) ?? null;
await p.screenshot({ fullPage: true, path: `${out}/my-points.png` });
// 휴대폰 폭
const m = await (await b.newContext({ viewport: { width: 390, height: 844 }, isMobile: true })).newPage();
await customerLogin(m, port);
await m.goto(base(port) + '/checkout'); await m.waitForTimeout(1800);
await m.locator('.point-input').scrollIntoViewIfNeeded();
result.mobileOverflow = await m.evaluate(() => document.documentElement.scrollWidth > window.innerWidth);
await m.screenshot({ path: `${out}/checkout-point-m.png` });
// 장바구니를 원래대로 (수량·선택)
if (added) await api('/api/cart/remove', { skuCodes: [added] });
const orig = before.find((l) => l.skuCode === pick?.skuCode);
if (orig) await api('/api/cart/items/' + encodeURIComponent(orig.skuCode), { quantity: orig.quantity, selected: orig.selected });
for (const l of before) if (l.skuCode !== pick?.skuCode) await api('/api/cart/items/' + encodeURIComponent(l.skuCode), { quantity: l.quantity, selected: l.selected });
const after = (await api('/api/cart')).lines;
result.cartRestored = after.length === before.length && before.every((l) => after.some((a) => a.skuCode === l.skuCode && a.quantity === l.quantity && a.selected === l.selected));
await b.close();
result.errs = errs;
console.log(JSON.stringify(result, null, 1));
