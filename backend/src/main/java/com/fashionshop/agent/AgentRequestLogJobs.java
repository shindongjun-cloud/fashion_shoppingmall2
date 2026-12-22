package com.fashionshop.agent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** 에이전트 요청 기록 매일 정리: 30일 지난 기록 삭제 (매일 새벽 4시 10분, 5천 줄씩 나눠서) */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "shop.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class AgentRequestLogJobs {

    public static final int KEEP_DAYS = 30;

    static final Logger log = LoggerFactory.getLogger(AgentRequestLogJobs.class);

    private final AgentActivityService activity;

    AgentRequestLogJobs(AgentActivityService activity) {
        this.activity = activity;
    }

    @Scheduled(cron = "0 10 4 * * *", zone = "Asia/Seoul")
    void run() {
        if (com.fashionshop.common.SeedGate.busy()) return;   // 데모 데이터를 만드는 중이면 건너뛰어요
        try {
            int n = activity.purge(KEEP_DAYS);
            if (n > 0) log.info("에이전트 요청 기록 {}일 지난 줄 {}개 정리", KEEP_DAYS, n);
        } catch (RuntimeException e) {
            log.error("에이전트 요청 기록 정리 실패: {}", e.getMessage());
        }
    }

}
