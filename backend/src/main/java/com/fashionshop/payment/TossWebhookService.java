package com.fashionshop.payment;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.payment.PaymentService.Actor;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 토스 웹훅 수신 (설계 04 표 6 "결제사 웹훅 수신").
 * <ul>
 * <li>받은 내용은 가려서(숫자 8자리 이상 → *) 기록만 해요. 반영은 받은 내용이 아니라 토스에 다시 물어본 결과로 해요(PaymentReconciler).
 * 그래서 누가 가짜 알림을 보내도 결제 상태를 바꿀 수 없어요(토스 결제 웹훅에는 서명이 없어서요)</li>
 * <li>같은 알림은 1행만(중복 확인 키 UK, PM-89). 처리 시도 0~10번(PM-91): 토스가 응답하지 않으면 재시도 대기(1·2·4…분, 최대 60분),
 * 10번이 넘으면 실패 + 최고 관리자 메일</li>
 * <li>우리 결제를 찾지 못하면 "무시". 받은 기록은 1년 뒤 지워요(PM-94, 분쟁 보존이면 남김)</li>
 * </ul>
 */
@Service
public class TossWebhookService {

    static final Logger log = LoggerFactory.getLogger(TossWebhookService.class);
    static final int MAX_ATTEMPTS = 10;
    static final int MAX_BODY = 64 * 1024;
    static final List<String> TYPES = List.of("PAYMENT_STATUS_CHANGED", "CANCEL_STATUS_CHANGED");

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final PaymentReconciler reconciler;
    private final JsonMapper json = JsonMapper.builder().build();

