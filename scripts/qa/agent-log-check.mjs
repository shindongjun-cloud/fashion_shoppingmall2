// AI 에이전트 요청 기록 탭 + 상품 구조화 데이터 점검. 사용: node agent-log-check.mjs <출력폴더> <포트>
// - 요청 기록: 기간 3개 캡처, API 숫자 저장, 방문 결과 카드, 첫 방문 타임라인, 에이전트 고르기, 휴대폰 화면
// - 상품 상세: JSON-LD(<script type="application/ld+json">)를 읽어서 이름·가격·옵션 수·별점이 화면과 같은지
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
const result = { timings: {}, errs };
await p.goto(base(port) + '/admin/agents?tab=log'); await p.waitForTimeout(1500);
for (const [days, tab] of [[1, '오늘'], [7, '최근 7일'], [30, '최근 30일']]) {
  const t0 = Date.now();
  const r = await p.request.get(base(port) + '/api/admin/agents/activity?days=' + days);
  result.timings[days] = Date.now() - t0;
  const j = await r.json();
  result['d' + days] = { summary: j.summary, demoRows: j.demoRows, visits: j.visits.length, products: j.products.length, top: j.products[0], actions: j.actions, outcomes: j.outcomes, leftSearches: j.leftSearches,
    visitTags: j.visits.slice(0, 5).map((v) => `${v.entry}/${v.outcome}`) };
  await p.click(`.agent-stats .seg button:has-text("${tab}")`); await p.waitForTimeout(1200);
  await p.screenshot({ fullPage: true, path: `${out}/log-${days}.png` });
}
result.kpis = await p.locator('.kpi').allInnerTexts();
// 방문 결과 카드 (화면 글자와 캡처)
const oc = p.locator('.todo-card:has(h2:has-text("방문 결과"))');
result.outcomeCard = (await oc.innerText()).slice(0, 900);
await oc.scrollIntoViewIfNeeded();
await p.screenshot({ path: `${out}/outcome.png`, clip: await p.locator('.agent-grid').first().boundingBox() });
result.firstVisit = (await p.locator('details.visit').first().innerText()).slice(0, 900);
const first = p.locator('details.visit').first();
await first.scrollIntoViewIfNeeded();
await p.screenshot({ path: `${out}/timeline.png`, clip: await first.boundingBox() });
// 에이전트 고르기
const opts = await p.locator('.agent-filter select option').allInnerTexts();
result.clientOptions = opts;
if (opts.length > 2) { await p.selectOption('.agent-filter select', { index: 2 }); await p.waitForTimeout(1200); result.filtered = await p.locator('.kpi').first().innerText(); await p.screenshot({ fullPage: true, path: `${out}/log-filtered.png` }); }
// 휴대폰
const m = await (await b.newContext({ viewport: { width: 390, height: 844 }, storageState: await ctx.storageState() })).newPage();
await m.goto(base(port) + '/admin/agents?tab=log'); await m.waitForTimeout(2000);
await m.screenshot({ fullPage: true, path: `${out}/log-mobile.png` });
// 상품 상세 JSON-LD (로그인 없는 손님 화면)
const g = await (await b.newContext({ viewport: { width: 1280, height: 900 } })).newPage();
const top = result.d30?.top?.productCode ?? null;
const code = top ?? (await (await g.request.get(base(port) + '/api/products?page=1')).json()).items[0].productCode;
await g.goto(base(port) + '/products/' + code); await g.waitForTimeout(2500);
const ld = await g.locator('script[type="application/ld+json"]').allTextContents();
const api = await (await g.request.get(base(port) + '/api/products/' + code)).json();
const rev = await (await g.request.get(base(port) + `/api/products/${code}/reviews`)).json();
const j = ld.length ? JSON.parse(ld[0]) : null;
result.jsonld = j && {
  scripts: ld.length, name: j.name, nameMatches: j.name === api.productName, price: j.offers[0]?.price, priceMatches: j.offers[0]?.price === api.price,
  offers: j.offers.length, skus: api.colors.reduce((a, c) => a + c.sizes.length, 0),
  inStock: j.offers.filter((o) => o.availability.endsWith('InStock')).length, soldOutApi: api.colors.reduce((a, c) => a + c.sizes.filter((s) => s.soldOut).length, 0),
  rating: j.aggregateRating ?? null, reviewApi: { count: rev.count, average: rev.average }, images: j.image.length, url: j.url, category: j.category,
};
await b.close();
fs.writeFileSync(`${out}/result.json`, JSON.stringify(result, null, 1));
console.log(JSON.stringify(result, null, 1));
