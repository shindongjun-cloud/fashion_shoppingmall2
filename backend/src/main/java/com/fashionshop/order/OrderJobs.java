package com.fashionshop.order;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.common.db.DbSession;
import com.fashionshop.payment.PaymentService;

/**
 * 주문·결제 정기 작업
 * 1) 확인 필요(UNKNOWN) 결제: 토스에 조회해서 정리 (10분 안이면 같은 키로 재승인)
 * 2) 결제창만 열어 두고 돌아오지 않은 결제(진행 중, 승인 요청 전): 주문 결제 만료가 지나면 "만료"
 * 3) 결제 만료가 지난 결제 대기 주문: "만료" → 재고 예약이 풀려요(T1). 진행 중·확인 필요 결제가 있으면 건너뛰어요(O-128)
 * 4) 구매 확정 예정 알림: 자동 확정이 24시간 안에 오는 주문에 하루 전 알림(주문·확정일마다 한 번)
 * 5) 자동 구매 확정: 배송 완료 + 7일이 지난 물건. 진행 중 클레임·미수령 신고·처리 필요 "배송 문제" 메모가 있으면 건너뛰어요(O-140)
 * 7) (Schedule) 택배사 조회: CarrierSync, 데모 가짜 택배사가 켜져 있을 때만
 * 6) 포장 사진 파기: 파기 예정일(출고 + 4개월)이 지난 사진. 분쟁 중인 주문은 미뤄요(IV-80)
 */
@Service
public class OrderJobs {

    static final Logger log = LoggerFactory.getLogger(OrderJobs.class);
    static final String BY = "SYSTEM:JOB";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final DbSession session;
    private final OrderService orders;
    private final PaymentService payments;
    private final OrderNotifier notifier;
    private final AdminShippingService shipping;

    public OrderJobs(JdbcClient jdbc, TransactionTemplate tx, DbSession session, OrderService orders, PaymentService payments,
                     OrderNotifier notifier, AdminShippingService shipping) {
        this.notifier = notifier;
        this.shipping = shipping;
        this.jdbc = jdbc;
        this.tx = tx;
        this.session = session;
        this.orders = orders;
        this.payments = payments;
    }

    /** 한 번 돌리기. 돌려준 값 = 만료한 주문 수 */
    public int runOnce() {
        List<Long> unknown = jdbc.sql("SELECT payment_id FROM payment WHERE status = 'PAYMENT_STATUS.UNKNOWN' ORDER BY unknown_at LIMIT 100")
                .query(Long.class).list();
        for (long id : unknown) {
            try {
                payments.recheck(id, PaymentService.Actor.job());
            } catch (RuntimeException e) {
                log.error("확인 필요 결제 정리 실패 (payment {}): {}", id, e.getMessage());
            }
        }

        List<Long> abandoned = jdbc.sql("""
                SELECT p.payment_id FROM payment p JOIN orders o ON o.order_id = p.order_id
                 WHERE p.status = 'PAYMENT_STATUS.IN_PROGRESS' AND p.pg_payment_key IS NULL AND o.payment_expires_at <= NOW(3)
                 LIMIT 500""").query(Long.class).list();
        for (long id : abandoned) {
            tx.executeWithoutResult(s -> {
                session.set(DbSession.PAYMENT_REASON_TYPE, "ABANDONED");
                session.set(DbSession.PAYMENT_ACTOR_TYPE, "JOB");
                jdbc.sql("""
                        UPDATE payment SET status = 'PAYMENT_STATUS.EXPIRED', fail_guide_type = 'FAIL_GUIDE_TYPE.RETRY', updated_by = ?
                         WHERE payment_id = ? AND status = 'PAYMENT_STATUS.IN_PROGRESS' AND pg_payment_key IS NULL""").params(BY, id).update();
            });
        }

        List<Long> due = jdbc.sql("""
                SELECT o.order_id FROM orders o
                 WHERE o.status = 'ORDER_STATUS.PENDING' AND o.payment_expires_at <= NOW(3)
                   AND NOT EXISTS (SELECT 1 FROM payment p WHERE p.order_id = o.order_id
                                    AND p.status IN ('PAYMENT_STATUS.IN_PROGRESS', 'PAYMENT_STATUS.UNKNOWN'))
                 LIMIT 500""").query(Long.class).list();
        int expired = 0;
        for (long id : due) {
            try {
                tx.executeWithoutResult(s -> {
                    orders.closeUnpaid(id, "EXPIRED", "PAYMENT_EXPIRED", "결제 시간 초과", BY, null);
                    notifier.paymentExpired(id, BY);   // 결제 기한 만료 알림 (아래 dispatchPending이 보내요)
                });
                expired++;
            } catch (RuntimeException e) {
                log.error("주문 만료 실패 (order {}): {}", id, e.getMessage());
            }
        }
        confirmOnce();
        int purged = shipping.purgePhotos(BY);
        if (purged > 0) log.info("포장 사진 파기 {}장", purged);
        return expired;
    }

