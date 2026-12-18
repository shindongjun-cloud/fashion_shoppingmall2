package com.fashionshop.customer;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 탈퇴 정기 작업 (1시간마다): 보류 → 유예(진행 중인 일이 끝났으면, C-51), 유예가 끝난 탈퇴 완료(한 건씩 따로 거래) */
@Service
public class WithdrawalJobs {

    static final Logger log = LoggerFactory.getLogger(WithdrawalJobs.class);

    private final CustomerAccountService accounts;
    private final JdbcClient jdbc;

    public WithdrawalJobs(CustomerAccountService accounts, JdbcClient jdbc) {
        this.accounts = accounts;
        this.jdbc = jdbc;
    }

    /** @return {유예로 넘긴 수, 완료한 수} */
    public int[] runOnce() {
        int moved = accounts.promoteHeldWithdrawals();
        List<Long> due = jdbc.sql("""
                SELECT withdrawal_id FROM member_withdrawal
                 WHERE status = 'WITHDRAWAL_STATUS.GRACE' AND grace_end_at <= NOW(3) ORDER BY withdrawal_id""")
                .query(Long.class).list();
        int done = 0;
        for (long id : due) {
            try {
                accounts.completeWithdrawal(id);
                done++;
            } catch (RuntimeException e) {
                log.error("탈퇴 완료 실패 (탈퇴ID {}): {}", id, e.getMessage());
            }
        }
        return new int[] {moved, done};
    }

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "shop.jobs.enabled", havingValue = "true", matchIfMissing = true)
    static class Schedule {
        private final WithdrawalJobs jobs;

        Schedule(WithdrawalJobs jobs) {
            this.jobs = jobs;
        }

        @Scheduled(fixedDelay = 3_600_000, initialDelay = 90_000)
        void run() {
            if (com.fashionshop.common.SeedGate.busy()) return;   // 데모 데이터를 만드는 중이면 건너뛰어요
            try {
                int[] n = jobs.runOnce();
                if (n[0] + n[1] > 0) log.info("탈퇴 보류→유예 {}건, 완료 {}건", n[0], n[1]);
            } catch (RuntimeException e) {
                log.error("탈퇴 정기 작업 실패: {}", e.getMessage());
            }
        }
    }
}
