# 이어서 작업하기 (다른 컴퓨터용 메모)

마지막 갱신: 2026-12-05 (집) · 저장소 `fashion_shoppingmall2` (원격 이름 `origin2`), 브랜치 `main`

## 지금까지 끝난 것

| 순서 | 내용 | 커밋 |
| --- | --- | --- |
| 1 | 축소 설계 SQL(94개 테이블) + Flyway | 5c94361 |
| 2 | 상품: 조회 API + 데모 남성복 + 목록·상세 화면 | 30bf1a6 |
| 3 | 고객: 데모 회원 500명, 회원 쓰기 함수 | b9b06c9 |
| 4 | 회원가입·로그인, 상품 여러 컬러, 관리자 로그인(OTP) | fc682cb |
| 5 | 장바구니, 주문서·토스 테스트 결제, 주문 내역·상세 (테스트 46개 통과) | e3c4497 |
| 6 | 관리자 주문 관리 1단계: 주문 대시보드·배송 준비중·배송 대기 화면(카페24 참고), 출고 지시·배송 보류/해제·출고 취소, V20 (테스트 55개 통과) | (이 커밋) |

### 6번 정리 (2026-12-05 정한 것)
- 출고 지시 = 출고(상자) + 출고 상품(예약 연결) + 주문 상품 "결제 완료 → 상품 준비 중"을 한 번에. 주문 하나 = 상자 하나, 예약 위치가 여러 곳이면 위치마다 나눔. 부분 출고 없음
- 처리 필요 "출고 보류" 메모가 있으면 지시 불가. 보류는 출고 지시 전만, 해제 = 메모 처리 완료
- 출고 취소: 포장 완료까지만, 사유 필수. 주문 상품은 결제 완료로 되돌리고(사유 SHIPMENT_CANCEL, V20) 재고 예약은 그대로
- 실제 출고 SKU는 지시 때 주문 SKU로 채움 → 피킹 바코드로 덮어쓸 예정(출고 완료 때 T17이 비교)
- 역할: 보기·보류 = SUPER·CS·WAREHOUSE / 출고 지시·취소 = SUPER·WAREHOUSE. 목록은 가린 이름만, 휴대폰 검색은 번호 전체만
- 여러 건은 주문(출고)마다 따로 처리해서 "성공 N / 실패 M(이유)"로 보여 줌
- 오후 회차 기준 13시(`AdminOrderService.PM_ROUND_FROM_HOUR`)
- 테스트 한계: 테스트 DB 연결이 1개라 "동시 지시" 테스트는 실제로는 차례로 실행됨(행 잠금 + UK에 기대요)

## 다음 할 일 (순서대로)

1. **관리자 주문 관리 남은 것**: 피킹(바코드)·포장 사진·택배 집하("배송중 처리", 재고 차감), 관리자 결제 취소(전액), "확인 필요(UNKNOWN)" 결제 처리 화면. 화면에 데이터를 보려면 결제 완료 주문이 필요(카드 테스트 결제는 실제 카드사 창이라 직접 해야 함)
2. **내 사진 넣기**: 사용자가 사진을 `my-photos/`에 모으는 중. 계획: 파일 이름 `카테고리_상품번호_컬러.jpg`, 900×1200으로 줄여 `frontend/public/products/`, `scripts/photo-pick.mjs`에 읽기 추가, 출처 표시 구분(Unsplash / 직접 촬영 / AI 생성), 데모 DB 다시 만들기(먼저 백업)
3. 미룬 것: 비회원 주문, 주소 검색 API, 토스 웹훅, 관리자 잠금 해제·재발급 화면, OTP 재사용 방지, 프록시 IP 처리, 장바구니 매일 정리 작업

## 서버 켜기 (Windows 기준)

```bash
docker compose up -d                       # 저장소 맨 위. MySQL shop-mysql (포트 3308)
cd backend
./gradlew bootRun --args='--spring.profiles.active=demo --server.port=8081'
cd ../frontend
npm install                                # 처음 한 번 (토스 SDK가 새로 들어옴)
BACKEND_PORT=8081 npm run dev              # http://localhost:5173
```

- 학원 PC는 8080을 오라클 컨테이너가 써서 백엔드를 **8081**로 켜요. 8080이 비어 있으면 그냥 `./gradlew bootRun --args='--spring.profiles.active=demo'` + `npm run dev`도 돼요.
- 처음 켜면 Flyway가 V1~V19를 적용하고, demo 프로필이 데모 상품·회원 500명을 넣어요(이미 있으면 건너뜀).
- 서버를 끌 때: PowerShell `Get-NetTCPConnection -LocalPort 8081 | Stop-Process`

## .env (Git에 없음, USB로 옮김)

필요한 이름: `MYSQL_ROOT_PASSWORD`, `SHOP_DB_OWNER_PASSWORD`, `SHOP_DB_APP_PASSWORD`, `SHOP_ENC_KEY`, `SHOP_HASH_KEY`, `DEMO_ADMIN_PASSWORD`, `DEMO_CUSTOMER_PASSWORD`, `UNSPLASH_ACCESS_KEY`, `NEXT_PUBLIC_TOSS_CLIENT_KEY`(test_gck_…), `TOSS_SECRET_KEY`(test_gsk_…)

- 암호화 키(`SHOP_ENC_KEY`/`SHOP_HASH_KEY`)가 다르면 그 컴퓨터 DB의 개인정보를 못 읽어요. 같은 .env를 쓰거나 DB를 새로 만들어요(`docker compose down -v && docker compose up -d`).
- 토스 키는 따옴표로 감싸져 있어도 서버가 떼고 읽어요.

## 알아 둘 것

- 토스 문서 테스트 키로는 카드·토스페이 결제를 자동으로 끝까지 할 수 없어요(카드는 실제 카드사 창, 토스페이는 휴대폰 앱 로그인). 결제 완료 흐름은 `FakeToss`로 테스트해요.
- 테스트 회원 moodwee938에 시험 주문 8건(모두 취소)이 있어요. 주문·결제 기록은 지우지 않는 설계라 그대로 둬요.
- `docs/design/reduced/review/`는 커밋하지 않아요(QA 자료). 필요하면 USB로 옮겨요.
- 문제 보고는 표로, 법률 내용은 "검증 필요"로, 선택지 대신 추천 하나.
