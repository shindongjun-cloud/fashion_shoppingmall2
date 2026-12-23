package com.fashionshop.customer;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * 끝난 세션 정리 (C-100): 로그인·비회원 세션은 끝난 뒤 3개월 보관하고 지워요(로그인 기록 보관 기간, 검증 필요).
 * "끝난 때" = 종료·강제 종료면 마지막 수정 일시(상태를 바꾼 때), 사용 중인데 만료됐으면 만료 일시.
 * 다른 테이블이 세션을 FK로 가리키지 않아서 바로 지워도 돼요. 매일 VerificationCleanupJobs가 불러요
 */
@Service
public class SessionCleanup {

    public static final int KEEP_MONTHS = 3;

    private final JdbcClient jdbc;

    public SessionCleanup(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 5천 줄씩 나눠서 지워요. 돌려준 값 = 지운 줄 수 */
    public int purge(int keepMonths) {
        int total = 0, n;
        do {
            n = jdbc.sql("""
                    DELETE FROM session
                     WHERE (status <> 'SESSION_STATUS.ACTIVE' AND updated_at < NOW(3) - INTERVAL ? MONTH)
                        OR (status = 'SESSION_STATUS.ACTIVE' AND expires_at < NOW(3) - INTERVAL ? MONTH)
                     LIMIT 5000""").params(keepMonths, keepMonths).update();
            total += n;
        } while (n == 5000);
        return total;
    }
}
