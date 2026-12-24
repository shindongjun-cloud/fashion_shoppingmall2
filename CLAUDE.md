# CLAUDE.md

Claude Code가 이 저장소에서 일할 때 세션마다 자동으로 읽는 안내서예요. 짧게 유지하고, 자세한 내용은 아래 문서를 봐요.
(옛 안내서 — Next.js·Prisma·재설계 기록 — 는 `docs/archive/CLAUDE-2026-12-01.md`에 보관만 해요. 지금 작업에는 쓰지 않아요.)

## 세션을 시작하면 먼저

1. `docs/handoff.md` — 끝난 것, 다음 할 일, 다른 PC 세팅 방법 (기준 문서)
2. 필요하면 `docs/worklog.md` — 무엇을 왜 만들었는지 절별 기록
3. 설계 기준은 `docs/design/reduced/` (축소 설계 96개 테이블 = DB 96개, 2026-12-23 개정). 테이블·칸을 더하면 도메인 문서 표에 직접 넣고 개정 이력을 남겨요(README)

사용자는 **집 PC와 학원 PC**를 오가요. Claude의 메모리는 PC마다 따로라서, 이어서 할 내용은 반드시 handoff·worklog에 적고 커밋·push해야 다른 PC에서 보여요.

## 저장소

| 항목 | 값 |
| --- | --- |
| 원격 | `origin2` = github.com/shindongjun-cloud/fashion_shoppingmall2, 브랜치 `main` (`origin`은 옛 저장소, 쓰지 않음) |
| 백엔드 | `backend/` Spring Boot 4.2, JdbcClient, Flyway(V1~V43), MySQL 8.4 |
| 프론트 | `frontend/` React + Vite (5173) |
| 옛 파일 | 맨 위의 `package.json`·`prisma/`·`src/`(Next.js)는 옛 버전이라 쓰지 않아요 |
| 사진 | `scripts/photo-import.cjs`, `scripts/photo-colors.cjs`·`photo-colors.json` (사진별 컬러) |

## 서버 켜기

```bash
docker compose up -d        # 저장소 맨 위. MySQL shop-mysql(3308) + Mailpit 데모 메일함(http://localhost:8025)
cd backend && ./gradlew bootRun --args='--spring.profiles.active=demo'
cd frontend && npm run dev  # http://localhost:5173
```

- **학원 PC**는 8080을 오라클이 써요 → 백엔드에 `--server.port=8081`을 더하고, 프론트는 `BACKEND_PORT=8081 npm run dev`.
- demo 프로필: 메일·문자는 Mailpit으로(실제 발송 없음), 가짜 택배사(집하 뒤 2분마다 상태 진행). **인증번호는 화면에 안 보여요** → 데모 메일함 http://localhost:8025 에서 봐요(2026-12-24 외부 보안 점검 뒤). demo 백엔드는 `127.0.0.1`에만 열려요(같은 와이파이의 다른 기기는 못 붙음, 보안 점검 2차).

## 테스트

| 대상 | 명령 |
| --- | --- |
| 백엔드 | `cd backend && ./gradlew test` (Testcontainers, 별도 DB. 2026-12-24 기준 194개 통과. 속도 제한은 테스트에서 꺼져 있고 `RateLimitTest`만 켜요) |
| 프론트 | `npx tsc -b`, `npm run lint`, `npm run build` |
| 보안 | 증거표 `docs/security-tests.md`(항목별 테스트 이름). CSP는 빌드한 화면에만 있어서 `npm run build` → `npx vite preview`(4173) → `scripts/qa/csp-check.mjs` |

## 데모 데이터와 DB

