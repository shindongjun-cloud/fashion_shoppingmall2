package com.fashionshop.check;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** 정기 점검: 매일 새벽 5시(정리 작업들이 끝난 뒤). 어긋난 점검이 있으면 로그에 남기고 대시보드 카드에 보여요 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "shop.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class IntegrityCheckJobs {

    private final IntegrityCheckService checks;

    IntegrityCheckJobs(IntegrityCheckService checks) {
        this.checks = checks;
    }

    @Scheduled(cron = "0 0 5 * * *", zone = "Asia/Seoul")
    void run() {
        if (com.fashionshop.common.SeedGate.busy()) return;   // 데모 데이터를 만드는 중이면 건너뛰어요
        var r = checks.run();
        if (r.problems() + r.errors() > 0)
            IntegrityCheckService.log.warn("정기 점검: {}개 중 어긋남 {}개, 오류 {}개", r.total(), r.problems(), r.errors());
    }
}
