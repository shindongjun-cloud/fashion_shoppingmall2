package com.fashionshop.order;

import java.time.LocalDate;
import java.time.ZoneId;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** 다음 해 영업일 달력 준비 (O-126, 매일 새벽 4시 40분. 11월 1일부터 다음 해가 없으면 만들어요) */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "shop.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class BusinessCalendarJobs {

    static final Logger log = LoggerFactory.getLogger(BusinessCalendarJobs.class);

    private final BusinessCalendarService calendar;
    private final com.fashionshop.admin.AdminAccountService admins;

    BusinessCalendarJobs(BusinessCalendarService calendar, com.fashionshop.admin.AdminAccountService admins) {
        this.calendar = calendar;
        this.admins = admins;
    }

    @Scheduled(cron = "0 40 4 * * *", zone = "Asia/Seoul")
    void run() {
        if (com.fashionshop.common.SeedGate.busy()) return;   // 데모 데이터를 만드는 중이면 건너뛰어요
        try {
            int n = calendar.prepareNextYearIfDue(LocalDate.now(ZoneId.of("Asia/Seoul")), admins.systemAdminId(), "SYSTEM:JOB");
            if (n > 0) log.info("다음 해 영업일 달력 {}일을 '예정'으로 만들었어요. 음력·대체공휴일은 관리자가 넣어야 해요", n);
        } catch (RuntimeException e) {
            log.error("영업일 달력 준비 실패: {}", e.getMessage());
        }
    }
}
