package com.fashionshop.customer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** 회원 알림 작업: 1분마다 대기 알림 보내기, 매일 오전 9시 정해진 때 알림 남기기(사람이 깨어 있는 시간) */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "shop.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class MemberNoticeJobs {

    static final Logger log = LoggerFactory.getLogger(MemberNoticeJobs.class);

    private final MemberNoticeService notices;
    private final MemberNotifier notifier;

    MemberNoticeJobs(MemberNoticeService notices, MemberNotifier notifier) {
        this.notices = notices;
        this.notifier = notifier;
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 45_000)
    void dispatch() {
        if (com.fashionshop.common.SeedGate.busy()) return;   // 데모 데이터를 만드는 중이면 건너뛰어요
        try {
            notifier.dispatchPending(MemberNoticeService.BY);
        } catch (RuntimeException e) {
            log.error("회원 알림 발송 실패: {}", e.getMessage());
        }
    }

    @Scheduled(cron = "0 0 9 * * *", zone = "Asia/Seoul")
    void daily() {
        if (com.fashionshop.common.SeedGate.busy()) return;
        try {
            var r = notices.queueDue();
            if (r.pointExpire() + r.marketing() + r.agentExpire() > 0)
                log.info("회원 알림 남김: 포인트 소멸 예정 {}건, 마케팅 동의 확인 {}건, 위임 만료 예정 {}건", r.pointExpire(), r.marketing(), r.agentExpire());
        } catch (RuntimeException e) {
            log.error("회원 알림 남기기 실패: {}", e.getMessage());
        }
    }
}
