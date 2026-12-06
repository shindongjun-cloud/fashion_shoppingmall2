-- V31: 보상 쿠폰은 종류(주문·배송비)마다 발급 중 정책 1개 (2026-12-06 사용자 결정 "보상 쿠폰만 풀기")
-- 가입·생일·정기는 그대로 용도마다 1개. 보상은 '용도:종류' 키라 주문 보상 1개 + 배송비 보상 1개가 함께 발급 중일 수 있음
ALTER TABLE coupon_policy DROP INDEX uk_coupon_policy_2;

ALTER TABLE coupon_policy MODIFY live_issue_purpose_key VARCHAR(150) GENERATED ALWAYS AS (CASE
    WHEN status = 'COUPON_POLICY_STATUS.ISSUING' AND coupon_purpose_type IN ('COUPON_PURPOSE_TYPE.SIGNUP','COUPON_PURPOSE_TYPE.BIRTHDAY','COUPON_PURPOSE_TYPE.REGULAR') THEN coupon_purpose_type
    WHEN status = 'COUPON_POLICY_STATUS.ISSUING' AND coupon_purpose_type = 'COUPON_PURPOSE_TYPE.COMPENSATION' THEN CONCAT(coupon_purpose_type, ':', coupon_kind_type)
  END) STORED COMMENT '발급 중 용도 키: 발급 중이고 가입·생일·회원 정기면 용도 값, 보상이면 용도:종류 값이 들어가는 생성 칸. 가입·생일·정기는 용도마다, 보상은 종류마다 발급 중 정책 1개';

ALTER TABLE coupon_policy ADD UNIQUE KEY uk_coupon_policy_2 (live_issue_purpose_key);
