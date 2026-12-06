-- V32: OTP 재사용 방지 (AD-xx, 2026-12-06). 마지막으로 받아 준 OTP 시간 칸(30초 단위 번호)을 남겨,
-- 같은 칸이나 그 이전 칸의 코드는 다시 받지 않아요(엿본 코드를 30초 안에 다시 쓰는 것 막기).
-- 감사 로그(T25)는 칸을 이름으로 비교해서 이 칸이 바뀌어도 기록하지 않아요(로그인 기록과 같은 취급).
SET NAMES utf8mb4;

ALTER TABLE admin
  ADD COLUMN otp_last_used_step BIGINT NULL COMMENT 'OTP 마지막 사용 칸: 마지막으로 받아 준 OTP의 30초 칸 번호. 이 칸 이하의 코드는 다시 받지 않아요(재사용 방지)'
      AFTER otp_registered_at;
