// 묶음 6 환불 화면 점검. 사용: node refund-extras-check.mjs <출력폴더> <포트> [convert]
// 환불 관리 > 계좌 송금 처리, 결제 확인(직접 송금 전환 버튼), 반품 관리(신청 없는 반품), 재고 관리(판매 후 품절 칸)를 PC·휴대폰으로 열어
// API 4xx/5xx·브라우저 오류·가로 넘침을 모으고 캡처해요. 세 번째 인자 convert를 주면 실패 환불 1건을 화면에서 직접 송금으로 바꿔 봐요(데모 데이터가 바뀌어요)
import { adminLogin, base, launch } from './lib.mjs';
import fs from 'node:fs';
const [out, port, mode] = [process.argv[2], process.argv[3] ?? '5173', process.argv[4]];
fs.mkdirSync(out, { recursive: true });
const b = await launch();
const result = { errs: [] };
for (const [name, vp] of [['pc', { width: 1440, height: 900 }], ['mobile', { width: 390, height: 844 }]]) {
  const ctx = await b.newContext({ viewport: vp });
  const p = await ctx.newPage();
  p.on('response', (r) => { if (r.url().includes('/api/') && r.status() >= 400 && !r.url().endsWith('/api/me')) result.errs.push(`${name} ${r.status()} ${r.url().replace(base(port), '')}`); });
  p.on('pageerror', (e) => result.errs.push(`${name} pageerror: ` + String(e).slice(0, 160)));
  p.on('dialog', (d) => d.dismiss());
  await adminLogin(p, port);
  const shot = async (file) => {
    result[`${name}-${file}-scroll`] = await p.evaluate(() => document.documentElement.scrollWidth);
    await p.screenshot({ path: `${out}/${file}-${name}.png`, fullPage: true });
  };

  // 1) 결제 확인: 실패 취소 줄의 "직접 송금으로"
  await p.goto(base(port) + '/admin/payments');
  await p.waitForSelector('h2:has-text("결제 취소 확인 필요")', { timeout: 60000 });
  await p.waitForFunction(() => /결제 취소 확인 필요\s*\d/.test(document.body.innerText), null, { timeout: 60000 });
  result[`${name}-convertButtons`] = await p.locator('button:has-text("직접 송금으로")').count();
  if (name === 'pc' && mode === 'convert' && result['pc-convertButtons'] > 0) {
    await p.locator('input[aria-label="직접 송금 전환 사유"]').first().fill('데모 결제라 카드 취소 불가(NOT_CANCELABLE_PAYMENT) → 계좌 송금');
    await p.locator('button:has-text("직접 송금으로")').first().click();
    await p.waitForSelector('.welcome, .form-error', { timeout: 30000 });
    result.convertNotice = await p.locator('.welcome, .form-error').first().innerText();
    await p.waitForTimeout(800);
  }
  await shot('payments');

  // 2) 환불 관리 > 계좌 송금 처리
  await p.goto(base(port) + '/admin/refunds?view=WORK');
  await p.waitForSelector('h2:has-text("계좌 송금")', { timeout: 60000 });
  await p.waitForTimeout(800);
  result[`${name}-work`] = (await p.locator('.refund-work').innerText()).slice(0, 900);
  await shot('refund-work');

  // 3) 반품 관리: 신청 없는 반품 열기
  await p.goto(base(port) + '/admin/returns');
  await p.waitForSelector('button:has-text("신청 없는 반품")', { timeout: 60000 });
  await p.click('button:has-text("신청 없는 반품")');
  await p.waitForTimeout(600);
  result[`${name}-unrequested`] = (await p.locator('.unrequested').innerText()).slice(0, 400);
  await shot('returns-unrequested');

  // 4) 재고 관리: 첫 SKU 줄 → 판매 후 품절 칸 → 예약 주문 보기(조회만)
  await p.goto(base(port) + '/admin/inventory');
  await p.waitForSelector('table.admin-table tbody tr', { timeout: 60000 });
  await p.locator('table.admin-table tbody tr').first().click();
  await p.waitForSelector('h3:has-text("판매 후 품절 취소")', { timeout: 30000 });
  await p.click('button:has-text("예약한 주문 보기")');
  await p.waitForTimeout(800);
  result[`${name}-soldout`] = (await p.locator('.work-step:has(h3:has-text("판매 후 품절 취소"))').innerText()).slice(0, 400);
  await shot('inventory-soldout');
  await ctx.close();
}
await b.close();
fs.writeFileSync(`${out}/result.json`, JSON.stringify(result, null, 2));
console.log(JSON.stringify(result, null, 2));
