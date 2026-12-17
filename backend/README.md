# backend — Spring Boot 4.2 · Java 25 · MySQL 8.4

## 처음 한 번
1. Docker Desktop 켜기
2. 저장소 맨 위 `.env`에 `.env.example`의 "Spring Boot + MySQL" 항목 채우기 (비밀값은 채팅·Git에 올리지 않기)
3. 저장소 맨 위에서 `docker compose up -d` → 개발용 MySQL `shop-mysql` (포트 3308)

## 실행
```bash
cd backend
./gradlew bootRun                                         # http://localhost:8080
./gradlew bootRun --args='--spring.profiles.active=demo'  # + 데모 데이터 (이미 있으면 건너뜀)
./gradlew test                                            # 일회용 MySQL 컨테이너로 통합 테스트
```
- Java 25가 없으면 Gradle이 자동으로 내려받아요. Gradle을 돌리는 Java(JAVA_HOME)는 17 이상이면 돼요.
- 첫 실행 때 Flyway가 테이블 94개 · 트리거 147개(V14 143 + V37 4) · 공통 코드 · 기초 데이터를 만들어요 (약 30초).

## DB 규칙
- **테이블의 기준은 `sql/` 폴더**예요. 문서·생성기로 `sql/`을 고친 뒤 `node sql/gen/to-flyway.js`로 `src/main/resources/db/migration/V1~V15`에 복사해요. 복사본은 직접 고치지 않아요.
- `V16__base_data.sql`(시스템 계정·기본 역할 6개·관리자 보안 서약)부터는 백엔드에만 있는 파일이에요.
  - 트리거를 다시 만든 파일: `V21`(T17 포장 전 피킹 필수, IV-86), `V25`·`V28`(T8 `sp_t8_apply`: 결제 이력 사유 유지, 부분 취소 뒤 나머지 취소 500 수정), `V29`(T3 구매 확정 적립 원장 1442 수정), `V30`(T2 결제 완료 관문: 주문 쿠폰·배송비 쿠폰을 나눠 비교), `V37`(T20 할인 행사 고정·상품당 확정 행사 1개 — 새 트리거 4개·함수 1개, 2026-12-17 원본에도 반영).
    **`sql/gen/triggers` 원본에 반영함 (2026-12-06)**: `node sql/gen/build-triggers.js`로 만든 `sql/ddl/91_triggers.sql`의 이 블록들이 V21·V28·V29·V30과 글자까지 같고, 나머지는 V14와 같아요.
    단, `to-flyway.js`는 돌리지 마세요 — V14 복사본이 바뀌면 이미 만든 DB에서 Flyway가 멈춰요. 새로 시작할 때(V1~V15를 다시 만들 때)만 V21·V25·V28~V30을 함께 정리해요.
  - `V27__claim_reasons.sql`·`V24`·`V33__claim_reason_accident.sql`(택배 분실·반송 귀책 사유 4개): 반품·교환·취소·배송 사고 사유 데이터. 시스템 관리자(V16)로 감사 기록을 남겨서 백엔드 전용으로 둬요.
  - `V20__shipment_cancel_reason.sql`(공통 코드 "출고 취소"), `V23__packing_photo_destroyed.sql`(포장 사진 파기 일시·송장 등록 일시, CHECK 변경), `V26__confirm_soon_unique.sql`(구매 확정 예정 알림 고유키), `V31__coupon_compensation_per_kind.sql`(보상 쿠폰은 종류마다 발급 중 1개), V19의 공통 코드 2개(카드사 기타·카드 구분 미확인):
  - `V32__admin_otp_last_step.sql`(OTP 재사용 방지 칸): 설계 문서 10·spec에 반영. 감사 트리거는 V14 그대로라 생성기의 `ADDED_LATER` 목록으로 이 칸을 트리거에서 뺐어요.
    **설계 문서 표(05·06·07) → `sql/gen/spec` → `sql/ddl`·`sql/data`에 반영함 (2026-12-06)**. 시험 DB에 `sql/`을 처음부터 실행한 것과 Flyway DB를 칸·인덱스·CHECK·트리거 이름·공통 코드로 대조해 같음을 확인했어요(V31은 개발 DB에 아직 안 들어가서 그 한 칸만 달랐음).
- 이미 적용한 V 파일을 고치면 Flyway가 멈춰요("Migrations have failed validation"). 출시 전에는 개발 DB를 새로 만들어요:
  `docker compose down -v && docker compose up -d`
- JPA는 `ddl-auto=validate`: 테이블을 만들거나 고치지 않고 엔티티와 맞는지 확인만 해요.
- DB 계정: `shop_owner`(Flyway, 테이블·트리거 생성) / `shop_app`(앱, 읽기·쓰기만. 트리거도 안 보여요).

## 코드에서 지킬 것
| 할 일 | 방법 |
|---|---|
| 트리거에 "누가·왜"를 넘기기 | `@Transactional` 안에서 `DbSession.set(DbSession.ADMIN_ID, id)` 등. 트랜잭션이 끝나면 자동으로 비워져요 (`sql/README.md` 변수 표) |
| 개인정보 암호문·검색값 | `CryptoService.encrypt / decrypt / hash` |
| 비밀번호 | `PasswordEncoder` (BCrypt) |
| 테이블 쓰기 | 테이블마다 서비스의 쓰기 함수를 거쳐요. 데모 데이터도 마찬가지 (`demo/DemoDataRunner`) |

## 지금 있는 것 (뼈대)
| 위치 | 내용 |
|---|---|
| `code/` | 공통 코드 조회 API `GET /api/common-code-groups`, `GET /api/common-codes?group=ORDER_STATUS` |
| `admin/AdminAccountService` | 관리자 계정 쓰기 함수 (지금은 "사용 상태 직원 만들기"만) |
| `demo/DemoDataRunner` | 데모 관리자 2명 (둘 다 최고 관리자) |
| `common/` | `DbSession`, `CryptoService`, `SecurityConfig`(공개 조회 API만 열고 나머지는 막음) |
