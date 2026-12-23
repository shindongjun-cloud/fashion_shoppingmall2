package com.fashionshop.customer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** 고객 기록 매일 정리 (매일 새벽 4시 20분): 이메일·휴대폰 인증 30일 지난 행(C-95, C-106), 끝난 지 3개월 지난 세션(C-100) */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "shop.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class VerificationCleanupJobs {

    static final Logger log = LoggerFactory.getLogger(VerificationCleanupJobs.class);

    private final VerificationCleanup cleanup;
    private final SessionCleanup sessions;

    VerificationCleanupJobs(VerificationCleanup cleanup, SessionCleanup sessions) {
        this.cleanup = cleanup;
        this.sessions = sessions;
    }

    @Scheduled(cron = "0 20 4 * * *", zone = "Asia/Seoul")
    void run() {
        if (com.fashionshop.common.SeedGate.busy()) return;   // 데모 데이터를 만드는 중이면 건너뛰어요
        try {
            var r = cleanup.purge(VerificationCleanup.KEEP_DAYS);
            if (r.emails() + r.phones() > 0) log.info("인증 기록 {}일 지난 줄 정리: 이메일 {}개, 휴대폰 {}개", VerificationCleanup.KEEP_DAYS, r.emails(), r.phones());
        } catch (RuntimeException e) {
            log.error("인증 기록 정리 실패: {}", e.getMessage());
        }
        try {
            int n = sessions.purge(SessionCleanup.KEEP_MONTHS);
            if (n > 0) log.info("끝난 지 {}개월 지난 세션 {}개 정리", SessionCleanup.KEEP_MONTHS, n);
        } catch (RuntimeException e) {
            log.error("세션 정리 실패: {}", e.getMessage());
        }
    }
}
