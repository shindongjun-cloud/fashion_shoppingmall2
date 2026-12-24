package com.fashionshop;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import com.fashionshop.payment.TossGateway;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 테스트용 가짜 토스 (진짜 토스 대신 끼워져요, @Primary).
 * 진짜 토스처럼: 같은 멱등키는 같은 결과(오류 응답도 저장), 조회는 승인된 결제만 DONE.
 * 다음 승인 결과를 script에 넣어서 거절·5xx·응답 없음 같은 상황을 만들어요.
 */
@Component
@Primary
public class FakeToss implements TossGateway {

    public enum Next {
        OK,                    // 승인
        OK_TOSSPAY,            // 토스페이(카드)로 승인
        OK_WRONG_AMOUNT,       // 승인은 됐는데 응답의 승인 금액이 요청과 다름 (토스 쪽 이상 상황, 심층 방어 시험)
        REJECT,                // 카드사 거절 (400)
        SERVER_ERROR,          // 토스 5xx, 결제 안 됨
        NO_RESPONSE_APPLIED,   // 결제는 됐는데 응답이 안 옴 (가장 위험한 경우)
        NO_RESPONSE_NOT_APPLIED // 응답도 없고 결제도 안 됨
    }

    public final Deque<Next> script = new ArrayDeque<>();
    /** 다음 취소 결과: OK, REJECT(400 거절), NO_RESPONSE_APPLIED(취소는 됐는데 응답 없음), NO_RESPONSE_NOT_APPLIED */
    public final Deque<Next> cancelScript = new ArrayDeque<>();
    public final AtomicInteger confirmCalls = new AtomicInteger();
    public final AtomicInteger queryCalls = new AtomicInteger();
    public final AtomicInteger cancelCalls = new AtomicInteger();
    /** 다음 조회 몇 번을 "응답 없음"으로 (웹훅 재시도 시험) */
    public final AtomicInteger queryNoResponse = new AtomicInteger();
    final Map<String, Result> byIdempotencyKey = new HashMap<>();
    final Map<String, JsonNode> done = new HashMap<>();   // paymentKey → 승인된 결제
    final JsonMapper json = JsonMapper.builder().build();

    public synchronized void reset() {
        script.clear();
        cancelScript.clear();
        confirmCalls.set(0);
        queryCalls.set(0);
        cancelCalls.set(0);
        queryNoResponse.set(0);
    }

    /** 토스 쪽 상태를 직접 바꿔요 (예: 토스 콘솔에서 따로 취소됨 → 대사가 찾아야 함) */
    public synchronized void setStatus(String paymentKey, String status, long balance) {
        var n = (tools.jackson.databind.node.ObjectNode) done.get(paymentKey);
        n.put("status", status);
        n.put("balanceAmount", balance);
    }

    /** 취소가 되면 조회 결과(상태·잔액)도 진짜 토스처럼 바뀌어요 */
    private void applyCancel(String paymentKey, Long amount) {
        var n = (tools.jackson.databind.node.ObjectNode) done.get(paymentKey);
        if (n == null) return;
        long balance = n.hasNonNull("balanceAmount") ? n.get("balanceAmount").asLong() : n.get("totalAmount").asLong();
        long left = amount == null ? 0 : Math.max(0, balance - amount);
        n.put("balanceAmount", left);
        n.put("status", left == 0 ? "CANCELED" : "PARTIAL_CANCELED");
    }