    /** 4) 알림, 5) 자동 확정 결과 */
    public record ConfirmRun(int noticed, int confirmedItems) {
    }

    public ConfirmRun confirmOnce() {
        // 4) 하루 전 알림: 확정 예정이 지금 ~ 24시간 뒤인 주문 (주문마다 가장 이른 예정일)
        List<Map<String, Object>> soon = jdbc.sql("""
                SELECT oi.order_id, MIN(oi.auto_confirm_at) AS at FROM order_item oi
                 WHERE oi.status IN ('ORDER_ITEM_STATUS.DELIVERED', 'ORDER_ITEM_STATUS.EXCHANGED') AND oi.auto_confirm_at > NOW(3) AND oi.auto_confirm_at <= NOW(3) + INTERVAL 1 DAY
                   AND NOT %s
                 GROUP BY oi.order_id LIMIT 500""".formatted(OrderService.CONFIRM_BLOCKED)).query().listOfRows();   // 미뤄질 물건에는 "내일 확정" 안내를 보내지 않아요
        int noticed = 0;
        for (var r : soon) {
            long id = ((Number) r.get("order_id")).longValue();
            try {
                Boolean sent = tx.execute(s -> notifier.confirmSoon(id, (LocalDateTime) r.get("at"), BY));
                if (Boolean.TRUE.equals(sent)) noticed++;
            } catch (RuntimeException e) {
                log.error("구매 확정 예정 알림 실패 (order {}): {}", id, e.getMessage());
            }
        }
        // 대기 알림 발송 (방금 남긴 하루 전 알림 + 앞에서 놓친 것)
        notifier.dispatchPending(BY);
        // 5) 자동 확정: 주문마다 따로 트랜잭션
        List<Long> due = jdbc.sql("""
                SELECT DISTINCT oi.order_id FROM order_item oi
                 WHERE oi.status IN ('ORDER_ITEM_STATUS.DELIVERED', 'ORDER_ITEM_STATUS.EXCHANGED') AND oi.auto_confirm_at <= NOW(3) AND NOT %s
                 LIMIT 500""".formatted(OrderService.CONFIRM_BLOCKED)).query(Long.class).list();   // 미루는 물건은 빼야 500건 자리를 막지 않아요
        int confirmed = 0;
        for (long id : due) {
            try {
                Integer n = tx.execute(s -> orders.autoConfirm(id, BY));
                confirmed += n == null ? 0 : n;
            } catch (RuntimeException e) {
                log.error("자동 구매 확정 실패 (order {}): {}", id, e.getMessage());
            }
        }
        if (noticed > 0 || confirmed > 0) log.info("구매 확정 예정 알림 {}건, 자동 구매 확정 {}개", noticed, confirmed);
        return new ConfirmRun(noticed, confirmed);
    }

    /** 1분마다. 테스트에서는 끄고(shop.jobs.enabled=false) runOnce()를 직접 불러요 */
    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "shop.jobs.enabled", havingValue = "true", matchIfMissing = true)
    static class Schedule {
        private final OrderJobs jobs;
        private final CarrierSync carrier;

        Schedule(OrderJobs jobs, CarrierSync carrier) {
            this.jobs = jobs;
            this.carrier = carrier;
        }

        @Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
        void run() {
            if (com.fashionshop.common.SeedGate.busy()) return;   // 데모 데이터를 만드는 중이면 건너뛰어요
            try {
                int n = jobs.runOnce();
                if (n > 0) log.info("결제 만료 주문 {}건 정리", n);
            } catch (RuntimeException e) {
                log.error("주문 정기 작업 실패: {}", e.getMessage());
            }
            try {
                int n = carrier.syncOnce();   // 가짜 택배사(데모): 이동 중 → 배송 출발 → 배송 완료
                if (n > 0) log.info("택배사 조회로 배송 상태 {}건 반영", n);
            } catch (RuntimeException e) {
                log.error("택배사 조회 작업 실패: {}", e.getMessage());
            }
        }
    }
}
