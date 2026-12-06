# sql/ — 축소 설계 MySQL 8.4 SQL

축소 설계 `docs/design/reduced/`(94개 테이블)를 그대로 옮긴 실행용 SQL입니다. 문서가 기준이고, 이 폴더의 SQL은 문서에서 **만들어 낸 결과**입니다.
원본 설계(213개) 기준 옛 SQL은 `original/`에 보관만 합니다(고치지 않음).

## 폴더

| 위치 | 내용 |
| --- | --- |
| `ddl/00_common_code.sql` | 공통 코드 그룹·공통 코드 (2개) |
| `ddl/01_customer.sql` ~ `11_review.sql` | 도메인별 CREATE TABLE (PK·UK·CHECK·인덱스·생성 칸) |
| `ddl/90_foreign_keys.sql` | 모든 FK (도메인끼리 서로 가리켜서 테이블을 다 만든 뒤에 걺) |
| `ddl/91_triggers.sql` | 트리거 28개 (MySQL 트리거 143개) + 내부용 함수·프로시저 9개 |
| `data/01_common_code.sql` | 코드 그룹 159개 · 코드 727개 · 설정 값 |
| `gen/` | 위 파일을 만드는 생성기 (손으로 `ddl/`을 고치지 않음) |
| `test/` | 넣어 보기·거부 시험 |
| `original/` | 원본 설계 기준 옛 SQL (보관) |

## 실행 순서

`00` → `01`~`11` → `90_foreign_keys` → `91_triggers` → `data/01_common_code`

로컬 시험(Docker Desktop 필요):

```bash
# 처음 한 번: MySQL 8.4 시험 컨테이너 (포트 3307, 시험용 비밀번호)
docker run -d --name shop-mysql-test -e MYSQL_ROOT_PASSWORD=localtest -p 3307:3306 mysql:8.4
# 전체 실행 (shop DB를 지우고 처음부터)
bash sql/gen/run-mysql.sh
# 전체 실행 + 시험 1~8
bash sql/test/run-all.sh
```

## 고칠 때 (생성기)

1. 문서(`docs/design/reduced/*.md`)를 고칩니다.
2. `node sql/gen/parse-docs.js` → 문서의 컬럼 표를 `gen/tables.json`으로 읽음
3. 타입·코드·키·CHECK는 `gen/spec/<도메인>.js`에 있습니다.
4. `node sql/gen/generate.js` → `ddl/01~11`, `90`, `data/01` 생성 (칸 수가 문서와 다르면 멈춤)
5. 트리거는 `gen/triggers/*.sql`(손으로 씀) + 감사 로그 T25(자동) → `node sql/gen/build-triggers.js` → `ddl/91_triggers.sql`
6. `bash sql/test/run-all.sh`로 확인

도움 도구: `node sql/gen/dump.js 04-payment`(도메인 칸 보기), `bash sql/gen/show.sh 테이블…`(DB의 칸·CHECK 보기)

## 타입 규칙 (문서에 타입이 없어서 일괄 적용)

| 칸 종류 | 타입 |
| --- | --- |
| ○○ID | `BIGINT UNSIGNED` (PK는 AUTO_INCREMENT. 회원·비회원은 고객ID를 그대로 씀) |
| ○○ 순번 | `INT UNSIGNED` |
| 금액·포인트 | `BIGINT` (원 단위 정수) + 범위 CHECK |
| 수량·횟수 | `INT` + 범위 CHECK |
| ○○ 일시 / ○○ 일자 | `DATETIME(3)` / `DATE` |
| 검색값(해시) | `CHAR(64)` |
| 암호문 | `VARBINARY(512)` (본문·주소 1024) |
| 코드 칸 | `VARCHAR(71)` = `그룹ID.코드값` + 공통 코드 FK + 그룹 접두어 CHECK |
| 여부 칸 | `TINYINT(1)` + `IN (0,1)` |

- 이름: 스네이크, 제약 이름 `ck_/uk_/fk_/ix_` + 테이블명, CHECK 끝 주석에 조건 번호.
- 조건부 UK는 함수 인덱스(`UNIQUE ((CASE WHEN … END))`), 몇 개는 STORED 생성 칸(결제 `live_order_id` 등).

