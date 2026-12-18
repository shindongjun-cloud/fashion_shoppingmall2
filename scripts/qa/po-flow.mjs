// 발주 흐름 클릭 점검: 품절 임박에서 1개 고름 → 발주서(5개) → 확정 → 정상 2 + 불량 1 입고 → 초과 입고 거절 → 재고 확인 → 잔량 마감.
// 주의: 연결된 DB에 테스트 발주 1건·재고 변화가 남아요. 실제 데모 DB가 아니라 테스트 DB에서 돌려요. 사용: node po-flow.mjs <출력폴더> <포트>
import { adminLogin, base, launch } from './lib.mjs';
import fs from 'node:fs';
const [out, port] = [process.argv[2], process.argv[3] ?? '5173'];
const BASE = base(port);
fs.mkdirSync(out, { recursive: true });
const b = await launch();
const p = await (await b.newContext({ viewport: { width: 1440, height: 900 } })).newPage();
const errs = [];
p.on('response', (r) => { if (r.url().includes('/api/') && r.status() >= 400) errs.push(`${r.status()} ${r.url().replace(BASE, '')}`); });
p.on('pageerror', (e) => errs.push('pageerror ' + e.message));
p.on('dialog', (d) => d.accept());
const shot = async (n) => { await p.waitForTimeout(900); await p.screenshot({ fullPage: true, path: `${out}/${n}.png` }); };
await adminLogin(p, port);

// 1. 품절 임박에서 입고 예정이 없는 첫 SKU 고르기
await p.goto(BASE + '/admin/inventory?view=LOW'); await p.waitForTimeout(1500);
const rows = p.locator('tbody tr:has(input[type=checkbox])');
let sku = null, before = null;
for (let i = 0; i < await rows.count(); i++) {
  const cells = await rows.nth(i).locator('td').allInnerTexts();
  if (cells[11].trim() === '-') { sku = cells[2].trim(); before = Number(cells[5].trim()); await rows.nth(i).locator('input[type=checkbox]').check(); break; }
}
if (!sku) { const cells = await rows.first().locator('td').allInnerTexts(); sku = cells[2].trim(); before = Number(cells[5].trim()); console.log('입고 예정 없는 SKU가 없어 첫 줄 사용, 입고 예정', cells[11]); await rows.first().locator('input[type=checkbox]').check(); }
console.log('고른 SKU', sku, '실재고', before);
await shot('1-low-picked');
await p.locator('button:has-text("발주서 만들기")').click(); await p.waitForURL(/purchase-orders\/new\?skus=/); await p.waitForTimeout(1500);
// 2. 발주서: 거래처 고르고 수량 5로
await p.locator('select').first().selectOption({ index: 1 });
await p.fill(`input[aria-label="${sku} 수량"]`, '5');
await shot('2-new-po');
await p.locator('button:has-text("작성 중으로 저장")').click(); await p.waitForURL(/purchase-orders\?open=/); await p.waitForTimeout(1500);
const no = decodeURIComponent(new URL(p.url()).searchParams.get('open'));
console.log('발주번호', no);
await shot('3-draft-panel');
// 3. 확정
await p.locator('.work-panel button:has-text("발주 확정")').click(); await p.waitForTimeout(1500);
console.log('확정 뒤 메시지:', await p.locator('.work-note').first().innerText());
// 4. 부분 입고: 정상 2 + 불량 1
await p.fill(`input[aria-label="1번 정상 수량"]`, '2');
await p.fill(`input[aria-label="1번 불량 수량"]`, '1');
await p.fill('input[placeholder^="거래명세서"]', 'TS-TEST-1');
await p.locator('button:has-text("입고 확정")').click(); await p.waitForTimeout(1500);
console.log('입고 뒤 메시지:', await p.locator('.work-panel .work-note').first().innerText());
console.log('상태 칸:', await p.locator('tr.row-open td').nth(2).innerText());
await shot('4-partial-received');
// 5. 초과 입고 시도: 남은 2개인데 정상 5
await p.fill(`input[aria-label="1번 정상 수량"]`, '5');
await p.locator('button:has-text("입고 확정")').click(); await p.waitForTimeout(1200);
console.log('초과 입고 메시지:', await p.locator('.work-panel .work-note').first().innerText());
// 6. 재고 화면: 실재고 +2, 불량 +1, 입고 예정 2
await p.goto(BASE + '/admin/inventory?keyword=' + encodeURIComponent(sku)); await p.waitForTimeout(1500);
const cells = await p.locator('tbody tr').first().locator('td').allInnerTexts();
console.log('재고 줄: 실재고', cells[4], '불량', cells[8], '입고 예정', cells[10]);
await shot('5-inventory-after');
// 7. 잔량 마감
await p.goto(BASE + '/admin/purchase-orders?open=' + encodeURIComponent(no)); await p.waitForTimeout(1500);
await p.locator('button:has-text("잔량 마감")').click();
await p.fill('input[placeholder^="예: 원단"]', '테스트: 잔량 생산 불가');
await p.locator('.pack-form button:has-text("마감")').click(); await p.waitForTimeout(1500);
console.log('마감 뒤 상태 칸:', await p.locator('tr.row-open td').nth(2).innerText());
await shot('6-closed');
await p.goto(BASE + '/admin/partners'); await shot('7-partners');
console.log('API·화면 오류', errs.length ? errs : '없음');
await b.close();
