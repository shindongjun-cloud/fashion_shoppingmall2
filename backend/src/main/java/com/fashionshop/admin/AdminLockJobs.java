package com.fashionshop.admin;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 관리자 잠금 자동 해제 (1분마다, 2026-12-24 AD-09 개정).
 * 로그인할 때도 바로 풀지만, 관리자 계정 화면이 "잠금"으로 남아 있지 않게 정기적으로도 풀어요
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "shop.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class AdminLockJobs {

    private static final Logger log = LoggerFactory.getLogger(AdminLockJobs.class);
    private final AdminSessionService sessions;

    AdminLockJobs(AdminSessionService sessions) {
        this.sessions = sessions;
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    void run() {
        if (com.fashionshop.common.SeedGate.busy()) return;   // 데모 데이터를 만드는 중이면 건너뛰어요
        try {
            int n = sessions.autoUnlock(null);
            if (n > 0) log.info("관리자 잠금 {}건을 자동으로 풀었어요 (잠긴 지 {}분 지남)", n, AdminSessionService.LOCK_MINUTES);
        } catch (RuntimeException e) {
            log.error("관리자 잠금 자동 해제 실패: {}", e.getMessage());
        }
    }
}
