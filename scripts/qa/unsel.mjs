// 데모 고객 장바구니를 "전체 선택 해제"로 되돌려요(점검 뒤 정리용). 장바구니가 비어 있으면 할 일 없음. 사용: node unsel.mjs <포트>
import { base, customerLogin, launch } from './lib.mjs';
const port = process.argv[2] ?? '5173';
const BASE = base(port);
const b = await launch();
const c = await (await b.newContext()).newPage();
await customerLogin(c, port);
await c.goto(BASE + '/cart'); await c.waitForTimeout(1500);
const all = c.locator('label:has-text("전체 선택") input[type=checkbox]');
if (!(await all.count())) { console.log('장바구니가 비어 있어요'); await b.close(); process.exit(0); }
if (await all.isChecked()) { await all.click(); await c.waitForTimeout(2000); }
console.log('전체 선택 해제됨: ' + !(await all.isChecked()));
await b.close();
