-- =====================================================================
-- V36 구매 조건 약관 1.2 (2026-12-06, 고객 사유 반송비 고지)
--   반송(수취 거부·주소 불명·장기 부재)이 고객 사유로 확정되면 편도 배송비를 환불에서 빼요(DL-156, ReturnRefundCalculator).
--   1.1에는 이 안내가 없어서 새 버전을 만들어요(확정된 약관은 고칠 수 없어요, C-60). 이 파일이 적용된 뒤의 주문부터 1.2에 동의해요.
-- ⚠️ 검증 필요: 데모 문구예요. 전자상거래법상 배송비 부담·고지 방법은 법률 검토 뒤 원문으로 바꿔요.
-- 이 파일은 백엔드에만 있어요
-- =====================================================================
SET NAMES utf8mb4;

SELECT admin_id INTO @admin_id FROM admin WHERE system_job_code = 'SYSTEM';
SET @by = CONCAT('ADMIN:', @admin_id);
-- 1.1과 같은 순간에 적용돼도 1.2가 최근 버전이 되게 (주문서는 시작이 가장 늦은 것을 보여 줘요)
SELECT GREATEST(NOW(3), MAX(start_at) + INTERVAL 1000 MICROSECOND) INTO @start FROM terms WHERE terms_type = 'TERMS_TYPE.PURCHASE';

INSERT INTO terms (terms_type, terms_version, terms_title, terms_content, is_required, start_at, status, created_by, updated_by) VALUES
  ('TERMS_TYPE.PURCHASE', '1.2', '구매 조건 확인 (만 19세 이상)',
   '[데모 약관] 이 쇼핑몰은 만 19세 이상만 가입·구매할 수 있습니다. 주문할 상품의 정보와 가격, 배송비, 환불 조건을 확인했습니다.\n배송 완료 후 7일이 지나면 자동으로 구매 확정됩니다. 확정 예정일은 배송 완료 알림과 주문 상세에서 안내하며, 교환·반품은 구매 확정 전에 신청해 주세요.\n[반송] 주소 오류, 연락 두절·장기 부재, 수령 거부처럼 주문하신 분의 사유로 상품이 반송되면 다시 보내지 않고 반송된 상품을 환불합니다. 이때 편도 배송비(현재 3,000원)를 환불 금액에서 뺍니다. 택배사·판매자 사유로 반송되면 배송비를 빼지 않습니다. 반송 사유는 택배사 기록을 확인해 정하며, 결과에 이의가 있으면 고객센터로 알려 주세요.',
   1, @start, 'TERMS_STATUS.FINAL', @by, @by);

SET @admin_id = NULL;
SET @start = NULL;
