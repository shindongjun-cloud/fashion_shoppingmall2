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
- 첫 실행 때 Flyway가 테이블 94개 · 트리거 143개 · 공통 코드 · 기초 데이터를 만들어요 (약 30초).

## DB 규칙
- **테이블의 기준은 `sql/` 폴더**예요. 문서·생성기로 `sql/`을 고친 뒤 `node sql/gen/to-flyway.js`로 `src/main/resources/db/migration/V1~V15`에 복사해요. 복사본은 직접 고치지 않아요.
- `V16__base_data.sql`(시스템 계정·기본 역할 6개·관리자 보안 서약)부터는 백엔드에만 있는 파일이에요.
  - `V21__t17_pick_before_pack.sql`: 재고 T17(출고 상태) 삽입 전 트리거를 다시 만들어 "포장 완료 전 피킹 필수"(IV-86)를 더했어요. `sql/gen/triggers`(T17)에도 같은 검사를 넣어야 다음 생성 때 사라지지 않아요.
  - `V25__t8_keep_payment_reason.sql`: 결제 T8의 `sp_t8_apply`를 다시 만들어 결제 이력 사유·처리자를 지켜요. `sql/gen/triggers`(T8)에도 같게 고쳐야 해요.
  - `V23__packing_photo_destroyed.sql`(포장 사진 파기 시각·송장 입력 시각, CHECK 변경), `V24__claim_reason_cancel.sql`(클레임 사유 2개): `sql/` 설계(테이블 정의·데이터)에도 옮겨야 해요.
  - `V26__confirm_soon_unique.sql`: 회원 알림에 구매 확정 예정 조건부 고유키(uk_member_notification_2). `sql/ddl`(V11 member_notification)에도 넣어야 해요.
  - `V20__shipment_cancel_reason.sql`: 주문 상품 상태 변경 사유 "출고 취소"(공통 코드 1개). `sql/data`·생성기 spec에는 아직 없으니, 다음에 생성기로 공통 코드를 다시 만들 때 spec(03-order)에도 넣어야 해요.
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
