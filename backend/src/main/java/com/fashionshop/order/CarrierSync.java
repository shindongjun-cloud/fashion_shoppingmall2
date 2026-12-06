package com.fashionshop.order;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 택배사 조회로 배송 상태 맞추기 (1분 정기 작업, OrderJobs).
 * 지금은 데모용 가짜 택배사(shop.shipping.carrier=fake)만 있어요: 집하 시각부터 fake-step-minutes마다
 * 이동 중 → 배송 출발 → 배송 완료(문 앞)로 바뀐 것처럼 알려 줘요. 실제 택배사 API(스마트택배 등)를 붙이면 track()만 바꿔요(검증 필요: 업체 약관·요금).
 * - 이력 근거는 "업체 조회", 시각은 택배사가 알려 준 시각(이력의 상태 변경 일시)
 * - 미수령 신고 중이거나 관리자가 이미 바꾼 배송은 건드리지 않아요
 * - 배송 완료면 관리자 배송완료 처리와 같은 뒷일(자동 구매 확정 예정 알림·교환 완료)을 해요
 * 꺼져 있으면(기본 off) 지금처럼 관리자가 배송완료 처리를 해요.
 */
@Service
public class CarrierSync {

    static final Logger log = LoggerFactory.getLogger(CarrierSync.class);

    /** 택배사가 알려 준 한 단계 */
    public record Step(String status, LocalDateTime at) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final AdminShippingService shipping;
    private final OrderNotifier notifier;
    private final String carrier;
    private final int stepMinutes;

    public CarrierSync(JdbcClient jdbc, TransactionTemplate tx, AdminShippingService shipping, OrderNotifier notifier,
                       @Value("${shop.shipping.carrier:off}") String carrier, @Value("${shop.shipping.fake-step-minutes:2}") int stepMinutes) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.shipping = shipping;
        this.notifier = notifier;
        this.carrier = carrier;
        this.stepMinutes = Math.max(1, stepMinutes);
    }

    public boolean enabled() {
        return "fake".equals(carrier);
    }

    /** 가짜 택배사 조회: 집하 + n단계 × step분. 지금까지 일어난 단계만 돌려줘요 */
    public static List<Step> fakeTrack(LocalDateTime pickedUpAt, int stepMinutes, LocalDateTime now) {
        List<Step> steps = new ArrayList<>();
        String[] next = {"DELIVERY_STATUS.IN_TRANSIT", "DELIVERY_STATUS.OUT_FOR_DELIVERY", "DELIVERY_STATUS.DELIVERED"};
        for (int i = 0; i < next.length; i++) {
            LocalDateTime at = pickedUpAt.plusMinutes((long) stepMinutes * (i + 1));
            if (at.isAfter(now)) break;
            steps.add(new Step(next[i], at));
        }
        return steps;
    }

    /** 한 번 돌리기 (켜져 있을 때만). 돌려준 값 = 바꾼 단계 수 */
    public int syncOnce() {
        return enabled() ? syncOnce(LocalDateTime.now()) : 0;
    }

    /** 기준 시각을 정해서 돌리기 (테스트는 시간을 앞당겨 불러요) */
    public int syncOnce(LocalDateTime now) {
        List<Map<String, Object>> rows = jdbc.sql("""
                SELECT delivery_id, picked_up_at FROM delivery
                 WHERE status IN ('DELIVERY_STATUS.PICKED_UP', 'DELIVERY_STATUS.IN_TRANSIT', 'DELIVERY_STATUS.OUT_FOR_DELIVERY')
                   AND tracking_no IS NOT NULL AND not_received_reported_at IS NULL
                 ORDER BY picked_up_at LIMIT 500""").query().listOfRows();
        int changed = 0;
        for (var r : rows) {
            long id = ((Number) r.get("delivery_id")).longValue();
            Object p = r.get("picked_up_at");
            LocalDateTime picked = p instanceof java.sql.Timestamp t ? t.toLocalDateTime() : (LocalDateTime) p;
            for (Step s : fakeTrack(picked, stepMinutes, now)) {
                try {
                    Boolean ok = tx.execute(st -> shipping.applyCarrierStatus(id, s.status(), s.at(), "DOOR"));
                    if (Boolean.TRUE.equals(ok)) changed++;
                } catch (RuntimeException e) {
                    log.warn("택배사 조회 반영 실패 (delivery {}, {}): {}", id, s.status(), e.getMessage());
                    break;
                }
            }
        }
        if (changed > 0) notifier.dispatchPending("SYSTEM:CARRIER");   // 배송 완료 알림 메일
        return changed;
    }
}
