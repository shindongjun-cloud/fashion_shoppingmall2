import { base, customerLogin, launch } from './lib.mjs';
// 로그인이 서버에서 사라졌을 때(만료·DB 초기화) 담기·구매하기 확인. 사용: node session-expired.mjs <포트>
const port = process.argv[2] ?? '5173';
const BASE = base(port);
const b = await launch();
async function tryAdd(p, label) {
  const log = [];
  p.on('response', (r) => { if (r.url().includes('/api/') && r.request().method() !== 'GET') log.push(`${r.request().method()} ${r.status()} ${r.url().replace(BASE, '')}`); });
  await p.goto(BASE + '/products/26FW-SETUPST003'); await p.waitForTimeout(1500);
  await p.locator('.pd-size button, button:has-text("M(95)")').filter({ hasText: 'M(95)' }).first().click().catch(() => {});
  await p.locator('button.pd-add').click(); await p.waitForTimeout(1500);
  const msg = await p.locator('.form-error, .pd-error, [role=alert]').allInnerTexts().catch(() => []);
  console.log(label, '|', log.join(' ; ') || '요청 없음', '|', msg.join(' / '));
}
const g = await (await b.newContext()).newPage(); await tryAdd(g, '비회원');
const m = await (await b.newContext()).newPage();
await customerLogin(m, port);
await tryAdd(m, '방금 로그인한 회원');
await m.context().clearCookies(); // DB를 새로 만들어 세션이 사라진 것과 같은 상태 (화면은 그대로)
await m.locator('button.pd-add').click(); await m.waitForTimeout(1500);
console.log('첫 클릭 메시지:', (await m.locator('body').innerText()).match(/로그인 시간이[^\n]*|서버 응답 \d+/)?.[0] ?? '없음');
console.log('헤더 로그인 상태(로그인 링크 보이면 로그아웃됨):', await m.locator('a[href="/login"]').count());
await m.locator('button.pd-add').click(); await m.waitForTimeout(1500);
console.log('다시 담기 뒤 장바구니 줄 수(비회원):', await m.evaluate(() => (JSON.parse(localStorage.getItem(Object.keys(localStorage).find(k => k.includes('cart')) || 'x') || '[]') || []).length));
await m.locator('button.pd-buy-now').click(); await m.waitForTimeout(1500); console.log('구매하기 뒤 주소:', new URL(m.url()).pathname);
console.log('세션 사라진 뒤 처음 담기 메시지 |', await m.locator('body').innerText().then(t => (t.match(/서버 응답 \d+|로그인[^\n]{0,40}/) || ['메시지 없음'])[0]));
await b.close();