- 상품 104개·고객 500명은 **DB가 비었을 때만** 들어가요. 상품·사진을 바꾸면 DB를 새로 만들어야 해요(`docker compose down -v`).
- 주문이 0건이면 **2026-01-01부터 지금까지 운영한 기록**(주문·배송·반품·리뷰·행사·쿠폰·장바구니·상담 메모·재고 조정 등, 주문 약 2,500건)도 만들어요(`DemoHistorySeeder`, 약 17분, `shop.demo.history`). 실제 서비스 코드를 DB 시계를 옮겨 가며 불러요. 미래 날짜 기록은 만들지 않아요. 이미 기록이 있으면 켤 때 마지막 활동 뒤로 빈 날만 이어서 채워요(3시간 넘게 지났을 때, worklog 31절). 일부러 비운 표 5개는 worklog 26·28절.
- 화면 전수 점검: 데이터·화면을 바꾸면 관리자·고객 화면 전부(약 67개, 통계 탭·상세·발주 포함)를 Playwright(`scripts/qa/full-check.mjs`, 사용법 `scripts/qa/README.md`)로 돌며 API 4xx/5xx·브라우저 오류를 모으고 캡처를 직접 봐요. "끝"이라고 하기 전에 전부 (2026-12-18 사용자 요청).
- `down -v`는 DB를 지워요 → **먼저 사용자에게 묻고, 백업**(`projects/db-backups/`) 뒤에 해요.
- 새 마이그레이션은 서버를 켤 때 Flyway가 자동 적용해요. 이미 적용된 마이그레이션 파일은 고치지 않아요.
- 관리자 로그인(demo): admin1@example.com + `DEMO_ADMIN_PASSWORD` + 데모 메일함으로 온 인증번호(로그인 화면은 이메일을 미리 채우지 않아요). OTP 앱 없음(2026-12-17 사용자 결정). 실제 운영 기본값은 OTP(`shop.admin.login-mode`). 화면 점검 스크립트는 메일함 API에서 번호를 꺼내요(`scripts/qa/lib.mjs`).

## .env

Git에 없어요(USB로 옮김). 값은 절대 출력하지 않고 이름만 확인해요. 백엔드가 쓰는 키: `MYSQL_ROOT_PASSWORD`, `SHOP_DB_OWNER_PASSWORD`, `SHOP_DB_APP_PASSWORD`, `SHOP_ENC_KEY`, `SHOP_HASH_KEY`, `DEMO_ADMIN_PASSWORD`, `DEMO_CUSTOMER_PASSWORD`, `TOSS_SECRET_KEY`·`NEXT_PUBLIC_TOSS_CLIENT_KEY`(토스 **테스트** 키만). 선택: `SHOP_TRUSTED_PROXIES`, `SHOP_PUBLIC_BASE_URL`(배포 주소, sitemap 링크용), `SHOP_RATE_LIMIT_ENABLED`(기본 true, IP별 요청 속도 제한), `SHOP_COOKIE_SECURE`(https 배포 때 true, 안 켜면 https 주소로는 서버가 안 켜짐).

## 작업 규칙 (사용자가 정한 것, 항상 지킴)

- **한국어**, 초보자도 이해할 쉬운 말. 코드 주석도 한국어.
- 문제·결과는 **표**로 보여 줘요. 추천은 **하나만** 이유와 함께.
- **실제 값으로 확인**하고, 돌려 보지 않은 것을 "문제없음"이라고 쓰지 않아요(과장 금지). 내 실수도 숨기지 않고 보고해요.
- 미루거나 줄인 것은 **이유**를 같이 적어요(막혀서인지, 내 우선순위 판단인지).
- 법률 사항은 단정하지 않고 **"검증 필요"**로 표시해요.
- 사용자 말이 이전 결정과 부딪히면 그냥 따르지 말고 의견·해결안을 내요.
- **커밋·push는 사용자가 말할 때만**. 커밋 메시지는 한국어.
- 비밀번호·키·OTP·세션 토큰은 출력하지 않고, 비밀번호 길이도 말하지 않아요.
- DB 삭제처럼 되돌릴 수 없는 일은 먼저 물어요.

## 데모라서 가짜인 부분 (실제 운영 전 검증 필요)

| 부분 | 지금 | 실제 운영에 필요한 것 |
| --- | --- | --- |
| 메일·문자 | Mailpit 데모 메일함, 문자는 `<번호>@sms.demo` 메일 | 메일·문자 발송 업체 계약 |
| 휴대폰 인증 | 인증번호로 번호 소유만 확인 | 법적 본인 인증(PASS·NICE) 사업자 계약 |
| 택배 | 가짜 택배사(`CarrierSync`) | 택배사 조회 API |
| 결제 | 토스 테스트 키 | 토스 실가맹 계약·웹훅 |
| 약관 | 데모 문구(구매 조건 1.2 반송비 포함) | 법률 검토 |
