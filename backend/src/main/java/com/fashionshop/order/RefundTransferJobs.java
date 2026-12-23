package com.fashionshop.order;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 직접 송금 정기 작업: 매일 09:10 계좌 재요청(7일마다 최대 3번, RF-73), 매일 04:30 송금 + 30일 지난 계좌 원문 지우기 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "shop.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class RefundTransferJobs {

    static final Logger log = LoggerFactory.getLogger(RefundTransferJobs.class);
    static final String BY = "SYSTEM:REFUND_TRANSFER";

    private final RefundTransferService transfers;
    private final OrderNotifier notifier;
    private final TransactionTemplate tx;

    RefundTransferJobs(RefundTransferService transfers, OrderNotifier notifier, PlatformTransactionManager txm) {
        this.transfers = transfers;
        this.notifier = notifier;
        this.tx = new TransactionTemplate(txm);
    }

    @Scheduled(cron = "0 10 9 * * *", zone = "Asia/Seoul")
    void rerequest() {
        if (com.fashionshop.common.SeedGate.busy()) return;
        try {
            Integer n = tx.execute(s -> transfers.rerequestDue(BY));
            notifier.dispatchPending(BY);
            if (n != null && n > 0) log.info("환불 계좌 재요청·관리자 알림 {}건", n);
        } catch (RuntimeException e) {
            log.error("환불 계좌 재요청 실패: {}", e.getMessage());
        }
    }

    @Scheduled(cron = "0 30 4 * * *", zone = "Asia/Seoul")
    void destroy() {
        try {
            Integer n = tx.execute(s -> transfers.destroyDue(BY));
            if (n != null && n > 0) log.info("송금 30일 지난 환불 계좌 원문 {}건 지움", n);
        } catch (RuntimeException e) {
            log.error("환불 계좌 지우기 실패: {}", e.getMessage());
        }
    }
}
