package com.fashionshop.common.db;

import java.time.LocalDateTime;
import java.time.ZoneId;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 데모 데이터용 "DB 시계 돌리기": MySQL의 SET TIMESTAMP로 이 연결의 NOW()를 과거 시각으로 바꿔요.
 * 그러면 쓰기 함수·DEFAULT·트리거가 모두 그 시각을 "지금"으로 봐서, 1월에 등록한 상품처럼 자연스럽게 들어가요.
 * 트랜잭션이 끝나면 원래 시계로 돌려놔요. ⚠️ 데모 데이터에서만 써요 (실제 운영 기록을 과거로 만들면 안 돼요).
 */
@Component
public class DbClock {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Object CLEANUP_KEY = new Object();

    private final JdbcTemplate jdbc;

    public DbClock(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void travelTo(LocalDateTime seoulTime) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("DB 시계는 @Transactional 안에서만 바꿀 수 있어요");
        }
        if (!TransactionSynchronizationManager.hasResource(CLEANUP_KEY)) {
            TransactionSynchronizationManager.bindResource(CLEANUP_KEY, Boolean.TRUE);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    TransactionSynchronizationManager.unbindResourceIfPossible(CLEANUP_KEY);
                    jdbc.execute("SET TIMESTAMP = DEFAULT");
                }
            });
        }
        double epoch = seoulTime.atZone(SEOUL).toInstant().toEpochMilli() / 1000.0;
        jdbc.update("SET TIMESTAMP = ?", epoch);
    }
}