    public TossWebhookService(JdbcClient jdbc, TransactionTemplate tx, PaymentReconciler reconciler) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.reconciler = reconciler;
    }

    /** 받은 결과: 저장한 행 ID(중복·모르는 알림이면 null) */
    public record Received(Long eventId, String result) {
    }

    /** 받기: 기록 후 바로 처리해 봐요. 처리가 실패해도 토스에는 200으로 답해요(재시도는 우리 정기 작업이 해요) */
    public Received receive(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > MAX_BODY) throw new IllegalArgumentException("웹훅 내용이 비었거나 너무 커요");
        JsonNode root;
        try {
            root = json.readTree(raw);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("웹훅 내용이 JSON이 아니에요");
        }
        String type = PaymentService.text(root, "eventType");
        if (type == null || !TYPES.contains(type)) return new Received(null, "IGNORED_TYPE");   // 우리가 쓰지 않는 알림 (기록하지 않음)
        JsonNode data = root.hasNonNull("data") ? root.get("data") : json.createObjectNode();
        String paymentKey = PaymentService.text(data, "paymentKey");
        String state = "CANCEL_STATUS_CHANGED".equals(type) ? PaymentService.text(data, "cancelStatus") : PaymentService.text(data, "status");
        String created = PaymentService.text(root, "createdAt");
        String dedup = cut(String.join("|", type, nz(paymentKey), nz(state), nz(PaymentService.text(data, "transactionKey")), nz(created)), 200);
        LocalDateTime occurred = parseLocal(created);
        Long paymentId = paymentKey == null ? null
                : jdbc.sql("SELECT payment_id FROM payment WHERE pg_payment_key = ?").param(paymentKey).query(Long.class).optional().orElse(null);
        int n = jdbc.sql("""
                INSERT IGNORE INTO pg_webhook_event (dedup_key, event_type, pg_payment_key, payment_id, body_masked, pg_occurred_at, delete_scheduled_at,
                       created_at, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, NOW(3) + INTERVAL 1 YEAR, NOW(3), 'SYSTEM:WEBHOOK', 'SYSTEM:WEBHOOK')""")
                .params(dedup, "WEBHOOK_EVENT_TYPE." + type, cut(paymentKey, 200), paymentId, mask(raw), occurred).update();
        if (n == 0) return new Received(null, "DUPLICATE");
        long id = jdbc.sql("SELECT webhook_event_id FROM pg_webhook_event WHERE dedup_key = ?").param(dedup).query(Long.class).single();
        return new Received(id, process(id));
    }

    /** 정기 작업: 받음(1분 넘게 처리 안 된 것) + 재시도 시각이 된 것 */
    public int processDue() {
        List<Long> ids = jdbc.sql("""
                SELECT webhook_event_id FROM pg_webhook_event
                 WHERE (status = 'WEBHOOK_STATUS.RECEIVED' AND created_at < NOW(3) - INTERVAL 1 MINUTE)
                    OR (status = 'WEBHOOK_STATUS.RETRY_WAIT' AND next_retry_at <= NOW(3))
                 ORDER BY webhook_event_id LIMIT 200""").query(Long.class).list();
        ids.forEach(this::process);
        return ids.size();
    }

    /** 화면용 건수 (조건은 컨트롤러의 고정 글자만 넘어와요. 사용자 입력을 넣지 마세요) */
    public long count(String where) {
        return jdbc.sql("SELECT COUNT(*) FROM pg_webhook_event WHERE " + where).query(Long.class).single();
    }

    /** 1년 지난 기록 지우기 (분쟁 보존은 남김, PM-94) */
    public int purgeExpired() {
        int total = 0, n;
        do {
            n = jdbc.sql("DELETE FROM pg_webhook_event WHERE is_dispute_hold = 0 AND delete_scheduled_at < NOW(3) LIMIT 5000").update();
            total += n;
        } while (n == 5000);
        return total;
    }

    /** 1건 처리: 토스 재조회로 반영 */
    String process(long eventId) {
        Map<String, Object> e = tx.execute(s -> jdbc.sql("""
                SELECT status, payment_id, process_attempt_count FROM pg_webhook_event WHERE webhook_event_id = ? FOR UPDATE""")
                .param(eventId).query().listOfRows().stream().findFirst().orElse(null));
        if (e == null) return "NOT_FOUND";
        String st = (String) e.get("status");
        if (!"WEBHOOK_STATUS.RECEIVED".equals(st) && !"WEBHOOK_STATUS.RETRY_WAIT".equals(st)) return st.substring(st.indexOf('.') + 1);
        int attempts = ((Number) e.get("process_attempt_count")).intValue() + 1;
        if (e.get("payment_id") == null) {
            jdbc.sql("""
                    UPDATE pg_webhook_event SET status = 'WEBHOOK_STATUS.IGNORED', process_attempt_count = ?, last_error_message = '우리 결제를 찾지 못했어요',
                           updated_by = 'SYSTEM:WEBHOOK' WHERE webhook_event_id = ?""").params(attempts, eventId).update();
            return "IGNORED";
        }
        long paymentId = ((Number) e.get("payment_id")).longValue();
        try {
            reconciler.reconcile(paymentId, Actor.webhook());
            jdbc.sql("""
                    UPDATE pg_webhook_event SET status = 'WEBHOOK_STATUS.DONE', process_attempt_count = ?, processed_at = NOW(3), next_retry_at = NULL,
                           updated_by = 'SYSTEM:WEBHOOK' WHERE webhook_event_id = ?""").params(attempts, eventId).update();
            return "DONE";
        } catch (RuntimeException ex) {
            String msg = cut(ex instanceof PaymentReconciler.RetryLater ? ex.getMessage() : "처리 오류: " + ex.getMessage(), 1000);
            if (attempts >= MAX_ATTEMPTS) {
                jdbc.sql("""
                        UPDATE pg_webhook_event SET status = 'WEBHOOK_STATUS.FAILED', process_attempt_count = ?, last_error_message = ?, next_retry_at = NULL,
                               updated_by = 'SYSTEM:WEBHOOK' WHERE webhook_event_id = ?""").params(attempts, msg, eventId).update();
                reconciler.mailAdmins("[웹훅] 토스 알림 처리 실패", "토스 웹훅 " + eventId + "번을 " + MAX_ATTEMPTS + "번 처리하지 못했어요: " + msg
                        + "\n매일 대사가 이 결제를 다시 비교해요. 급하면 관리자 화면 > 결제 확인에서 확인해 주세요.");
                return "FAILED";
            }
            int wait = Math.min(60, 1 << (attempts - 1));
            jdbc.sql("""
                    UPDATE pg_webhook_event SET status = 'WEBHOOK_STATUS.RETRY_WAIT', process_attempt_count = ?, last_error_message = ?,
                           next_retry_at = NOW(3) + INTERVAL ? MINUTE, updated_by = 'SYSTEM:WEBHOOK' WHERE webhook_event_id = ?""")
                    .params(attempts, msg, wait, eventId).update();
            log.info("웹훅 {} 재시도 대기 {}분: {}", eventId, wait, msg);
            return "RETRY_WAIT";
        }
    }

    /** 받은 내용 가리기: 숫자 8자리 이상(카드·계좌·전화번호 같은 것) → *, 4000자까지 (PM-93) */
    static String mask(String raw) {
        String m = raw.replaceAll("[0-9]{8,}", "********");
        return m.length() <= 4000 ? m : m.substring(0, 4000);
    }

    /** 토스 웹훅 시각: 시간대가 없으면 한국 시간으로 읽어요. 시간대가 있으면 한국 시간으로 바꿔요 */
    static LocalDateTime parseLocal(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return java.time.OffsetDateTime.parse(s).atZoneSameInstant(PaymentService.SEOUL).toLocalDateTime();
        } catch (RuntimeException e) {
            try {
                return LocalDateTime.parse(s);
            } catch (RuntimeException e2) {
                return null;
            }
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String cut(String s, int max) {
        return s == null ? null : s.length() <= max ? s : s.substring(0, max);
    }
}
