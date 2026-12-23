package com.fashionshop.customer;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * 인증 기록 정리: 이메일 인증(C-95)·휴대폰 인증(C-106)은 30일 지나면 지워요.
 * 인증번호는 몇 분 안에 끝나고, 하루 요청 한도는 최근 24시간만 세요. 30일은 명의 도용 문의 대응까지 감당하는 기간이에요.
 * 가입에 이메일 인증이 있었는지(C-99)는 가입할 때만 확인해요(충돌 K1). 그래서 지워도 괜찮아요.
 * 매일 VerificationCleanupJobs가 불러요(테스트에서도 직접 불러요)
 */
@Service
public class VerificationCleanup {

    public static final int KEEP_DAYS = 30;

    private final JdbcClient jdbc;

    public VerificationCleanup(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Result(int emails, int phones) {
    }

    public Result purge(int keepDays) {
        return new Result(purge("email_verification", keepDays), purge("phone_verification", keepDays));
    }

    /** 표 이름은 위의 두 개로 고정이에요. 5천 줄씩 나눠서 지워요 */
    private int purge(String table, int keepDays) {
        int total = 0, n;
        do {
            n = jdbc.sql("DELETE FROM " + table + " WHERE created_at < NOW(3) - INTERVAL ? DAY LIMIT 5000").param(keepDays).update();
            total += n;
        } while (n == 5000);
        return total;
    }
}
