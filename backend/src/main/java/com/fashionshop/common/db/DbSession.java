package com.fashionshop.common.db;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 트리거에 넘기는 MySQL 세션 변수(@admin_id, @order_reason_type 등)를 넣는 도구예요.
 *
 * 왜 필요한가요?
 * - 트리거는 "누가, 왜 바꿨는지"를 앱이 미리 넣어 둔 @변수에서 읽어요 (sql/README.md 표).
 * - @변수는 "DB 연결 하나"에만 보여요. 그래서 꼭 쓰기와 같은 트랜잭션(=같은 연결) 안에서 넣어야 해요.
 * - 연결은 풀(pool)에서 돌려 쓰기 때문에, 트랜잭션이 끝나면 모두 비워서 다음 요청이 물려받지 않게 해요.
 *
 * 사용 예 (@Transactional 메서드 안에서):
 *   dbSession.set(DbSession.ADMIN_ID, adminId);
 *   dbSession.set(DbSession.AUDIT_REASON, "정책 변경");
 */
@Component
public class DbSession {

    public static final String ADMIN_ID = "admin_id";
    public static final String AUDIT_REASON = "audit_reason";
    public static final String ADMIN_SESSION_ID = "admin_session_id";
    public static final String ADMIN_IP_MASKED = "admin_ip_masked";
    public static final String ORDER_REASON_TYPE = "order_reason_type";
    public static final String ORDER_REASON = "order_reason";
    public static final String ITEM_REASON_TYPE = "item_reason_type";
    public static final String ITEM_REASON = "item_reason";
    public static final String PAYMENT_REASON_TYPE = "payment_reason_type";
    public static final String PAYMENT_REASON = "payment_reason";
    public static final String PAYMENT_ACTOR_TYPE = "payment_actor_type";
    public static final String DELIVERY_SOURCE_TYPE = "delivery_source_type";
    public static final String DELIVERY_CHANGED_AT = "delivery_changed_at";
    public static final String DELIVERY_REASON = "delivery_reason";
    public static final String CLAIM_REASON = "claim_reason";
    public static final String GRANT_REASON = "grant_reason";

    /** 앱이 넣을 수 있는 변수 전체. 여기에 없는 이름은 거부해요 (@trg_…_allow 같은 트리거 내부 표시 보호). */
    static final List<String> NAMES = List.of(ADMIN_ID, AUDIT_REASON, ADMIN_SESSION_ID, ADMIN_IP_MASKED,
            ORDER_REASON_TYPE, ORDER_REASON, ITEM_REASON_TYPE, ITEM_REASON,
            PAYMENT_REASON_TYPE, PAYMENT_REASON, PAYMENT_ACTOR_TYPE,
            DELIVERY_SOURCE_TYPE, DELIVERY_CHANGED_AT, DELIVERY_REASON, CLAIM_REASON, GRANT_REASON);

    private static final String CLEAR_SQL = "SET " + String.join(", ", NAMES.stream().map(n -> "@" + n + " = NULL").toList());
    private static final Object CLEANUP_KEY = new Object();

    private final JdbcTemplate jdbc;

    public DbSession(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void set(String name, Object value) {
        if (!NAMES.contains(name)) {
            throw new IllegalArgumentException("모르는 세션 변수예요: " + name);
        }
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("세션 변수는 @Transactional 안에서만 넣을 수 있어요 (같은 DB 연결이어야 해요)");
        }
        registerCleanup();
        jdbc.update("SET @" + name + " = ?", value);
    }

    /** 트랜잭션이 끝난 뒤(커밋·롤백 모두) 변수를 비워요. JPA는 커밋 때 쓰기를 하므로 "끝난 뒤"여야 해요. */
    private void registerCleanup() {
        if (TransactionSynchronizationManager.hasResource(CLEANUP_KEY)) {
            return;
        }
        TransactionSynchronizationManager.bindResource(CLEANUP_KEY, Boolean.TRUE);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                TransactionSynchronizationManager.unbindResourceIfPossible(CLEANUP_KEY);
                jdbc.execute(CLEAR_SQL);
            }
        });
    }
}
