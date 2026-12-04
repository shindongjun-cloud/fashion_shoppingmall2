package com.fashionshop.order;

import java.util.List;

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

    public OrderJobs(JdbcClient jdbc, TransactionTemplate tx, DbSession session, OrderService orders, PaymentService payments) {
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
                tx.executeWithoutResult(s -> orders.closeUnpaid(id, "EXPIRED", "PAYMENT_EXPIRED", "결제 시간 초과", BY, null));
                expired++;
            } catch (RuntimeException e) {
                log.error("주문 만료 실패 (order {}): {}", id, e.getMessage());
            }
        }
        return expired;
    }

    /** 1분마다. 테스트에서는 끄고(shop.jobs.enabled=false) runOnce()를 직접 불러요 */
    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "shop.jobs.enabled", havingValue = "true", matchIfMissing = true)
    static class Schedule {
        private final OrderJobs jobs;

        Schedule(OrderJobs jobs) {
            this.jobs = jobs;
        }

        @Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
        void run() {
            try {
                int n = jobs.runOnce();
                if (n > 0) log.info("결제 만료 주문 {}건 정리", n);
            } catch (RuntimeException e) {
                log.error("주문 정기 작업 실패: {}", e.getMessage());
            }
        }
    }
}
