# 화면 점검 스크립트 (Playwright, Edge)

데이터나 화면을 바꾸면 관리자·고객 화면 전부를 돌며 API 4xx/5xx·브라우저 오류를 모으고 캡처해요(CLAUDE.md "화면 전수 점검").

## 준비 (처음 한 번)

```bash
cd scripts/qa
npm install
```

- 서버가 켜져 있어야 해요: 백엔드(demo) + 프론트 `npm run dev`(5173).
- `.env`(저장소 맨 위)에서 `DEMO_ADMIN_PASSWORD`·`DEMO_CUSTOMER_PASSWORD`를 읽어요. 값은 출력하지 않아요.
- 데모 고객 아이디는 처음 돌릴 때 DB(shop-mysql)에서 "자체 로그인 + 활성 + 주문 가장 많은 회원"을 골라 `.local/demo-cust-id.txt`에만 저장해요(Git 제외). **DB를 새로 만들면 `.local` 폴더를 지워요.**
- 브라우저는 Edge 기본 경로. 다르면 `EDGE_PATH=실행파일경로`.

## 사용

| 스크립트 | 하는 일 | 명령 |
| --- | --- | --- |
| `full-check.mjs` | 관리자·고객 화면 약 64개 돌기 + 캡처 + `report.json` | `node full-check.mjs out 5173` |
| `sheet2.mjs` | 캡처를 6장씩 모아 `sheet00.png …` (Claude가 한 번에 보기 좋게) | `node sheet2.mjs out` |
| `session-expired.mjs` | 로그인이 사라진 뒤 장바구니 담기·구매하기 확인 | `node session-expired.mjs 5173` |
| `po-flow.mjs` | 발주 → 확정 → 부분 입고(불량) → 마감 클릭 점검. **DB에 테스트 발주가 남아요 → 테스트 DB에서만** | `node po-flow.mjs po-out 5174` |
| `agent-auto.mjs` | 마이 페이지 입구 → AI 에이전트 체험 [▶ 처음부터 자동으로] → 장바구니에 바로 보이는지. 폭 390이면 휴대폰. **데모 고객 장바구니에 상품이 남아요** | `node agent-auto.mjs agent-out 5173 1280` |
| `agent-log-check.mjs` | AI 에이전트 요청 기록 탭(기간 3개·에이전트 고르기·휴대폰) + 상품 상세 구조화 데이터(JSON-LD)가 화면·API와 같은지 | `node agent-log-check.mjs out 5173` |
| `unsel.mjs` | 점검 뒤 데모 고객 장바구니 선택 해제 | `node unsel.mjs 5173` |

정상 결과: `full-check`에서 오류 화면은 로그인 전 `/api/me` 401(고객 화면 7개, 2026-12-23 리뷰 운영 정책 추가)뿐이에요.

## 묶음 점검 (2026-12-23)

| 스크립트 | 보는 것 | DB를 바꾸나 |
| --- | --- | --- |
| `node reconcile-check.mjs <out> [포트]` | 결제 확인 > 매일 대사 | 아니요 |
| `node refund-extras-check.mjs <out> [포트] [convert]` | 계좌 송금 처리·직접 송금 전환·신청 없는 반품·판매 후 품절 칸 | `convert`를 주면 실패 환불 1건을 직접 송금으로 바꿔요 |
| `node master-data-check.mjs <out> [포트]` | 관리자 계정 > 기준 정보 5개 탭 | 아니요(보기만) |
| `node point-cap-check.mjs <out> [포트] [cheap]` | 주문서 적립금 사용 비율 상한(30%), 마이페이지 안내. cheap = 가장 싼 상품을 잠깐 담아 비율이 걸리는 경우 확인 | 장바구니 선택을 잠깐 바꾸고 끝나면 원래대로 (주문은 안 만듦) |
| `node csp-check.mjs <out> [포트=4173]` | 빌드한 화면(`npm run build` → `BACKEND_PORT=8081 npx vite preview`)에서 CSP: 토스 결제 위젯이 뜨는지, inline·다른 사이트 스크립트가 막히는지 (2026-12-24) | 장바구니 선택을 잠깐 바꾸고 끝나면 원래대로 |
