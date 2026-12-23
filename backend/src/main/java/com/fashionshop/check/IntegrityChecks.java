package com.fashionshop.check;

import java.util.List;

/**
 * 정기 점검 목록 (설계 조건 중 방식에 "점검"이 붙은 것).
 * 쿼리마다 규칙을 어긴 행을 찾아 ref(어느 행인지 알아볼 글) 한 칸으로 돌려줘요. 0행이면 정상.
 * 앱·트리거가 먼저 막는 규칙이 대부분이라, 점검은 "그래도 어긋난 데이터가 생겼는지" 보는 두 번째 안전망이에요.
 * 개인정보 원문은 ref에 넣지 않아요(번호만)
 */
final class IntegrityChecks {

    private IntegrityChecks() {
    }

    record Check(String id, String area, String title, String sql) {
    }

    static final List<Check> ALL = List.of(
            // ---------------------------------------------------------------- 공통 코드
            new Check("X-39", "공통", "설정 값 형식이 그룹 형식과 맞지 않는 코드", """
                    SELECT c.code_id AS ref FROM common_code c JOIN common_code_group g ON g.code_group_id = c.code_group_id
                     WHERE (g.setting_value_type = 'NONE' AND c.setting_value IS NOT NULL)
                        OR (g.setting_value_type = 'INTEGER' AND (c.setting_value IS NULL OR c.setting_value NOT REGEXP '^-?[0-9]+$'))
                        OR (g.setting_value_type = 'DECIMAL' AND (c.setting_value IS NULL OR c.setting_value NOT REGEXP '^-?[0-9]+([.][0-9]+)?$'))
                        OR (g.setting_value_type = 'TEXT' AND (c.setting_value IS NULL OR c.setting_value = ''))"""),
            new Check("X-40", "공통", "트리거가 읽는 설정 값이 비어 있거나 중지된 코드", """
                    SELECT c.code_id AS ref FROM common_code c
                     WHERE (c.code_group_id IN ('AGENT_LEVEL') OR c.code_id LIKE 'INVENTORY_SETTING.%')
                       AND (c.setting_value IS NULL OR c.status <> 'ACTIVE')"""),
            new Check("X-43", "공통", "관리자 허용 IP가 CIDR 형식이 아님 (AD-67)", """
                    SELECT c.code_id AS ref FROM common_code c
                     WHERE c.code_group_id = 'ADMIN_ALLOWED_IP' AND c.status = 'ACTIVE'
                       AND (c.setting_value IS NULL OR (c.setting_value NOT REGEXP '^(([0-9]|[1-9][0-9]|1[0-9][0-9]|2[0-4][0-9]|25[0-5])[.]){3}([0-9]|[1-9][0-9]|1[0-9][0-9]|2[0-4][0-9]|25[0-5])/([0-9]|[12][0-9]|3[0-2])$'
                            AND c.setting_value NOT REGEXP '^[0-9a-fA-F]{0,4}(:[0-9a-fA-F]{0,4}){2,7}/([0-9]|[1-9][0-9]|1[01][0-9]|12[0-8])$'))"""),
            // ---------------------------------------------------------------- 고객
            new Check("C-02", "고객", "고객 구분과 회원·비회원 행이 맞지 않음", """
                    SELECT CONCAT('고객 ', c.customer_id) AS ref FROM customer c
                      LEFT JOIN member m ON m.member_id = c.customer_id LEFT JOIN guest g ON g.guest_id = c.customer_id
                     WHERE (c.customer_type = 'CUSTOMER_TYPE.MEMBER' AND (m.member_id IS NULL OR g.guest_id IS NOT NULL))
                        OR (c.customer_type = 'CUSTOMER_TYPE.GUEST' AND (g.guest_id IS NULL OR m.member_id IS NOT NULL))"""),
            new Check("C-11", "고객", "파기된 비회원의 고객 개인정보가 남아 있음", """
                    SELECT CONCAT('비회원 ', g.guest_id) AS ref FROM guest g JOIN customer_privacy p ON p.customer_id = g.guest_id
                     WHERE g.status = 'GUEST_STATUS.DESTROYED' AND p.status <> 'PRIVACY_STATUS.DESTROYED'"""),
            new Check("C-18", "고객", "탈퇴 완료 회원의 개인정보가 파기되지 않음", """
                    SELECT CONCAT('회원 ', m.member_id) AS ref FROM member m JOIN customer_privacy p ON p.customer_id = m.member_id
                     WHERE m.status = 'MEMBER_STATUS.WITHDRAWN' AND p.status <> 'PRIVACY_STATUS.DESTROYED'"""),
            new Check("C-38", "고객", "배송지가 20개를 넘는 회원", """
                    SELECT CONCAT('회원 ', member_id, ' (', COUNT(*), '개)') AS ref FROM member_address GROUP BY member_id HAVING COUNT(*) > 20"""),
            new Check("C-64", "고객", "가입 때 시행 중인 필수 약관에 동의 기록이 없는 회원", """
                    SELECT DISTINCT CONCAT('회원 ', m.member_id) AS ref FROM member m JOIN customer c ON c.customer_id = m.member_id
                      JOIN terms t ON t.is_required = 1 AND t.status = 'TERMS_STATUS.FINAL' AND t.start_at <= m.created_at
                                  AND t.terms_type IN ('TERMS_TYPE.SERVICE', 'TERMS_TYPE.PRIVACY')
                                  AND NOT EXISTS (SELECT 1 FROM terms t2 WHERE t2.terms_type = t.terms_type AND t2.status = 'TERMS_STATUS.FINAL'
                                                     AND t2.start_at > t.start_at AND t2.start_at <= m.created_at)
                     WHERE m.status <> 'MEMBER_STATUS.WITHDRAWN'
                       AND NOT EXISTS (SELECT 1 FROM customer_consent cc WHERE cc.customer_id = m.member_id AND cc.terms_id = t.terms_id
                                          AND cc.consent_action_type = 'CONSENT_ACTION_TYPE.AGREE')"""),
            new Check("C-69", "고객", "회원에 연결됐거나 파기된 비회원에게 사용 중 세션이 남음", """
                    SELECT CONCAT('비회원 ', g.guest_id) AS ref FROM guest g
                     WHERE g.status IN ('GUEST_STATUS.CLAIMED', 'GUEST_STATUS.DESTROYED')
                       AND EXISTS (SELECT 1 FROM session s WHERE s.customer_id = g.guest_id AND s.status = 'SESSION_STATUS.ACTIVE' AND s.expires_at > NOW(3))"""),
            new Check("C-95", "고객", "30일 지난 이메일 인증 기록 또는 탈퇴 회원의 인증 기록이 남음", """
                    SELECT CONCAT('이메일 인증 ', e.email_verification_id) AS ref FROM email_verification e
                      LEFT JOIN member m ON m.member_id = e.member_id
                     WHERE e.created_at < NOW(3) - INTERVAL 31 DAY OR m.status = 'MEMBER_STATUS.WITHDRAWN'"""),
            new Check("C-97", "고객", "파기 예정이 지났는데 아직 사용 중인 비회원", """
                    SELECT CONCAT('비회원 ', guest_id) AS ref FROM guest
                     WHERE status = 'GUEST_STATUS.ACTIVE' AND destroy_scheduled_at < NOW(3) - INTERVAL 1 DAY"""),
            new Check("C-100", "고객", "끝난 지 3개월이 지난 세션이 남음", """
                    SELECT CONCAT('세션 ', session_id) AS ref FROM session
                     WHERE (status <> 'SESSION_STATUS.ACTIVE' AND updated_at < NOW(3) - INTERVAL 3 MONTH - INTERVAL 1 DAY)
                        OR (status = 'SESSION_STATUS.ACTIVE' AND expires_at < NOW(3) - INTERVAL 3 MONTH - INTERVAL 1 DAY)"""),
            new Check("C-101", "고객", "탈퇴 진행 상태와 회원 상태가 맞지 않음", """
                    SELECT CONCAT('회원 ', m.member_id) AS ref FROM member m
                     WHERE (m.status = 'MEMBER_STATUS.WITHDRAW_REQUESTED') <> EXISTS (SELECT 1 FROM member_withdrawal w WHERE w.member_id = m.member_id
                                                                                     AND w.status IN ('WITHDRAWAL_STATUS.HOLD', 'WITHDRAWAL_STATUS.GRACE'))"""),
            new Check("C-106", "고객", "30일 지난 휴대폰 인증 기록이 남음", """
                    SELECT CONCAT('휴대폰 인증 ', phone_verification_id) AS ref FROM phone_verification WHERE created_at < NOW(3) - INTERVAL 31 DAY"""),
            // ---------------------------------------------------------------- 상품
            new Check("P-01", "상품", "카테고리 상위가 자기 자신이거나 자손임(순환)", """
                    WITH RECURSIVE up AS (
                      SELECT category_id AS start_id, parent_category_id AS cur, 1 AS depth FROM category WHERE parent_category_id IS NOT NULL
                      UNION ALL
                      SELECT up.start_id, c.parent_category_id, up.depth + 1 FROM up JOIN category c ON c.category_id = up.cur
                       WHERE c.parent_category_id IS NOT NULL AND up.depth < 20 AND up.cur <> up.start_id)
                    SELECT DISTINCT CONCAT('카테고리 ', start_id) AS ref FROM up WHERE cur = start_id"""),
            new Check("P-04", "상품", "상품이 붙은 카테고리 아래에 하위 카테고리가 있음", """
                    SELECT DISTINCT CONCAT('카테고리 ', c.category_id) AS ref FROM category c
                     WHERE EXISTS (SELECT 1 FROM product p WHERE p.category_id = c.category_id)
                       AND EXISTS (SELECT 1 FROM category k WHERE k.parent_category_id = c.category_id)"""),
            new Check("P-29", "상품", "판매 중 상품이 판매 관문(P-28) 조건을 나중에 깨뜨림", """
                    SELECT CONCAT(p.product_code, ' ', x.why) AS ref FROM product p
                      JOIN (
                        SELECT product_id, '확정 가격 없음' AS why FROM product pp
                         WHERE NOT EXISTS (SELECT 1 FROM product_price r WHERE r.product_id = pp.product_id AND r.status = 'PRICE_STATUS.CONFIRMED' AND r.start_at <= NOW(3))
                        UNION ALL
                        SELECT product_id, '판매 중 컬러 없음' FROM product pp
                         WHERE NOT EXISTS (SELECT 1 FROM product_color c WHERE c.product_id = pp.product_id AND c.status = 'SALE_STATUS.ON_SALE')
                        UNION ALL
                        SELECT c.product_id, CONCAT('컬러 ', c.product_color_id, ' 판매 중 SKU 없음') FROM product_color c
                         WHERE c.status = 'SALE_STATUS.ON_SALE'
                           AND NOT EXISTS (SELECT 1 FROM sku s WHERE s.product_color_id = c.product_color_id AND s.status = 'SALE_STATUS.ON_SALE')
                        UNION ALL
                        SELECT c.product_id, CONCAT('컬러 ', c.product_color_id, ' 대표 사진 없음') FROM product_color c
                         WHERE c.status = 'SALE_STATUS.ON_SALE'
                           AND NOT EXISTS (SELECT 1 FROM product_media m WHERE m.product_id = c.product_id AND m.product_color_id = c.product_color_id AND m.display_order = 1)
                        UNION ALL
                        SELECT pp.product_id, '필수 고시 빠짐' FROM product pp
                          JOIN product_info_notice_item i ON i.notice_category_code = pp.notice_category_code AND i.is_required = 1 AND i.status = 'USE_END_STATUS.ACTIVE'
                         WHERE NOT EXISTS (SELECT 1 FROM product_info_notice n WHERE n.product_id = pp.product_id AND n.notice_item_id = i.notice_item_id)
                        UNION ALL
                        SELECT pp.product_id, '실측 없는 사이즈' FROM product pp
                          JOIN size s ON s.size_group_id = pp.size_group_id AND s.status = 'USE_STATUS.ACTIVE'
                         WHERE NOT EXISTS (SELECT 1 FROM product_measurement m WHERE m.product_id = pp.product_id AND m.size_id = s.size_id)
                      ) x ON x.product_id = p.product_id
                     WHERE p.status = 'PRODUCT_STATUS.ON_SALE'"""),
            // ---------------------------------------------------------------- 주문
            new Check("O-134", "주문", "배송지 우편번호가 배송 불가 지역", """
                    SELECT DISTINCT o.order_no AS ref FROM orders o
                      JOIN order_shipping_address a ON a.order_id = o.order_id AND a.is_current = 1
                      JOIN delivery_zone z ON z.policy_start_at = o.shipping_fee_policy_start_at AND z.zone_type = 'DELIVERY_ZONE_TYPE.UNAVAILABLE'
                                          AND a.zip_code BETWEEN z.zip_code_from AND z.zip_code_to
                     WHERE o.status IN ('ORDER_STATUS.PENDING', 'ORDER_STATUS.PAID')"""),
            new Check("O-52", "주문", "\"출고 보류\" 메모가 처리 필요인데 상품 준비 중·출고 지시됨 (IV-72)", """
                    SELECT DISTINCT o.order_no AS ref FROM orders o JOIN order_admin_memo m ON m.order_id = o.order_id
                     WHERE m.memo_type = 'MEMO_TYPE.SHIP_HOLD' AND m.status = 'MEMO_STATUS.NEEDED'
                       AND EXISTS (SELECT 1 FROM shipment s WHERE s.order_id = o.order_id AND s.created_at > m.created_at
                                      AND s.status <> 'SHIPMENT_STATUS.CANCELED')"""),
            new Check("O-140", "주문", "자동 확정 제외 조건이 있는데 자동 확정됨", """
                    SELECT DISTINCT CONCAT(o.order_no, '-', i.order_item_seq) AS ref FROM order_item i JOIN orders o ON o.order_id = i.order_id
                      JOIN order_item_status_history h ON h.order_id = i.order_id AND h.order_item_seq = i.order_item_seq
                                                      AND h.change_reason_type = 'ORDER_ITEM_STATUS_REASON_TYPE.AUTO_CONFIRM'
                     WHERE EXISTS (SELECT 1 FROM claim_item ci JOIN claim c ON c.claim_id = ci.claim_id
                                    WHERE ci.order_id = i.order_id AND ci.order_item_seq = i.order_item_seq AND ci.created_at < h.created_at
                                      AND (c.status NOT IN ('CLAIM_STATUS.COMPLETED', 'CLAIM_STATUS.WITHDRAWN') OR c.updated_at > h.created_at))
                        OR EXISTS (SELECT 1 FROM order_admin_memo m WHERE m.order_id = i.order_id AND m.memo_type = 'MEMO_TYPE.DELIVERY_ISSUE'
                                      AND m.created_at < h.created_at AND (m.status = 'MEMO_STATUS.NEEDED' OR m.processed_at > h.created_at))"""),
            new Check("O-62", "주문", "주문자 정보가 5년이 지났는데 파기되지 않음", """
                    SELECT o.order_no AS ref FROM order_orderer r JOIN orders o ON o.order_id = r.order_id
                     WHERE r.destroyed_at IS NULL AND COALESCE(r.destroy_scheduled_at, o.created_at + INTERVAL 5 YEAR) < NOW(3) - INTERVAL 1 DAY"""),
            new Check("O-126", "주문", "12월 1일이 지났는데 다음 해 영업일 달력이 없음", """
                    SELECT CONCAT(YEAR(NOW()) + 1, '년 달력') AS ref FROM DUAL
                     WHERE MONTH(NOW()) = 12
                       AND (SELECT COUNT(*) FROM business_calendar WHERE YEAR(calendar_date) = YEAR(NOW()) + 1) < 365"""),
            new Check("O-126", "주문", "다음 해 달력이 아직 \"예정\"(음력·대체공휴일 확인 필요)", """
                    SELECT CONCAT(YEAR(NOW()) + 1, '년 달력 예정 ', COUNT(*), '일') AS ref FROM business_calendar
                     WHERE MONTH(NOW()) >= 11 AND YEAR(calendar_date) = YEAR(NOW()) + 1 AND status = 'CALENDAR_STATUS.PLANNED'
                    HAVING COUNT(*) > 0"""),
            // ---------------------------------------------------------------- 결제
            new Check("PM-35", "결제", "완료된 결제에 수단 상세 행이 없음", """
                    SELECT p.pg_order_no AS ref FROM payment p
                     WHERE p.status IN ('PAYMENT_STATUS.DONE', 'PAYMENT_STATUS.PARTIAL_CANCELED', 'PAYMENT_STATUS.CANCELED') AND p.approved_at IS NOT NULL
                       AND NOT EXISTS (SELECT 1 FROM payment_method_detail d WHERE d.payment_id = p.payment_id)"""),
            new Check("PM-78", "결제", "취소 가능 금액 = 요청 − 취소 누계 − 진행 중이 아님", """
                    SELECT p.pg_order_no AS ref FROM payment p
                     WHERE p.status IN ('PAYMENT_STATUS.DONE', 'PAYMENT_STATUS.PARTIAL_CANCELED', 'PAYMENT_STATUS.CANCELED')
                       AND p.cancelable_amount <> p.request_amount - p.canceled_total_amount - p.cancel_pending_amount"""),
            new Check("PM-34", "결제", "마지막 토스 조회(돈이 움직인 뒤) 상태가 우리 기록과 다름 — 매일 대사 메모 확인", """
                    SELECT p.pg_order_no AS ref FROM payment p
                     WHERE p.status IN ('PAYMENT_STATUS.DONE', 'PAYMENT_STATUS.PARTIAL_CANCELED', 'PAYMENT_STATUS.CANCELED')
                       AND p.cancel_pending_amount = 0 AND p.pg_status IS NOT NULL AND p.last_pg_checked_at IS NOT NULL
                       AND p.last_pg_checked_at >= COALESCE((SELECT MAX(c.canceled_at) FROM payment_cancel c WHERE c.payment_id = p.payment_id), p.approved_at)
                       AND p.pg_status <> CASE WHEN p.cancelable_amount + (SELECT IFNULL(SUM(c.cancel_amount), 0) FROM payment_cancel c WHERE c.payment_id = p.payment_id
                                                  AND c.refund_method_type = 'REFUND_METHOD_TYPE.DIRECT_TRANSFER' AND c.status = 'CANCEL_STATUS.DONE') = p.request_amount THEN 'DONE'
                                               WHEN p.cancelable_amount + (SELECT IFNULL(SUM(c.cancel_amount), 0) FROM payment_cancel c WHERE c.payment_id = p.payment_id
                                                  AND c.refund_method_type = 'REFUND_METHOD_TYPE.DIRECT_TRANSFER' AND c.status = 'CANCEL_STATUS.DONE') = 0 THEN 'CANCELED' ELSE 'PARTIAL_CANCELED' END"""),
            new Check("PM-91", "결제", "토스 웹훅을 10번 처리하지 못함(실패) — 매일 대사가 다시 비교해요", """
                    SELECT CONCAT('웹훅 ', w.webhook_event_id) AS ref FROM pg_webhook_event w WHERE w.status = 'WEBHOOK_STATUS.FAILED'"""),
            new Check("RF-73", "환불", "계좌를 3번 요청하고 7일이 더 지났는데 아직 계좌 대기(고객 연락 필요)", """
                    SELECT r.refund_no AS ref FROM refund r WHERE r.status IN ('REFUND_STATUS.ACCOUNT_WAIT', 'REFUND_STATUS.FAILED')
                       AND r.account_received_at IS NULL AND r.account_request_count >= 3
                       AND r.account_requested_at + INTERVAL 28 DAY <= NOW(3)"""),
            new Check("RF-70", "환불", "송금 + 30일이 지났는데 계좌 원문이 남아 있음(파기 작업 확인)", """
                    SELECT r.refund_no AS ref FROM refund r WHERE r.account_delete_due_date < CURDATE()
                       AND (r.account_no_encrypted IS NOT NULL OR r.account_holder_encrypted IS NOT NULL)"""),
            new Check("RF-69", "환불", "직접 송금 완료 환불인데 송금 4칸(실행자·승인자·이체 번호·송금 일시)이 비어 있음", """
                    SELECT r.refund_no AS ref FROM refund r
                     WHERE r.status = 'REFUND_STATUS.COMPLETED' AND r.transferred_at IS NULL
                       AND (r.refund_type = 'REFUND_TYPE.DELAY_COMPENSATION'
                            OR EXISTS (SELECT 1 FROM payment_cancel c WHERE c.refund_id = r.refund_id AND c.refund_method_type = 'REFUND_METHOD_TYPE.DIRECT_TRANSFER'))"""),
            // ---------------------------------------------------------------- 배송
            new Check("DL-16", "배송", "주문이 주문 시각의 최신 배송비 정책을 가리키지 않음", """
                    SELECT o.order_no AS ref FROM orders o
                     WHERE o.shipping_fee_policy_start_at <> (SELECT MAX(f.start_at) FROM shipping_fee_policy f
                                                               WHERE f.start_at <= o.created_at AND f.status = 'VERSION_STATUS.ACTIVE')"""),
            new Check("DL-53", "배송", "미수령 신고가 있는데 \"배송 문제\" 메모가 없음", """
                    SELECT d.delivery_no AS ref FROM delivery d
                     WHERE d.not_received_reported_at IS NOT NULL
                       AND NOT EXISTS (SELECT 1 FROM order_admin_memo m WHERE m.order_id = d.order_id AND m.memo_type = 'MEMO_TYPE.DELIVERY_ISSUE'
                                          AND (m.target_delivery_id = d.delivery_id OR m.target_delivery_id IS NULL))"""),
            new Check("DL-81", "배송", "한 주문 상품에 진행 중 회수가 2개 이상", """
                    SELECT CONCAT(o.order_no, '-', ci.order_item_seq) AS ref FROM claim_item ci JOIN orders o ON o.order_id = ci.order_id
                      JOIN return_shipment r ON r.return_shipment_id = ci.return_shipment_id
                     WHERE r.status NOT IN ('RETURN_SHIPMENT_STATUS.ARRIVED', 'RETURN_SHIPMENT_STATUS.CANCELED', 'RETURN_SHIPMENT_STATUS.FAILED')
                     GROUP BY o.order_no, ci.order_item_seq HAVING COUNT(DISTINCT r.return_shipment_id) > 1"""),
            new Check("DL-151", "배송", "배송 구분과 출고 구분이 다름", """
                    SELECT d.delivery_no AS ref FROM delivery d JOIN shipment s ON s.shipment_id = d.shipment_id
                     WHERE SUBSTRING_INDEX(d.delivery_type, '.', -1) <> SUBSTRING_INDEX(s.shipment_type, '.', -1)"""),
            new Check("DL-156", "배송", "반송이 도착했는데 \"반송 뒤 환불\" 클레임이 없음", """
                    SELECT r.return_shipment_no AS ref FROM return_shipment r
                     WHERE r.return_type = 'RETURN_SHIPMENT_TYPE.BOUNCE' AND r.status = 'RETURN_SHIPMENT_STATUS.ARRIVED'
                       AND NOT EXISTS (SELECT 1 FROM claim_item ci WHERE ci.return_shipment_id = r.return_shipment_id)"""),
            new Check("DL-157", "배송", "\"이동 중\"이 정체 일수(7일)를 넘음", """
                    SELECT d.delivery_no AS ref FROM delivery d
                     WHERE d.status IN ('DELIVERY_STATUS.PICKED_UP', 'DELIVERY_STATUS.IN_TRANSIT', 'DELIVERY_STATUS.OUT_FOR_DELIVERY')
                       AND d.picked_up_at < NOW(3) - INTERVAL 7 DAY"""),
            // ---------------------------------------------------------------- 재고
            new Check("IV-38", "재고", "예약 SKU가 주문 상품 SKU(교환이면 교환 SKU)와 다름", """
                    SELECT CONCAT('예약 ', r.stock_reservation_id) AS ref FROM stock_reservation r
                      JOIN order_item i ON i.order_id = r.order_id AND i.order_item_seq = r.order_item_seq
                     WHERE r.sku_id <> i.sku_id
                       AND NOT EXISTS (SELECT 1 FROM claim_item ci WHERE ci.exchange_reservation_id = r.stock_reservation_id AND ci.exchange_sku_id = r.sku_id)"""),
            new Check("IV-159", "재고", "결제 완료·상품 준비 중 주문 상품에 예약이 없음", """
                    SELECT CONCAT(o.order_no, '-', i.order_item_seq) AS ref FROM order_item i JOIN orders o ON o.order_id = i.order_id
                     WHERE i.status IN ('ORDER_ITEM_STATUS.PAID', 'ORDER_ITEM_STATUS.PREPARING')
                       AND NOT EXISTS (SELECT 1 FROM stock_reservation r WHERE r.order_id = i.order_id AND r.order_item_seq = i.order_item_seq
                                          AND r.status IN ('RESERVATION_STATUS.RESERVED', 'RESERVATION_STATUS.CONFIRMED'))"""),
            new Check("IV-186", "재고", "배송 중 분실인데 재고 분실 조정이 있음(이중 차감)", """
                    SELECT d.delivery_no AS ref FROM delivery d JOIN shipment_item si ON si.shipment_id = d.shipment_id
                     WHERE d.status = 'DELIVERY_STATUS.LOST'
                       AND EXISTS (SELECT 1 FROM stock_adjustment a JOIN stock_adjustment_item ai ON ai.stock_adjustment_id = a.stock_adjustment_id
                                    WHERE a.adjustment_type = 'STOCK_ADJUSTMENT_TYPE.LOST' AND ai.sku_id = si.shipped_sku_id
                                      AND a.adjustment_reason LIKE CONCAT('%', d.delivery_no, '%'))"""),
            // ---------------------------------------------------------------- 혜택
            new Check("BN-52", "혜택", "주문의 쿠폰 사용 할인 합 ≠ 주문 쿠폰 할인", """
                    SELECT o.order_no AS ref FROM orders o
                     WHERE o.coupon_discount_amount <> COALESCE((SELECT SUM(u.discount_amount) FROM order_coupon_use u WHERE u.order_id = o.order_id), 0)"""),
            new Check("BN-52", "혜택", "주문 상품 쿠폰 배분 합 ≠ 주문 쿠폰 할인", """
                    SELECT o.order_no AS ref FROM orders o
                     WHERE o.coupon_discount_amount <> (SELECT COALESCE(SUM(i.coupon_allocated_amount), 0) FROM order_item i WHERE i.order_id = o.order_id)"""),
            new Check("BN-105", "혜택", "같은 휴대폰 번호로 가입 쿠폰을 2번 이상 받음(다계정 의심)", """
                    SELECT CONCAT('휴대폰 검색값 ', LEFT(p.phone_hash, 8), '… 회원 ', GROUP_CONCAT(DISTINCT ci.member_id ORDER BY ci.member_id)) AS ref
                      FROM coupon_issue ci JOIN customer_privacy p ON p.customer_id = ci.member_id
                     WHERE ci.coupon_purpose_type = 'COUPON_PURPOSE_TYPE.SIGNUP' AND p.phone_hash IS NOT NULL
                     GROUP BY p.phone_hash HAVING COUNT(DISTINCT ci.member_id) > 1"""),
            new Check("BN-86", "혜택", "포인트 남은 금액이 음수이거나 적립보다 큼", """
                    SELECT CONCAT('적립 ', point_earning_id) AS ref FROM point_earning WHERE remaining_amount < 0 OR remaining_amount > earn_amount"""),
            // ---------------------------------------------------------------- 환불
            new Check("RF-37", "환불", "환불 대상 금액이 주문 상품 실결제보다 큼", """
                    SELECT CONCAT(o.order_no, '-', ci.order_item_seq) AS ref FROM claim_item ci JOIN orders o ON o.order_id = ci.order_id
                      JOIN order_item i ON i.order_id = ci.order_id AND i.order_item_seq = ci.order_item_seq
                     WHERE ci.refundable_amount > i.payment_amount OR ci.refunded_amount > i.payment_amount"""),
            new Check("RF-28", "환불", "반품 입고 품목이 그 클레임 상품 회수의 것이 아님", """
                    SELECT CONCAT('클레임 ', ci.claim_id, '-', ci.claim_item_seq) AS ref FROM claim_item ci
                      JOIN return_receipt rr ON rr.return_receipt_id = ci.return_receipt_id
                     WHERE ci.return_shipment_id IS NOT NULL AND rr.return_shipment_id <> ci.return_shipment_id"""),
            new Check("RF-40", "환불", "거절 물건을 이의 기한(거절 알림 + 7일) 전에 반송함", """
                    SELECT CONCAT('클레임 ', ci.claim_id, '-', ci.claim_item_seq) AS ref FROM claim_item ci JOIN claim c ON c.claim_id = ci.claim_id
                     WHERE ci.status = 'CLAIM_ITEM_STATUS.SENT_BACK'
                       AND EXISTS (SELECT 1 FROM member_notification n WHERE n.claim_id = c.claim_id AND n.notification_type = 'NOTIFICATION_TYPE.RETURN_REJECTED'
                                      AND ci.updated_at < TIMESTAMP(DATE(n.created_at) + INTERVAL 7 DAY, '23:59:59'))"""),
            new Check("RF-62", "환불", "환급 기한이 지났는데 승인된 금액을 아직 환불하지 않음", """
                    SELECT CONCAT('클레임 ', ci.claim_id, '-', ci.claim_item_seq) AS ref FROM claim_item ci
                     WHERE ci.refund_due_date < CURDATE() AND ci.refundable_amount > ci.refunded_amount
                       AND ci.status IN ('CLAIM_ITEM_STATUS.APPROVED')"""),
            // ---------------------------------------------------------------- 관리자
            new Check("AD-12", "관리자", "퇴사 관리자에게 역할·OTP·사용 중 세션이 남음", """
                    SELECT CONCAT('관리자 ', a.admin_id) AS ref FROM admin a
                     WHERE a.status = 'ADMIN_STATUS.LEFT'
                       AND (a.role_id IS NOT NULL OR a.otp_secret_encrypted IS NOT NULL
                            OR EXISTS (SELECT 1 FROM admin_session s WHERE s.admin_id = a.admin_id AND s.status = 'ADMIN_SESSION_STATUS.ACTIVE' AND s.expires_at > NOW(3)))"""),
            new Check("AD-68", "관리자", "행사 승인자의 역할에 승인 시각 기준 '행사 승인' 권한이 없음 (지금 역할 기준)", """
                    SELECT CONCAT('행사 ', p.promotion_id) AS ref FROM promotion p JOIN admin a ON a.admin_id = p.approved_by_id
                     WHERE p.approved_at IS NOT NULL AND a.role_id IS NOT NULL AND a.admin_type = 'ADMIN_TYPE.STAFF'
                       AND NOT EXISTS (SELECT 1 FROM admin_role_permission rp JOIN admin_permission ap ON ap.permission_id = rp.permission_id
                                        WHERE ap.permission_code = 'promotion.approve' AND rp.role_id = a.role_id AND rp.status = 'ROLE_PERMISSION_STATUS.GRANTED'
                                          AND rp.start_at = (SELECT MAX(x.start_at) FROM admin_role_permission x
                                                              WHERE x.role_id = rp.role_id AND x.permission_id = rp.permission_id AND x.start_at <= p.approved_at))"""),
            new Check("AD-68", "관리자", "재고 조정 승인자의 역할에 승인 시각 기준 '재고 조정 승인' 권한이 없음 (지금 역할 기준)", """
                    SELECT CONCAT('재고 조정 ', s.adjustment_no) AS ref FROM stock_adjustment s JOIN admin a ON a.admin_id = s.approved_by_id
                     WHERE s.approved_at IS NOT NULL AND a.role_id IS NOT NULL AND a.admin_type = 'ADMIN_TYPE.STAFF'
                       AND NOT EXISTS (SELECT 1 FROM admin_role_permission rp JOIN admin_permission ap ON ap.permission_id = rp.permission_id
                                        WHERE ap.permission_code = 'inventory.adjust_approve' AND rp.role_id = a.role_id AND rp.status = 'ROLE_PERMISSION_STATUS.GRANTED'
                                          AND rp.start_at = (SELECT MAX(x.start_at) FROM admin_role_permission x
                                                              WHERE x.role_id = rp.role_id AND x.permission_id = rp.permission_id AND x.start_at <= s.approved_at))"""),
            // ---------------------------------------------------------------- 리뷰
            new Check("RV-02", "리뷰", "리뷰 대표 줄의 상품·회원이 리뷰와 다름", """
                    SELECT CONCAT('리뷰 ', r.review_id) AS ref FROM review r JOIN order_item i ON i.order_id = r.order_id AND i.order_item_seq = r.order_item_seq
                      JOIN orders o ON o.order_id = r.order_id
                     WHERE i.product_id <> r.product_id OR o.customer_id <> r.member_id"""),
            new Check("RV-03", "리뷰", "비회원 주문에 리뷰가 있음", """
                    SELECT CONCAT('리뷰 ', r.review_id) AS ref FROM review r JOIN orders o ON o.order_id = r.order_id
                     WHERE o.orderer_type <> 'CUSTOMER_TYPE.MEMBER'"""),
            new Check("RV-12", "리뷰", "그 상품 줄이 모두 반품 완료됐는데 리뷰가 게시 중", """
                    SELECT CONCAT('리뷰 ', r.review_id) AS ref FROM review r
                     WHERE r.status = 'REVIEW_STATUS.POSTED'
                       AND NOT EXISTS (SELECT 1 FROM order_item i WHERE i.order_id = r.order_id AND i.product_id = r.product_id
                                          AND i.status <> 'ORDER_ITEM_STATUS.RETURNED')"""),
            new Check("RV-18", "리뷰", "삭제된 리뷰에 이미지 행이 남음", """
                    SELECT DISTINCT CONCAT('리뷰 ', r.review_id) AS ref FROM review r JOIN review_image m ON m.review_id = r.review_id
                     WHERE r.status = 'REVIEW_STATUS.DELETED'""")
    );
}
