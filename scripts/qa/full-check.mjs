// 모든 화면을 돌며 API 4xx/5xx·브라우저 오류를 모으고 캡처해요. 사용: node full-check.mjs <출력폴더> <포트>
import { adminLogin, base, customerLogin, launch } from './lib.mjs';
import fs from 'node:fs';
const [out, port] = [process.argv[2], process.argv[3] ?? '5173'];
const BASE = base(port);
fs.mkdirSync(out, { recursive: true });
const b = await launch();
const report = [];
async function visit(p, name, url, after) {
  const errs = [];
  const onResp = (r) => { if (r.url().includes('/api/') && r.status() >= 400) errs.push(`${r.status()} ${r.request().method()} ${r.url().replace(BASE, '')}`); };
  const onCon = (m) => { if (m.type() === 'error') errs.push('console: ' + m.text().slice(0, 160)); };
  const onPage = (e) => errs.push('pageerror: ' + String(e).slice(0, 160));
  p.on('response', onResp); p.on('console', onCon); p.on('pageerror', onPage);
  try {
    if (url) await p.goto(BASE + url);
    await p.waitForTimeout(1600);
    if (after) { await after(p); await p.waitForTimeout(1400); }
    const empty = await p.locator('text=/데이터가 없어요|없어요\\./').count();
    await p.screenshot({ fullPage: true, path: `${out}/${name}.png` });
    report.push({ name, url, errs, emptyTexts: empty });
  } catch (e) { report.push({ name, url, errs: [...errs, 'script: ' + String(e).slice(0, 160)] }); }
  p.off('response', onResp); p.off('console', onCon); p.off('pageerror', onPage);
}
// ---------- 관리자
const a = await (await b.newContext({ viewport: { width: 1440, height: 900 } })).newPage();
await adminLogin(a, port);
const adminPages = ['orders', 'orders/all', 'orders/prepare', 'orders/waiting', 'orders/shipping', 'orders/shipping?tab=DELIVERED', 'orders/shipping?tab=ISSUE',
  'orders/shipping?tab=ACCIDENT', 'payments', 'claims', 'exchanges', 'returns', 'refunds', 'refunds?view=WORK', 'products', 'categories', 'inventory', 'promotions', 'coupons',
  'points', 'reviews', 'customers', 'customers/overview', 'customers/logins', 'customers/order-members', 'withdrawals', 'stats', 'stats?tab=sales',
  'stats?tab=products', 'stats?tab=carts', 'stats?tab=buyers', 'staff', 'staff?view=MASTER', 'agents', 'agents?tab=stats', 'agents?tab=log', 'privacy-logs', 'purchase-orders', 'purchase-orders/new', 'partners', 'inventory?view=LOW'];
for (const pg of adminPages) await visit(a, 'admin-' + pg.replace(/[^a-zA-Z0-9]+/g, '_'), '/admin/' + pg);
await visit(a, 'admin-order-detail', '/admin/orders/all', async (p) => { await p.locator('tbody tr').first().click(); });
await visit(a, 'admin-product-detail', '/admin/products', async (p) => { await p.locator('tbody a').first().click(); });
await visit(a, 'admin-promotion-detail', '/admin/promotions', async (p) => { await p.locator('tbody tr').first().click(); });
await visit(a, 'admin-coupon-detail', '/admin/coupons', async (p) => { await p.locator('tbody tr').first().click(); });
await visit(a, 'admin-inventory-adjust', '/admin/inventory', async (p) => { await p.locator('text=재고 조정 내역').first().click(); });
await visit(a, 'admin-po-detail', '/admin/purchase-orders', async (p) => { await p.locator('tbody tr').first().click(); });
await visit(a, 'admin-po-partial', '/admin/purchase-orders?status=PARTIAL_RECEIVED', async (p) => { const r = p.locator('tbody tr'); if (await r.count() && !(await r.first().innerText()).includes('없어요')) await r.first().click(); });
await visit(a, 'admin-po-from-low', '/admin/inventory?view=LOW', async (p) => {
  const boxes = p.locator('tbody input[type=checkbox]'); const n = Math.min(await boxes.count(), 3);
  for (let i = 0; i < n; i++) await boxes.nth(i).check();
  await p.locator('button:has-text("발주서 만들기")').click(); await p.waitForURL(/purchase-orders\/new/); await p.waitForTimeout(1200);
});
await visit(a, 'admin-customer-detail', '/admin/customers', async (p) => { await p.locator('tbody tr a, tbody tr button').first().click(); });
// ---------- 고객
const c = await (await b.newContext({ viewport: { width: 1440, height: 900 } })).newPage();
await visit(c, 'shop-home', '/');
await visit(c, 'shop-list', '/shop');
await visit(c, 'shop-category', '/category/OUTER');
await visit(c, 'shop-product', '/shop', async (p) => { await p.locator('a[href^="/products/"]').first().click(); });
await visit(c, 'shop-policy-terms', '/policy/terms');
await visit(c, 'shop-policy-reviews', '/policy/reviews');
await visit(c, 'shop-guest-lookup', '/guest/lookup');
await customerLogin(c, port);
for (const pg of ['my', 'my/profile', 'my/points', 'my/coupons', 'my/address', 'my/agents', 'my/reviews', 'cart', 'orders']) await visit(c, 'my-' + pg.replace(/[^a-zA-Z0-9]+/g, '_'), '/' + pg);
await visit(c, 'my-order-detail', '/orders', async (p) => { await p.locator('a[href^="/orders/"]').first().click(); });
await b.close();
fs.writeFileSync(`${out}/report.json`, JSON.stringify(report, null, 1));
const bad = report.filter((r) => r.errs.length);
console.log(`화면 ${report.length}개, 오류 있는 화면 ${bad.length}개`);
for (const r of bad) console.log(`- ${r.name}: ${r.errs.join(' | ')}`);
