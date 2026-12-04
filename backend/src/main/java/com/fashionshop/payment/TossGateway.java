package com.fashionshop.payment;

import tools.jackson.databind.JsonNode;

/**
 * 토스페이먼츠와 주고받는 창구. 진짜는 {@link TossClient}, 테스트는 가짜로 바꿔 끼워요.
 *
 * 결과는 3가지예요 (결제에서 가장 중요한 구분):
 * - OK: 토스가 2xx로 답함 → body가 토스 결제 객체
 * - FAIL: 토스가 오류로 답함(4xx·5xx) → errorCode·message. 5xx면 "토스 쪽 문제"라 결과를 다시 조회해요
 * - NO_RESPONSE: 시간 초과·연결 끊김 → **실패가 아니라 "모름"**. 돈이 빠졌을 수 있어서 반드시 조회로 확인해요
 */
public interface TossGateway {

    enum Outcome { OK, FAIL, NO_RESPONSE }

    record Result(Outcome outcome, int httpStatus, JsonNode body, String errorCode, String errorMessage) {
        boolean ok() {
            return outcome == Outcome.OK;
        }

        boolean serverError() {
            return outcome == Outcome.FAIL && httpStatus >= 500;
        }
    }

    /** 결제 승인 (POST /v1/payments/confirm). 같은 멱등키로 다시 보내면 토스가 같은 결과를 돌려줘요 */
    Result confirm(Long paymentId, String paymentKey, String pgOrderNo, long amount, String idempotencyKey);

    /** 결제 조회 (GET /v1/payments/{paymentKey}) */
    Result query(Long paymentId, String paymentKey);

    /** 결제 취소 (POST /v1/payments/{paymentKey}/cancel). amount가 null이면 전액 */
    Result cancel(Long paymentId, int cancelSeq, String paymentKey, Long amount, String reason, String idempotencyKey);

    /** 화면(결제 위젯)에 줄 공개 키. 비밀 키와 짝이 맞는지 확인할 때도 써요 */
    String clientKey();

    /** 키가 비었거나 짝이 안 맞으면 이유, 괜찮으면 null */
    String configProblem();
}
