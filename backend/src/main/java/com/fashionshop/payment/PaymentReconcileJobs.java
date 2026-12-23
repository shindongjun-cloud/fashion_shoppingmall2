package com.fashionshop.payment;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** 결제 대사·웹훅 정기 작업: 매일 06:30 대사(PM-34), 1분마다 웹훅 재시도, 매일 04:50 1년 지난 웹훅 기록 삭제(PM-94) */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "shop.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class PaymentReconcileJobs {

    private final PaymentReconciler reconciler;
    private final TossWebhookService webhooks;

    PaymentReconcileJobs(PaymentReconciler reconciler, TossWebhookService webhooks) {
        this.reconciler = reconciler;
        this.webhooks = webhooks;
    }

    @Scheduled(cron = "0 30 6 * * *", zone = "Asia/Seoul")
    void daily() {
        if (com.fashionshop.common.SeedGate.busy()) return;
        try {
            var r = reconciler.runDaily();
            PaymentReconciler.log.info("매일 대사: {}건 비교, 정정 {}건, 차이 {}건, 응답 없음 {}건", r.checked(), r.fixed(), r.diffs().size(), r.noResponse());
        } catch (RuntimeException e) {
            PaymentReconciler.log.error("매일 대사 실패: {}", e.getMessage());
        }
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 50_000)
    void retryWebhooks() {
        if (com.fashionshop.common.SeedGate.busy()) return;
        try {
            webhooks.processDue();
        } catch (RuntimeException e) {
            TossWebhookService.log.warn("웹훅 재시도 실패: {}", e.getMessage());
        }
    }

    @Scheduled(cron = "0 50 4 * * *", zone = "Asia/Seoul")
    void purge() {
        try {
            webhooks.purgeExpired();
        } catch (RuntimeException e) {
            TossWebhookService.log.warn("웹훅 기록 삭제 실패: {}", e.getMessage());
        }
    }
}
