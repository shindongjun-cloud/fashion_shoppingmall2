-- =====================================================================
-- V35 휴대폰 인증번호 (2026-12-06, 데모용 가짜 문자)
--   가입·휴대폰 변경 때 문자로 받은 6자리를 확인해요. 문자는 데모라 가짜(로그·Mailpit)예요.
--   ⚠️ 이건 "번호 소유 확인"이에요. 법적 본인 인증(PASS·NICE 등, 이름·생년월일 확인)은 사업자 계약이 필요해서 없어요(검증 필요)
--   흐름: 보냄(SENT, 3분) → 맞게 입력(VERIFIED, 30분 안에 사용) → 가입·변경에 사용(USED). 5번 틀리거나 새로 받으면 무효(INVALID)
-- 이 파일은 백엔드에만 있어요
-- =====================================================================
SET NAMES utf8mb4;

CREATE TABLE phone_verification (
  phone_verification_id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '휴대폰 인증ID: 요청 1번마다 1행',
  phone_hash                       CHAR(64) NOT NULL COMMENT '휴대폰 검색값: 번호 원문은 저장하지 않아요',
  purpose_type                     VARCHAR(20) NOT NULL COMMENT '인증 목적: SIGNUP(가입), CHANGE_PHONE(휴대폰 변경)',
  member_id                        BIGINT UNSIGNED NULL COMMENT '회원ID: 변경은 요청 때, 가입은 사용 때 채워요',
  code_hash                        CHAR(64) NOT NULL COMMENT '인증번호 해시: 6자리 번호의 해시',
  expires_at                       DATETIME(3) NOT NULL COMMENT '입력 기한: 보낸 뒤 3분',
  fail_count                       INT NOT NULL DEFAULT 0 COMMENT '틀린 횟수: 5번이면 무효',
  status                           VARCHAR(20) NOT NULL DEFAULT 'SENT' COMMENT '상태: 보냄, 확인됨, 사용함, 무효',
  verified_at                      DATETIME(3) NULL COMMENT '확인 일시: 30분 안에 가입·변경에 써야 해요',
  request_ip_masked                VARCHAR(50) NULL COMMENT '요청 IP 표시값: 하루 요청 한도 확인',
  created_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성일시: 보낸 일시',
  created_by                       VARCHAR(50) NOT NULL COMMENT '생성자',
  updated_at                       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '수정일시',
  updated_by                       VARCHAR(50) NOT NULL COMMENT '수정자',
  PRIMARY KEY (phone_verification_id),
  KEY ix_phone_verification_1 (phone_hash, created_at),
  KEY ix_phone_verification_2 (request_ip_masked, created_at),
  CONSTRAINT ck_phone_verification_purpose CHECK (purpose_type IN ('SIGNUP', 'CHANGE_PHONE')),
  CONSTRAINT ck_phone_verification_status CHECK (status IN ('SENT', 'VERIFIED', 'USED', 'INVALID')),
  CONSTRAINT ck_phone_verification_member CHECK (purpose_type = 'SIGNUP' OR member_id IS NOT NULL),
  CONSTRAINT ck_phone_verification_used CHECK (status <> 'USED' OR member_id IS NOT NULL),
  CONSTRAINT ck_phone_verification_verified CHECK (status NOT IN ('VERIFIED', 'USED') OR verified_at IS NOT NULL),
  CONSTRAINT ck_phone_verification_fail CHECK (fail_count BETWEEN 0 AND 5 AND (fail_count < 5 OR status = 'INVALID')),
  CONSTRAINT ck_phone_verification_expires CHECK (expires_at > created_at AND expires_at <= created_at + INTERVAL 3 MINUTE)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='휴대폰 인증번호 (데모 가짜 문자)';
