-- =====================================================================
-- V23 포장 사진 파기(IV-80) + 송장 등록 일시(DL-93) (2026-12-05)
--   파기 예정일(출고 + 4개월)이 지나면 정기 작업이 사진 파일을 지우고 주소를 비워요.
--   ck_shipment_photo가 "포장 완료·출고 완료면 사진 주소 필수"라서, 파기 일시가 있으면 비어 있어도 되게 바꿔요.
-- 이 파일은 백엔드에만 있어요 (sql/ 설계 복사본에도 옮겨야 해요: backend/README.md)
-- =====================================================================
SET NAMES utf8mb4;

ALTER TABLE shipment
  ADD COLUMN packing_photo_destroyed_at DATETIME(3) NULL COMMENT '포장 사진 파기 일시: 파기 작업이 파일을 지운 때. 있으면 사진 주소가 비어 있어요'
      AFTER packing_photo_delete_due_date,
  DROP CHECK ck_shipment_photo;

ALTER TABLE shipment
  ADD CONSTRAINT ck_shipment_photo CHECK (status NOT IN ('SHIPMENT_STATUS.PACKED','SHIPMENT_STATUS.SHIPPED')
      OR (packed_at IS NOT NULL AND (packing_photo_url IS NOT NULL OR packing_photo_destroyed_at IS NOT NULL))) /* IV-76, IV-80 */,
  ADD CONSTRAINT ck_shipment_photo_destroyed CHECK (packing_photo_destroyed_at IS NULL OR packing_photo_url IS NULL) /* IV-80 */,
  ADD KEY ix_shipment_3 (packing_photo_delete_due_date);

-- 송장 등록 일시 (DL-93: 송장 등록 + 1영업일 안에 집하가 없으면 점검). 다시 입력하면 새 시각으로 바꿔요
ALTER TABLE delivery
  ADD COLUMN tracking_registered_at DATETIME(3) NULL COMMENT '송장 등록 일시: 마지막으로 송장번호를 넣은 때. 집하 확인 기한(+1영업일)의 기준' AFTER tracking_no;
UPDATE delivery SET tracking_registered_at = updated_at WHERE tracking_no IS NOT NULL AND tracking_registered_at IS NULL;
