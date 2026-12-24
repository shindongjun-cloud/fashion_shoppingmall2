// 점검 스크립트 공용: 저장소 맨 위 .env 읽기, 브라우저(Edge) 열기, 데모 고객 로그인 아이디
// 비밀번호·아이디는 화면·콘솔에 출력하지 않아요.
import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright-core';

const here = path.dirname(fileURLToPath(import.meta.url));
export const REPO = path.resolve(here, '..', '..');
const envText = fs.readFileSync(path.join(REPO, '.env'), 'utf8');

/** .env 값 (따옴표는 뗌) */
export function env(key) {
  const m = envText.match(new RegExp(`^${key}=(.*)$`, 'm'));
  if (!m) throw new Error(`.env에 ${key}가 없어요`);
  return m[1].trim().replace(/^["']|["']$/g, '');
}

/** Edge로 열어요. 다른 브라우저를 쓰려면 EDGE_PATH에 실행 파일 경로를 넣어요 */
export function launch() {
  const executablePath = process.env.EDGE_PATH ?? 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
  return chromium.launch({ executablePath });
}

export const base = (port) => `http://localhost:${port ?? '5173'}`;

/**
 * 데모 고객 로그인 아이디: scripts/qa/.local/demo-cust-id.txt (Git 제외).
 * 없으면 DB(shop-mysql)에서 "자체 로그인 + 활성 + 주문 가장 많은 회원" 1명을 골라 파일에만 저장해요.
 * DB를 새로 만들면 .local 폴더를 지우면 다시 골라요.
 */
export function demoCustomerId() {
  const file = path.join(here, '.local', 'demo-cust-id.txt');
  if (fs.existsSync(file)) return fs.readFileSync(file, 'utf8').trim();
  const sql = `SELECT lm.login_id FROM login_method lm JOIN member m ON m.member_id = lm.member_id
    WHERE lm.login_method_type = 'LOGIN_METHOD_TYPE.OWN' AND lm.status = 'LOGIN_METHOD_STATUS.ACTIVE' AND m.status = 'MEMBER_STATUS.ACTIVE'
    ORDER BY (SELECT COUNT(*) FROM orders o WHERE o.customer_id = m.member_id) DESC, m.member_id LIMIT 1`;
  const id = execFileSync('docker', ['exec', '-e', 'MYSQL_PWD', 'shop-mysql', 'mysql', '-ushop_owner', 'shop', '-N', '-e', sql],
    { env: { ...process.env, MYSQL_PWD: env('SHOP_DB_OWNER_PASSWORD') }, encoding: 'utf8' }).trim();
  if (!id) throw new Error('데모 고객을 찾지 못했어요 (DB가 비었나요?)');
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, id);
  return id;
}

export const DEMO_ADMIN_EMAIL = 'admin1@example.com';
const MAILPIT = process.env.MAILPIT_URL || 'http://localhost:8025';

/**
 * 데모 메일함(Mailpit)에서 since 뒤에 to로 온 메일 중 제목에 word가 있는 것의 6자리 숫자.
 * 2026-12-24 보안 점검 뒤 인증번호가 화면에 없어서, 사람처럼 메일함에서 꺼내요 (번호는 출력하지 않아요)
 */
export async function mailCode(to, word, since, timeoutMs = 15000) {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    const r = await fetch(MAILPIT + '/api/v1/messages?limit=20').then((x) => x.json()).catch(() => null);
    const hit = r?.messages?.find((m) => new Date(m.Created).getTime() >= since - 1000
      && m.To?.some((t) => t.Address?.toLowerCase() === to.toLowerCase()) && m.Subject?.includes(word));
    const code = hit?.Subject?.match(/(\d{6})/)?.[1];
    if (code) return code;
    await new Promise((res) => setTimeout(res, 500));
  }
  throw new Error(`데모 메일함에서 "${word}" 메일을 찾지 못했어요 (docker compose up -d로 Mailpit이 켜져 있나요?)`);
}

/** 관리자 로그인 (demo: 이메일 + 비밀번호 + 데모 메일함으로 온 인증번호) */
export async function adminLogin(page, port) {
  await page.goto(base(port) + '/admin/login'); await page.waitForTimeout(800);
  await page.fill('input[autocomplete=username]', DEMO_ADMIN_EMAIL);
  await page.fill('input[type=password]', env('DEMO_ADMIN_PASSWORD'));
  const since = Date.now();
  await page.click('text=인증번호 받기');
  const code = await mailCode(DEMO_ADMIN_EMAIL, '관리자 로그인 인증번호', since);
  await page.fill('input[autocomplete=one-time-code]', code);
  await Promise.all([page.waitForURL(/\/admin\/orders/), page.click('button.btn-main')]);
}

/** 데모 고객 로그인 */
export async function customerLogin(page, port) {
  await page.goto(base(port) + '/login'); await page.waitForTimeout(800);
  await page.fill('input[autocomplete=username]', demoCustomerId());
  await page.fill('input[autocomplete=current-password]', env('DEMO_CUSTOMER_PASSWORD'));
  await Promise.all([page.waitForURL((u) => !u.pathname.startsWith('/login')), page.click('button[type=submit].btn-main')]);
}
