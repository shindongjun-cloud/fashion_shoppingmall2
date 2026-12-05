package com.fashionshop.payment;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 진짜 토스페이먼츠 API 호출 (https://api.tosspayments.com).
 * - 비밀 키는 .env의 TOSS_SECRET_KEY. 절대 화면·로그에 내보내지 않아요 (Basic 인증 헤더에만)
 * - 모든 호출을 pg_api_log에 1행씩 남겨요 (응답 없음 대응·분쟁 증거, 1년 보관). 카드번호처럼 긴 숫자는 가려서 저장
 * - DB 트랜잭션 밖에서 불러야 해요: 토스 응답을 기다리는 동안 DB 잠금을 잡고 있으면 안 되니까요
 */
@Component
public class TossClient implements TossGateway {

    static final Duration TIMEOUT = Duration.ofSeconds(30);   // 토스 권장: 승인은 넉넉히 (검증 필요)

    private final String secretKey;
    private final String clientKey;
    private final String baseUrl;
    private final String merchantCode;
    private final String testCode;   // 시험용: 토스가 일부러 오류를 내게 하는 헤더 (test_ 키에서만 동작)
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public TossClient(@Value("${shop.toss.secret-key:}") String secretKey,
                      @Value("${shop.toss.client-key:}") String clientKey,
                      @Value("${shop.toss.base-url:https://api.tosspayments.com}") String baseUrl,
                      @Value("${shop.toss.merchant-code:tosspayments-test}") String merchantCode,
                      @Value("${shop.toss.test-code-confirm:}") String testCode,
                      JdbcClient jdbc, TransactionTemplate tx, JsonMapper json) {
        this.secretKey = unquote(secretKey);
        this.clientKey = unquote(clientKey);
        requireTestKeys(this.secretKey, this.clientKey);
        this.baseUrl = baseUrl;
        this.merchantCode = merchantCode;
        this.testCode = testCode;
        this.jdbc = jdbc;
        this.tx = tx;
        this.json = json;
    }

    /**
     * 출시 전에는 테스트 결제만 돼요. 실제 키(live_)나 테스트 키가 아닌 값이 들어오면 서버가 켜지지 않아요.
     * 빈 값은 통과해요(결제 화면에서 "키가 설정되지 않았어요"로 막아요).
     * 출시 때 실제 결제를 열려면 이 검사를 일부러 코드에서 바꿔야 해요(설정 한 줄로 풀리지 않게).
     */
    static void requireTestKeys(String secretKey, String clientKey) {
        for (String[] k : new String[][] {{"TOSS_SECRET_KEY", secretKey}, {"NEXT_PUBLIC_TOSS_CLIENT_KEY", clientKey}}) {
            String v = k[1];
            if (v == null || v.isEmpty() || v.startsWith("test_")) continue;
            throw new IllegalStateException(k[0] + "가 테스트 키(test_…)가 아니에요. 출시 전에는 테스트 결제만 쓸 수 있어서 서버를 켜지 않아요");
        }
    }

    /** .env에 KEY="값"처럼 따옴표로 적어도 따옴표는 빼요 (Spring은 .env 따옴표를 값의 일부로 읽어요) */
    public static String unquote(String v) {
        if (v == null) return "";
        String t = v.trim();
        if (t.length() >= 2 && (t.startsWith("\"") && t.endsWith("\"") || t.startsWith("'") && t.endsWith("'"))) t = t.substring(1, t.length() - 1).trim();
        return t;
    }

    public String merchantCode() {
        return merchantCode;
    }

    @Override
    public String clientKey() {
        return clientKey;
    }

    @Override
    public String configProblem() {
        if (secretKey.isEmpty() || clientKey.isEmpty()) return "토스 키가 설정되지 않았어요 (.env의 TOSS_SECRET_KEY, NEXT_PUBLIC_TOSS_CLIENT_KEY)";
        boolean testS = secretKey.startsWith("test_"), testC = clientKey.startsWith("test_");
        if (testS != testC) return "토스 키가 짝이 안 맞아요 (하나는 테스트 키, 하나는 실제 키)";
        if (!clientKey.matches("test_gck_.+")) return "결제 위젯용 클라이언트 키(test_gck_…)가 아니에요";
        if (!secretKey.matches("test_gsk_.+")) return "결제 위젯용 시크릿 키(test_gsk_…)가 아니에요";
        return null;
    }

    @Override
    public Result confirm(Long paymentId, String paymentKey, String pgOrderNo, long amount, String idempotencyKey) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("paymentKey", paymentKey);
        body.put("orderId", pgOrderNo);
        body.put("amount", amount);
        return call(paymentId, null, "PG_API_TYPE.CONFIRM", "POST", "/v1/payments/confirm", body, idempotencyKey, true);
    }

    @Override
    public Result query(Long paymentId, String paymentKey) {
        return call(paymentId, null, "PG_API_TYPE.QUERY", "GET", "/v1/payments/" + urlPart(paymentKey), null, null, false);
    }

    @Override
    public Result cancel(Long paymentId, int cancelSeq, String paymentKey, Long amount, String reason, String idempotencyKey) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("cancelReason", reason);
        if (amount != null) body.put("cancelAmount", amount);
        return call(paymentId, cancelSeq, "PG_API_TYPE.CANCEL", "POST", "/v1/payments/" + urlPart(paymentKey) + "/cancel", body, idempotencyKey, false);
    }

    private static String urlPart(String s) {
        return java.net.URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private Result call(Long paymentId, Integer cancelSeq, String apiType, String method, String path, Map<String, Object> body,
                        String idempotencyKey, boolean useTestCode) {
        LocalDateTime calledAt = LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        long started = System.nanoTime();
        String requestText = body == null ? null : json.writeValueAsString(body);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(TIMEOUT)
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString((secretKey + ":").getBytes(StandardCharsets.UTF_8)))
                .header("Content-Type", "application/json");
        if (idempotencyKey != null) b.header("Idempotency-Key", idempotencyKey);
        if (useTestCode && testCode != null && !testCode.isBlank() && secretKey.startsWith("test_")) b.header("TossPayments-Test-Code", testCode);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(requestText));

        Result result;
        String responseText = null;
        String traceId = null;
        try {
            HttpResponse<String> res = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            responseText = res.body();
            traceId = res.headers().firstValue("X-TossPayments-Trace-Id").orElse(null);
            JsonNode node = responseText == null || responseText.isBlank() ? null : json.readTree(responseText);
            if (res.statusCode() / 100 == 2) {
                result = new Result(Outcome.OK, res.statusCode(), node, null, null);
            } else {
                result = new Result(Outcome.FAIL, res.statusCode(), node,
                        node != null && node.has("code") ? node.get("code").asString() : "HTTP_" + res.statusCode(),
                        node != null && node.has("message") ? node.get("message").asString() : null);
            }
        } catch (HttpTimeoutException e) {
            result = new Result(Outcome.NO_RESPONSE, 0, null, null, "응답 시간 초과");
        } catch (IOException e) {
            result = new Result(Outcome.NO_RESPONSE, 0, null, null, "연결 오류");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            result = new Result(Outcome.NO_RESPONSE, 0, null, null, "중단됨");
        } catch (RuntimeException e) {   // 응답이 JSON이 아님 등
            result = new Result(Outcome.FAIL, 502, null, "BAD_RESPONSE", "결제사 응답을 읽지 못했어요");
        }
        log(paymentId, cancelSeq, apiType, method, path, idempotencyKey, traceId, requestText, result, responseText, calledAt,
                (int) ((System.nanoTime() - started) / 1_000_000));
        return result;
    }

    /** 통신 기록은 따로 저장해요 (결제 처리가 실패해도 "토스에 무엇을 보냈고 무엇을 받았나"는 남아야 해서) */
    private void log(Long paymentId, Integer cancelSeq, String apiType, String method, String path, String idempotencyKey, String traceId,
                     String requestText, Result r, String responseText, LocalDateTime calledAt, int durationMs) {
        String callResult = switch (r.outcome()) {
            case OK -> "CALL_RESULT.SUCCESS";
            case FAIL -> "CALL_RESULT.FAIL_RESPONSE";
            case NO_RESPONSE -> "CALL_RESULT.NO_RESPONSE";
        };
        try {
            tx.executeWithoutResult(s -> jdbc.sql("""
                    INSERT INTO pg_api_log (payment_id, cancel_seq, pg_merchant_code, api_type, http_method, request_path, idempotency_key,
                           pg_trace_id, request_body_masked, http_status, response_body_masked, call_result, error_code, duration_ms,
                           called_at, delete_scheduled_at, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ? + INTERVAL 1 YEAR, 'SYSTEM:TOSS', 'SYSTEM:TOSS')""")
                    .params(paymentId, cancelSeq, merchantCode, apiType, "HTTP_METHOD." + method, cut(path, 300), idempotencyKey, traceId,
                            mask(requestText), r.outcome() == Outcome.NO_RESPONSE ? null : r.httpStatus(), mask(responseText), callResult,
                            r.errorCode() == null ? null : cut(r.errorCode(), 100), durationMs, calledAt, calledAt)
                    .update());
        } catch (RuntimeException e) {
            // 기록 실패가 결제 처리를 막으면 안 돼요 (돈이 이미 움직였을 수 있음). 서버 로그로만 남겨요
            org.slf4j.LoggerFactory.getLogger(TossClient.class).error("pg_api_log 저장 실패: {}", e.getMessage());
        }
    }

    /** 13자리 이상 이어진 숫자(카드번호 등)를 가려요 (PM-82) */
    static String mask(String text) {
        if (text == null) return null;
        return text.replaceAll("[0-9]{13,}", "*************");
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