## 앱이 지켜야 할 약속

### 생성자·수정자 (`created_by`, `updated_by`)

`구분:ID` 형식: `CUSTOMER:5`, `ADMIN:12`, `SYSTEM:JOB이름`, `AGENT:3`. 트리거가 이 값으로 처리자 구분·ID를 꺼내고, "승인자 ≠ 작성자" CHECK도 이 값을 봅니다.

### 트리거에 넘기는 세션 변수

같은 연결(트랜잭션)에서 `SET @변수 = 값;` 뒤에 쓰기를 합니다. 트리거가 쓰고 나서 비웁니다.

| 변수 | 언제 | 예 |
| --- | --- | --- |
| `@admin_id` | 감사 대상 18개 테이블을 바꿀 때 **필수** (시스템 작업은 시스템 계정 ID) | `1` |
| `@audit_reason` | 공통 코드 설정 값, 역할·역할 권한, 관리자 역할 변경 때 필수 | `'정책 변경'` |
| `@admin_session_id`, `@admin_ip_masked` | 감사 로그에 같이 남길 값 (선택) | |
| `@order_reason_type`, `@order_reason` | 주문 상태를 바꿀 때 필수 | `'PAYMENT_APPROVED'` |
| `@item_reason_type`, `@item_reason` | 주문 상품 상태를 바꿀 때 필수 | `'PREPARE'` |
| `@payment_reason_type`, `@payment_reason`, `@payment_actor_type` | 결제 상태를 바꿀 때 (사유 필수) | `'APPROVED'`, `'WEBHOOK'` |
| `@delivery_source_type`, `@delivery_changed_at`, `@delivery_reason` | 배송 상태를 바꿀 때 (분실은 사유 필수) | `'CARRIER_QUERY'` |
| `@claim_reason` | 클레임 판정 변경(거절 → 승인, 확정 사유 변경) 때 필수 | |
| `@grant_reason` | 에이전트 위임 변경 사유 (선택) | |

`@trg_…_allow`는 트리거끼리만 쓰는 내부 표시입니다. 앱에서 쓰지 않습니다.

### 앱이 직접 쓰지 않는 칸 (트리거가 계산)

재고 잔고(실재고·예약), 결제 취소 누계·진행 중·취소 가능 금액·취소 상태, 포인트 잔고·적립 건 남은 금액, 회원 쿠폰 사용 예정·사용 완료, 환불 총액·클레임 상품 환불 완료 금액, 발주 품목 입고 누계, 모든 상태 이력 테이블.

### MySQL 제약 때문에 앱으로 넘긴 규칙

| 규칙 | 이유 |
| --- | --- |
| 카테고리 부모 ≠ 자기 자신 | MySQL CHECK는 AUTO_INCREMENT 칸을 볼 수 없음 (오류 3818) |
| 주문 대체 주문ID ≠ 자기 주문ID (O-17 일부) | 같은 이유. "대체 주문이 있으면 취소 상태"는 CHECK로 남김 |

## 시험 (`test/`)

| 시험 | 내용 |
| --- | --- |
| 01 | 시스템 관리자(첫 설치) → 약관·사업자 정보·배송비 정책 (감사 로그 5행) |
| 02 | 상품·SKU·가격(작성자 ≠ 확정자) → 창고 → 기초 입고 10개 (잔고 10) |
| 03 | 회원 가입 → 주문 → 재고 예약 (이력 자동, 예약 1) |
| 04 | 결제 시작 → 승인 → 주문 결제 완료 (주문 상품·예약 만료·이력 연쇄) |
| 05 | 상품 준비 → 출고 → 집하 (예약 확정 + 원장 출고, 실재고 9) → 배송 완료 (자동 구매 확정 +7일) |
| 06 + 동시 | 재고 1개를 두 세션이 동시에 예약 → 하나만 성공 |
| 07 | 거부 시험 23개 (`07_reject.sh`) |
| 08 | 부분 취소 요청 → 완료 (결제 금액 칸·상태·이력) |
