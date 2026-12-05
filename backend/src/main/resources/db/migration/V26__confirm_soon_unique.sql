-- =====================================================================
-- V26 구매 확정 예정 알림은 같은 주문·같은 확정일로 한 번만 (O-140) (2026-12-05)
--   코드(OrderNotifier.confirmSoon)도 먼저 확인하지만, 서버가 여러 대이거나 정기 작업이 겹쳐도 두 번 나가지 않게 DB가 막아요.
--   uk_member_notification_1(포인트 소멸 예정)과 같은 방식: 해당 구분일 때만 값이 있고 나머지는 NULL이라 겹치지 않아요.
-- 이 파일은 백엔드에만 있어요 (sql/ 설계 복사본에도 옮겨야 해요: backend/README.md)
-- =====================================================================
SET NAMES utf8mb4;

ALTER TABLE member_notification
  ADD UNIQUE KEY uk_member_notification_2 (
      (CASE WHEN notification_type = 'NOTIFICATION_TYPE.CONFIRM_SOON' THEN order_id END),
      (CASE WHEN notification_type = 'NOTIFICATION_TYPE.CONFIRM_SOON' THEN notice_base_date END)) /* O-140 확정 예정 알림은 한 번만 */;
