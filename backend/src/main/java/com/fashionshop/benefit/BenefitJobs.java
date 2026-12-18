package com.fashionshop.benefit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 혜택 정기 작업: 만료된 적립금 소멸, 기한 지난 쿠폰 만료 (1시간마다) */
@Service
public class BenefitJobs {

    static final Logger log = LoggerFactory.getLogger(BenefitJobs.class);
    static final String BY = "SYSTEM:JOB";

    private final BenefitService benefits;
    private final TransactionTemplate tx;

    public BenefitJobs(BenefitService benefits, TransactionTemplate tx) {
        this.benefits = benefits;
        this.tx = tx;
    }

    public int runOnce() {
        Integer n = tx.execute(s -> benefits.expire(BY));
        return n == null ? 0 : n;
    }

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "shop.jobs.enabled", havingValue = "true", matchIfMissing = true)
    static class Schedule {
        private final BenefitJobs jobs;

        Schedule(BenefitJobs jobs) {
            this.jobs = jobs;
        }

        @Scheduled(fixedDelay = 3_600_000, initialDelay = 60_000)
        void run() {
            if (com.fashionshop.common.SeedGate.busy()) return;   // 데모 데이터를 만드는 중이면 건너뛰어요
            try {
                int n = jobs.runOnce();
                if (n > 0) log.info("적립금 소멸·쿠폰 만료 {}건", n);
            } catch (RuntimeException e) {
                log.error("혜택 정기 작업 실패: {}", e.getMessage());
            }
        }
    }
}