    @Override
    public synchronized Result confirm(Long paymentId, String paymentKey, String pgOrderNo, long amount, String idempotencyKey) {
        confirmCalls.incrementAndGet();
        if (byIdempotencyKey.containsKey(idempotencyKey)) return byIdempotencyKey.get(idempotencyKey);
        if (done.containsKey(paymentKey)) {
            return save(idempotencyKey, fail(400, "ALREADY_PROCESSED_PAYMENT", "이미 처리된 결제 입니다."));
        }
        Next next = script.isEmpty() ? Next.OK : script.poll();
        return switch (next) {
            case OK, OK_TOSSPAY -> {
                JsonNode body = payment(paymentKey, pgOrderNo, amount, next == Next.OK_TOSSPAY);
                done.put(paymentKey, body);
                yield save(idempotencyKey, new Result(Outcome.OK, 200, body, null, null));
            }
            case OK_WRONG_AMOUNT -> {
                JsonNode body = payment(paymentKey, pgOrderNo, amount + 1000, false);
                done.put(paymentKey, body);
                yield save(idempotencyKey, new Result(Outcome.OK, 200, body, null, null));
            }
            case REJECT -> save(idempotencyKey, fail(400, "REJECT_CARD_COMPANY", "카드사에서 거절했어요"));
            case SERVER_ERROR -> save(idempotencyKey, fail(500, "FAILED_INTERNAL_SYSTEM_PROCESSING", "내부 오류"));
            case NO_RESPONSE_APPLIED -> {
                JsonNode body = payment(paymentKey, pgOrderNo, amount, false);
                done.put(paymentKey, body);
                byIdempotencyKey.put(idempotencyKey, new Result(Outcome.OK, 200, body, null, null));
                yield new Result(Outcome.NO_RESPONSE, 0, null, null, "응답 시간 초과");
            }
            case NO_RESPONSE_NOT_APPLIED -> new Result(Outcome.NO_RESPONSE, 0, null, null, "응답 시간 초과");
        };
    }

    @Override
    public synchronized Result query(Long paymentId, String paymentKey) {
        queryCalls.incrementAndGet();
        if (queryNoResponse.get() > 0) {
            queryNoResponse.decrementAndGet();
            return new Result(Outcome.NO_RESPONSE, 0, null, null, "응답 시간 초과");
        }
        if (done.containsKey(paymentKey)) return new Result(Outcome.OK, 200, done.get(paymentKey), null, null);
        // 인증은 끝났지만 승인 전인 결제는 토스가 IN_PROGRESS로 답해요
        return new Result(Outcome.OK, 200, json.readTree("{\"status\":\"IN_PROGRESS\",\"paymentKey\":\"" + paymentKey + "\"}"), null, null);
    }

    @Override
    public synchronized Result cancel(Long paymentId, int cancelSeq, String paymentKey, Long amount, String reason, String idempotencyKey) {
        cancelCalls.incrementAndGet();
        if (byIdempotencyKey.containsKey(idempotencyKey)) return byIdempotencyKey.get(idempotencyKey);
        JsonNode body = json.readTree("{\"status\":\"CANCELED\",\"balanceAmount\":0,\"cancels\":[{\"transactionKey\":\"tx-" + idempotencyKey + "\"}]}");
        Next next = cancelScript.isEmpty() ? Next.OK : cancelScript.poll();
        return switch (next) {
            case REJECT -> save(idempotencyKey, fail(400, "NOT_CANCELABLE_PAYMENT", "취소할 수 없는 결제예요"));
            case NO_RESPONSE_APPLIED -> {
                applyCancel(paymentKey, amount);
                byIdempotencyKey.put(idempotencyKey, new Result(Outcome.OK, 200, body, null, null));
                yield new Result(Outcome.NO_RESPONSE, 0, null, null, "응답 시간 초과");
            }
            case NO_RESPONSE_NOT_APPLIED -> new Result(Outcome.NO_RESPONSE, 0, null, null, "응답 시간 초과");
            default -> {
                applyCancel(paymentKey, amount);
                yield save(idempotencyKey, new Result(Outcome.OK, 200, body, null, null));
            }
        };
    }

    @Override
    public String clientKey() {
        return "test_gck_fake";
    }

    @Override
    public String configProblem() {
        return null;
    }

    private Result save(String key, Result r) {
        byIdempotencyKey.put(key, r);
        return r;
    }

    private Result fail(int status, String code, String message) {
        return new Result(Outcome.FAIL, status, json.readTree("{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}"), code, message);
    }

    private JsonNode payment(String paymentKey, String orderId, long amount, boolean tossPay) {
        String card = "{\"issuerCode\":\"41\",\"number\":\"12345678****123*\",\"cardType\":\"신용\",\"approveNo\":\"00000000\"}";
        return json.readTree("""
                {"paymentKey":"%s","orderId":"%s","status":"DONE","totalAmount":%d,"method":"%s","approvedAt":"2026-12-04T10:00:00+09:00",
                 "isPartialCancelable":true,"receipt":{"url":"https://example.com/receipt"},"card":%s%s}"""
                .formatted(paymentKey, orderId, amount, tossPay ? "간편결제" : "카드", card,
                        tossPay ? ",\"easyPay\":{\"provider\":\"토스페이\",\"amount\":0,\"discountAmount\":0}" : ""));
    }
}
