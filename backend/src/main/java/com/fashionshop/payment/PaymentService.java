package com.fashionshop.payment;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.order.OrderService;

import tools.jackson.databind.JsonNode;

/**
 * 결제 (docs/design/reduced/04-payment.md). 토스페이먼츠 결제 위젯 + 카드·토스페이만
 *
 * 흐름: 결제 시작(결제 1행 = 결제창 1번) → 토스 결제창 → 성공 주소로 돌아옴 → 승인 요청 → 결제 완료 + 주문 결제 완료
 *
 * 꼭 지키는 원칙
 * 1) 토스 호출은 DB 트랜잭션 밖에서 해요 (응답을 기다리는 동안 잠금을 잡지 않으려고)
 * 2) 응답이 없으면(시간 초과·연결 끊김) "실패"가 아니라 "확인 필요(UNKNOWN)". 돈이 빠졌을 수 있어서 토스에 조회해 확인해요.
 *    10분 안이면 같은 멱등키로 다시 승인을 보내요(토스가 한 번만 처리)
 * 3) 5xx 응답이면 먼저 조회하고, 결제가 안 됐을 때만 새 키(-r1~-r3)로 다시 보내요 (토스는 오류 응답도 같은 키로 저장해 두기 때문)
 * 4) 돈이 빠졌는데(토스 완료) 주문을 결제 완료로 못 바꾸면, 결제를 취소해서 돌려줘요(보상 취소)
 * 5) 결제 금액은 앱이 화면 값을 믿지 않아요. 토스로 보내는 금액 = 주문의 최종 결제 금액(T7이 결제 시작 때 확인)
 */
@Service
public class PaymentService {

    static final Logger log = LoggerFactory.getLogger(PaymentService.class);
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    public static final int UNKNOWN_RECONFIRM_MINUTES = 10;
    static final int MAX_RETRY = 3;

    public enum Result { PAID, PROCESSING, FAILED }

    /**
     * 누가 결제 상태를 바꿨나: 결제 상태 이력의 처리자 구분(type) + 수정자(by).
     * 고객·관리자면 수정자에 ID가 꼭 있어야 해요 (이력 CHECK PM-63: 처리자 구분이 고객이면 처리자ID 필수)
     */
    public record Actor(String type, String by) {
        public static Actor customer(long memberId) {
            return new Actor("CUSTOMER", "CUSTOMER:" + memberId);
        }

        public static Actor admin(long adminId) {
            return new Actor("ADMIN", "ADMIN:" + adminId);
        }

        public static Actor job() {
            return new Actor("JOB", "SYSTEM:JOB");
        }

        /** 토스 웹훅을 받고 토스에 다시 물어 반영 */
        public static Actor webhook() {
            return new Actor("WEBHOOK", "SYSTEM:WEBHOOK");
        }

        /** 매일 대사 작업 */
        public static Actor reconcile() {
            return new Actor("RECONCILE", "SYSTEM:RECONCILE");
        }

        /** 이 처리자가 상태를 바꿀 때 이력 사유: 대사 = 대사로 정정, 웹훅 = 결제사 조회로 확인 (null이면 원래 사유) */
        String reasonOverride() {
            return switch (type) {
                case "RECONCILE" -> "RECONCILE_FIX";
                case "WEBHOOK" -> "PG_QUERY";
                default -> null;
            };
        }
    }

    /** 결제창에 넘길 값 */
    public record Started(String pgOrderNo, String orderName, long amount, String customerKey) {
    }

    /** 승인·조회 결과 (화면은 이것만 보고 다음 화면을 골라요) */
    public record Outcome(Result result, String orderNo, String message) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final DbSession session;
    private final TossGateway toss;
    private final com.fashionshop.benefit.BenefitService benefits;
    private final String merchantCode;
    private final SecureRandom random = new SecureRandom();

    private final com.fashionshop.order.OrderNotifier notifier;

    public PaymentService(JdbcClient jdbc, TransactionTemplate tx, DbSession session, TossGateway toss, com.fashionshop.benefit.BenefitService benefits,
                          com.fashionshop.order.OrderNotifier notifier,
                          @org.springframework.beans.factory.annotation.Value("${shop.toss.merchant-code:tosspayments-test}") String merchantCode) {
        this.notifier = notifier;
        this.jdbc = jdbc;
        this.tx = tx;
        this.session = session;
        this.toss = toss;
        this.benefits = benefits;
        this.merchantCode = merchantCode;
    }

    public String clientKey() {
        return toss.clientKey();
    }

    public String configProblem() {
        return toss.configProblem();
    }

    // ================================================================ 1. 결제 시작

    /**
     * 결제창을 열기 직전에 불러요. 결제 1행(진행 중)을 만들고, 주문 결제 만료를 늘려요(상한 생성 + 60분, 재고 예약도 따라감).
     * methodCode: 위젯이 알려 준 결제 수단 (CARD·카드사 코드 → 카드, TOSSPAY → 토스페이). 그 밖의 수단은 받지 않아요
     */
    public Started start(long memberId, String orderNo, String methodCode, boolean termsAgreed, String ipMasked, String ipHash) {
        String problem = toss.configProblem();
        if (problem != null) throw new BusinessRuleException(problem);
        if (!termsAgreed) throw new BusinessRuleException("결제 서비스 약관에 동의해 주세요");
        String method = methodType(methodCode);
        return tx.execute(s -> {
            var o = jdbc.sql("""
                    SELECT o.order_id, o.status, o.payment_expires_at > NOW(3) AS alive, o.final_payment_amount, m.pg_customer_key
                      FROM orders o LEFT JOIN member m ON m.member_id = o.customer_id   -- 비회원은 고객 키 없음(토스 "익명")
                     WHERE o.order_no = ? AND o.customer_id = ? FOR UPDATE""")
                    .params(orderNo, memberId).query().listOfRows().stream().findFirst()
                    .orElseThrow(() -> new BusinessRuleException("주문을 찾을 수 없어요"));
            long orderId = ((Number) o.get("order_id")).longValue();
            if (!"ORDER_STATUS.PENDING".equals(o.get("status"))) throw new BusinessRuleException("결제 대기 중인 주문이 아니에요");
            if (((Number) o.get("alive")).intValue() == 0) throw new BusinessRuleException("결제 시간이 지났어요. 장바구니에서 다시 주문해 주세요");

            // 이미 열어 둔 결제창(진행 중, 아직 승인 요청 전)은 "새 시도로 대체". 승인 요청을 보낸 것(결제 키 있음)·확인 필요는 기다려요
            var live = jdbc.sql("SELECT payment_id, status, pg_payment_key FROM payment WHERE live_order_id = ?").param(orderId).query().listOfRows().stream().findFirst();
            if (live.isPresent()) {
                if ("PAYMENT_STATUS.IN_PROGRESS".equals(live.get().get("status")) && live.get().get("pg_payment_key") == null) {
                    setPaymentStatus(((Number) live.get().get("payment_id")).longValue(), "PAYMENT_STATUS.ABORTED", "SUPERSEDED", "새 결제창을 열어서 대체",
                            Actor.customer(memberId), null);
                } else {
                    throw new BusinessRuleException("앞선 결제를 확인하는 중이에요. 잠시 뒤에 주문 내역에서 확인해 주세요");
                }
            }

            String by = "CUSTOMER:" + memberId;
            jdbc.sql("""
                    UPDATE orders SET payment_expires_at = LEAST(created_at + INTERVAL %d MINUTE, NOW(3) + INTERVAL %d MINUTE), updated_by = ?
                     WHERE order_id = ? AND LEAST(created_at + INTERVAL %d MINUTE, NOW(3) + INTERVAL %d MINUTE) > payment_expires_at"""
                    .formatted(OrderService.PAYMENT_MAX_MINUTES, OrderService.PAYMENT_MINUTES, OrderService.PAYMENT_MAX_MINUTES, OrderService.PAYMENT_MINUTES))
                    .params(by, orderId).update();

            long amount = ((Number) o.get("final_payment_amount")).longValue();
            String orderName = jdbc.sql("""
                    SELECT CONCAT((SELECT product_name FROM order_item WHERE order_id = ? ORDER BY order_item_seq LIMIT 1),
                                  IF(COUNT(DISTINCT sku_id) > 1, CONCAT(' 외 ', COUNT(DISTINCT sku_id) - 1, '건'), ''))
                      FROM order_item WHERE order_id = ?""").params(orderId, orderId).query(String.class).single();
            if (orderName.length() > 100) orderName = orderName.substring(0, 97) + "...";
            String pgOrderNo = "P" + orderNo.replace("-", "") + "-" + randomToken(6);
            session.set(DbSession.PAYMENT_REASON_TYPE, "OPENED");
            session.set(DbSession.PAYMENT_ACTOR_TYPE, "CUSTOMER");
            jdbc.sql("""
                    INSERT INTO payment (order_id, pg_order_no, pg_order_name, confirm_idempotency_key, pg_merchant_code, method_type,
                           payment_terms_agreed_at, request_ip_hash, request_ip_masked, request_amount, cancelable_amount, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, NOW(3), ?, ?, ?, ?, ?, ?)""")
                    .params(orderId, pgOrderNo, orderName, "confirm-" + pgOrderNo, merchantCode, method, ipHash, ipMasked, amount, amount, by, by)
                    .update();
            return new Started(pgOrderNo, orderName, amount, (String) o.get("pg_customer_key"));
        });
    }

    static String methodType(String code) {
        if (code == null) throw new BusinessRuleException("결제 수단을 골라 주세요");
        return switch (code) {
            case "TOSSPAY", "토스페이" -> "PAYMENT_METHOD_TYPE.EASY_PAY";
            case "CARD", "카드", "신용·체크카드", "SHINHAN", "HYUNDAI", "SAMSUNG", "WOORI", "KOOKMIN", "LOTTE", "NONGHYEOP", "HANA", "BC",
                 "IBK_BC", "CITI", "SUHYEOP", "KAKAOBANK", "KBANK", "TOSSBANK", "JEONBUKBANK", "GWANGJUBANK", "JEJUBANK", "POST",
                 "SAEMAUL", "SHINHYEOP", "SAVINGBANK", "KDBBANK" -> "PAYMENT_METHOD_TYPE.CARD";
            default -> throw new BusinessRuleException("이 쇼핑몰은 카드·토스페이로만 결제할 수 있어요. 결제 수단을 다시 골라 주세요");
        };
    }

    // ================================================================ 2. 승인 (성공 주소로 돌아왔을 때)

    /** 앞 승인 요청이 토스에 보내는 중이라고 보는 시간 (토스 승인 응답 제한 시간보다 넉넉하게) */
    static final int CONFIRM_IN_FLIGHT_SECONDS = 60;

    public Outcome confirm(long memberId, String paymentKey, String pgOrderNo, long amount) {
        if (paymentKey == null || paymentKey.isBlank() || paymentKey.length() > 200) throw new BusinessRuleException("결제 정보가 올바르지 않아요");
        // A) 확인하고 결제 키를 남겨요 (DB)
        var p = tx.execute(s -> {
            var row = paymentOf(memberId, pgOrderNo, true);
            String status = (String) row.get("status");
            long paymentId = ((Number) row.get("payment_id")).longValue();
            if (status.equals("PAYMENT_STATUS.DONE")) return Map.<String, Object>of("done", true, "payment_id", paymentId);
            if (!status.equals("PAYMENT_STATUS.IN_PROGRESS") && !status.equals("PAYMENT_STATUS.UNKNOWN")) {
                return Map.<String, Object>of("closed", true, "payment_id", paymentId);
            }
            String savedKey = (String) row.get("pg_payment_key");
            if (savedKey != null && !savedKey.equals(paymentKey)) throw new BusinessRuleException("결제 정보가 올바르지 않아요");
            if (((Number) row.get("request_amount")).longValue() != amount) {
                // 주소창 금액이 바뀜 = 위조 의심. 토스에 승인을 보내지 않아요 (돈이 빠지지 않음)
                failPayment(paymentId, "AMOUNT_MISMATCH", "결제 요청 금액과 승인 금액이 달라요", "FAIL_GUIDE_TYPE.RETRY", Actor.customer(memberId));
                return Map.<String, Object>of("closed", true, "payment_id", paymentId);
            }
            // 같은 결제의 승인 요청이 동시에 여러 번 와도 토스에는 한 번만 보내요 (2026-12-24 보안 점검 3차 권고).
            // 이 결제 행은 위에서 잠겨 있어서 요청들이 한 줄로 서요. 앞 요청이 "토스에 보내는 중"이라고 표시했으면(60초 안)
            // 뒤 요청은 토스를 부르지 않고 "확인 중"으로 답해요(화면이 결과를 기다려요). 60초가 지나면(서버가 중간에 멈춘 경우)
            // 같은 멱등키로 다시 보낼 수 있어요(토스가 한 번만 처리)
            boolean inFlight = savedKey != null && jdbc.sql(
                    "SELECT last_pg_checked_at > NOW(3) - INTERVAL ? SECOND FROM payment WHERE payment_id = ?")
                    .params(CONFIRM_IN_FLIGHT_SECONDS, paymentId).query(Boolean.class).optional().orElse(false);
            if (inFlight) return Map.<String, Object>of("inflight", true, "payment_id", paymentId);
            jdbc.sql("UPDATE payment SET pg_payment_key = ?, last_pg_checked_at = NOW(3), updated_by = ? WHERE payment_id = ?")
                    .params(paymentKey, "CUSTOMER:" + memberId, paymentId).update();
            return Map.<String, Object>of("payment_id", paymentId, "key", row.get("confirm_idempotency_key"));
        });
        long paymentId = (long) p.get("payment_id");
        if (p.containsKey("done") || p.containsKey("closed") || p.containsKey("inflight")) return outcomeOf(paymentId);

        // B) 토스에 승인 요청 (트랜잭션 밖)
        TossGateway.Result r = toss.confirm(paymentId, paymentKey, pgOrderNo, amount, (String) p.get("key"));
        return handleConfirm(paymentId, paymentKey, pgOrderNo, amount, r, Actor.customer(memberId));
    }

    /** 승인 응답 처리. 5xx면 조회 → 안 됐으면 새 키로 다시(최대 3번) */
    private Outcome handleConfirm(long paymentId, String paymentKey, String pgOrderNo, long amount, TossGateway.Result r, Actor actor) {
        for (int round = 0; ; round++) {
            if (r.ok()) {
                return applyTossPayment(paymentId, r.body(), actor);
            }
            if (r.outcome() == TossGateway.Outcome.NO_RESPONSE) {
                markUnknown(paymentId, actor);
                return outcomeOf(paymentId);
            }
            if ("ALREADY_PROCESSED_PAYMENT".equals(r.errorCode()) || r.serverError()) {
                TossGateway.Result q = toss.query(paymentId, paymentKey);
                touchChecked(paymentId);
                if (q.ok() && "DONE".equals(text(q.body(), "status"))) return applyTossPayment(paymentId, q.body(), actor);
                if (r.serverError() && round < MAX_RETRY && (q.ok() || q.outcome() == TossGateway.Outcome.FAIL)) {
                    String newKey = tx.execute(s -> {
                        int count = jdbc.sql("SELECT confirm_retry_count FROM payment WHERE payment_id = ? FOR UPDATE").param(paymentId).query(Integer.class).single();
                        if (count >= MAX_RETRY) return null;
                        String key = "confirm-" + pgOrderNo + "-r" + (count + 1);
                        jdbc.sql("UPDATE payment SET confirm_idempotency_key = ?, confirm_retry_count = ?, updated_by = 'SYSTEM:PAYMENT' WHERE payment_id = ?")
                                .params(key, count + 1, paymentId).update();
                        return key;
                    });
                    if (newKey != null) {
                        r = toss.confirm(paymentId, paymentKey, pgOrderNo, amount, newKey);
                        continue;
                    }
                }
                if (q.outcome() == TossGateway.Outcome.NO_RESPONSE) {
                    markUnknown(paymentId, actor);
                    return outcomeOf(paymentId);
                }
            }
            String code = r.errorCode() == null ? "UNKNOWN_ERROR" : r.errorCode();
            String message = r.errorMessage();
            String guide = r.serverError() ? "FAIL_GUIDE_TYPE.OTHER_METHOD" : PaymentMessages.guideFor(code);
            tx.executeWithoutResult(s -> failPayment(paymentId, code, message, guide, actor));
            return outcomeOf(paymentId);
        }
    }

    /**
     * 토스 결제 객체를 우리 행에 반영: 완료면 결제 완료 + 수단 상세 + 주문 결제 완료(T2 관문) + 출고 기한 + 장바구니에서 빼기(O-181).
     * 주문 쪽이 실패하면 돈 사실(결제 완료)만 먼저 저장하고 보상 취소해요
     */
    Outcome applyTossPayment(long paymentId, JsonNode body, Actor actor) {
        String pgStatus = text(body, "status");
        if (!"DONE".equals(pgStatus)) {
            if (pgStatus != null && List.of("ABORTED", "EXPIRED", "CANCELED", "PARTIAL_CANCELED").contains(pgStatus)) {
                tx.executeWithoutResult(s -> failPayment(paymentId, "PG_" + pgStatus, "결제사 상태: " + pgStatus, "FAIL_GUIDE_TYPE.RETRY", actor));
            } else {
                markUnknown(paymentId, actor);
            }
            return outcomeOf(paymentId);
        }
        // 토스가 승인한 금액·주문번호가 우리 결제와 같은지 한 번 더 봐요 (2026-12-24 보안 점검 2차 권고, 심층 방어).
        // 다르면 돈 사실만 남기고 바로 전액 취소해요(주문은 완료하지 않아요)
        var mine = jdbc.sql("SELECT request_amount, pg_order_no FROM payment WHERE payment_id = ?").param(paymentId).query().singleRow();
        long expected = ((Number) mine.get("request_amount")).longValue();
        boolean amountOk = body.hasNonNull("totalAmount") && body.get("totalAmount").asLong() == expected;
        boolean orderOk = !body.hasNonNull("orderId") || mine.get("pg_order_no").equals(text(body, "orderId"));
        if (!amountOk || !orderOk) {
            log.error("토스 승인 내용이 우리 결제와 달라요 → 보상 취소 (payment {}, 금액 일치 {}, 주문번호 일치 {})", paymentId, amountOk, orderOk);
            tx.executeWithoutResult(s -> markDone(paymentId, body, actor));
            compensate(paymentId, "결제사 승인 금액·주문번호가 주문과 달라 자동 취소");
            return outcomeOf(paymentId);
        }
        try {
            tx.executeWithoutResult(s -> {
                markDone(paymentId, body, actor);
                completeOrder(paymentId);
            });
        } catch (RuntimeException e) {
            log.error("결제는 됐는데 주문 완료 처리 실패 → 보상 취소 (payment {}): {}", paymentId, e.getMessage());
            tx.executeWithoutResult(s -> markDone(paymentId, body, actor));
            compensate(paymentId, "주문 처리 실패로 자동 취소");
        }
        return outcomeOf(paymentId);
    }

    private void markDone(long paymentId, JsonNode body, Actor actor) {
        String status = jdbc.sql("SELECT status FROM payment WHERE payment_id = ? FOR UPDATE").param(paymentId).query(String.class).single();
        if (status.equals("PAYMENT_STATUS.DONE")) return;
        LocalDateTime approvedAt = parseTime(text(body, "approvedAt"));
        String receipt = body.hasNonNull("receipt") ? text(body.get("receipt"), "url") : null;
        session.set(DbSession.PAYMENT_REASON_TYPE, actor.reasonOverride() != null ? actor.reasonOverride()
                : status.equals("PAYMENT_STATUS.UNKNOWN") ? "PG_QUERY" : "APPROVED");
        session.set(DbSession.PAYMENT_ACTOR_TYPE, actor.type());
        if (actor.reasonOverride() != null) session.set(DbSession.PAYMENT_REASON, "토스 조회 결과 반영(" + ("RECONCILE".equals(actor.type()) ? "매일 대사" : "웹훅") + ")");
        // 관리자가 바꾼 결제 상태는 이력 사유가 필수예요 (PM-62)
        if ("ADMIN".equals(actor.type())) session.set(DbSession.PAYMENT_REASON, "관리자 결제 확인: 토스 조회 결과 반영");
        jdbc.sql("""
                UPDATE payment SET status = 'PAYMENT_STATUS.DONE', pg_status = 'DONE', approved_at = ?, receipt_url = ?,
                       is_partial_cancelable = ?, last_pg_checked_at = NOW(3), updated_by = ?
                 WHERE payment_id = ?""")
                .params(approvedAt == null ? LocalDateTime.now(SEOUL) : approvedAt, receipt,
                        !body.hasNonNull("isPartialCancelable") || body.get("isPartialCancelable").asBoolean(), actor.by(), paymentId)
                .update();
        insertMethodDetail(paymentId, body);
    }

    /** 결제 수단 상세 (승인이 나야 생겨요). 토스 응답의 card·easyPay를 우리 코드로 바꿔요 */
    private void insertMethodDetail(long paymentId, JsonNode body) {
        String method = jdbc.sql("SELECT method_type FROM payment WHERE payment_id = ?").param(paymentId).query(String.class).single();
        JsonNode card = body.hasNonNull("card") ? body.get("card") : null;
        JsonNode easy = body.hasNonNull("easyPay") ? body.get("easyPay") : null;
        boolean easyPay = method.equals("PAYMENT_METHOD_TYPE.EASY_PAY");
        String easyMethod = null;
        long easyDiscount = 0, easyBalance = 0;
        if (easyPay) {
            easyDiscount = easy != null && easy.hasNonNull("discountAmount") ? easy.get("discountAmount").asLong() : 0;
            easyBalance = easy != null && easy.hasNonNull("amount") ? easy.get("amount").asLong() : 0;
            // 토스페이로 카드를 썼으면 card가 같이 와요. 아니면 충전금(잔액) 또는 계좌 (⚠️ 검증 필요: 토스 응답 모양)
            easyMethod = card != null ? "EASY_PAY_METHOD_TYPE.CARD" : easyBalance > 0 ? "EASY_PAY_METHOD_TYPE.BALANCE" : "EASY_PAY_METHOD_TYPE.ACCOUNT";
        }
        boolean cardFields = !easyPay || "EASY_PAY_METHOD_TYPE.CARD".equals(easyMethod);
        if (cardFields && card == null) {
            log.warn("카드 결제인데 토스 응답에 card가 없어요 (payment {})", paymentId);
        }
        String issuer = cardFields ? cardIssuer(card == null ? null : text(card, "issuerCode")) : null;
        String number = cardFields ? (card == null || text(card, "number") == null ? "****" : text(card, "number").replaceAll("[^0-9*-]", "*")) : null;
        String cardType = cardFields ? cardType(card == null ? null : text(card, "cardType")) : null;
        String approveNo = cardFields ? (card == null || text(card, "approveNo") == null ? "0" : text(card, "approveNo").replaceAll("[^0-9]", "")) : null;
        if (approveNo != null && approveNo.isEmpty()) approveNo = "0";
        jdbc.sql("""
                INSERT IGNORE INTO payment_method_detail (payment_id, method_type, card_issuer_code, card_no_masked, card_type, card_approval_no,
                       easy_pay_provider_type, easy_pay_method_type, easy_pay_discount_amount, easy_pay_balance_amount, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'SYSTEM:PAYMENT', 'SYSTEM:PAYMENT')""")
                .params(paymentId, method, issuer, number, cardType, approveNo, easyPay ? "EASY_PAY_PROVIDER_TYPE.TOSSPAY" : null,
                        easyMethod, easyDiscount, easyBalance)
                .update();
    }

    /** 토스 카드사 코드(2자리) → 우리 공통 코드. 모르는 카드사는 "기타" (⚠️ 검증 필요: 토스 기관 코드표) */
    static String cardIssuer(String tossCode) {
        if (tossCode == null) return "CARD_ISSUER.ETC";
        return switch (tossCode) {
            case "31", "3K" -> "CARD_ISSUER.BC";
            case "21" -> "CARD_ISSUER.HANA";
            case "61" -> "CARD_ISSUER.HYUNDAI";
            case "11" -> "CARD_ISSUER.KB";
            case "71" -> "CARD_ISSUER.LOTTE";
            case "91" -> "CARD_ISSUER.NH";
            case "51" -> "CARD_ISSUER.SAMSUNG";
            case "41" -> "CARD_ISSUER.SHINHAN";
            case "33", "W1" -> "CARD_ISSUER.WOORI";
            default -> "CARD_ISSUER.ETC";
        };
    }

    static String cardType(String t) {
        if (t == null) return "CARD_TYPE.UNKNOWN";
        return switch (t) {
            case "신용" -> "CARD_TYPE.CREDIT";
            case "체크" -> "CARD_TYPE.CHECK";
            case "기프트" -> "CARD_TYPE.GIFT";
            default -> "CARD_TYPE.UNKNOWN";
        };
    }

    /** 주문 결제 완료 (T2가 금액·배송지·정가 근거·완료된 결제를 확인) + 출고 기한 + 장바구니 정리 */
    private void completeOrder(long paymentId) {
        var o = jdbc.sql("""
                SELECT o.order_id, o.customer_id, o.status FROM payment p JOIN orders o ON o.order_id = p.order_id
                 WHERE p.payment_id = ? FOR UPDATE""").param(paymentId).query().singleRow();
        long orderId = ((Number) o.get("order_id")).longValue();
        long customerId = ((Number) o.get("customer_id")).longValue();
        if ("ORDER_STATUS.PAID".equals(o.get("status"))) return;
        String by = "CUSTOMER:" + customerId;
        if (benefits.pointsReleased(orderId)) throw new IllegalStateException("결제 만료 때 돌려준 적립금을 쓴 주문이라 완료할 수 없어요");
        session.set(DbSession.ORDER_REASON_TYPE, "PAYMENT_APPROVED");
        int n = jdbc.sql("UPDATE orders SET status = 'ORDER_STATUS.PAID', paid_at = NOW(3), updated_by = ? WHERE order_id = ? AND status IN ('ORDER_STATUS.PENDING', 'ORDER_STATUS.EXPIRED')")
                .params(by, orderId).update();
        if (n != 1) throw new IllegalStateException("결제 대기·만료 주문만 결제 완료로 바꿀 수 있어요 (지금 " + o.get("status") + ")");
        // 출고 기한 = 결제일의 법정 영업일 순번 + 3 (전자상거래법 15조①, ⚠️ 검증 필요: 달력은 "예정" 상태)
        jdbc.sql("""
                UPDATE order_item SET ship_due_date = (
                         SELECT MIN(c2.calendar_date) FROM business_calendar c2
                          WHERE c2.is_legal_business_day = 1
                            AND c2.legal_business_day_seq = (SELECT c1.legal_business_day_seq FROM business_calendar c1 WHERE c1.calendar_date = CURDATE()) + 3),
                       updated_by = ?
                 WHERE order_id = ?""").params(by, orderId).update();
        // 구매 적립 예정 (구매 확정 때 T3이 확정)
        benefits.createPurchaseEarnings(orderId, by);
        // O-181: 결제한 SKU는 회원 장바구니에서 빼요
        jdbc.sql("DELETE FROM cart_item WHERE member_id = ? AND sku_id IN (SELECT sku_id FROM order_item WHERE order_id = ?)")
                .params(customerId, orderId).update();
        // 주문 완료 메일(비회원은 주문번호·조회 방법 포함): 거래 안에서는 대기로만, 보내기는 거래가 끝난 뒤
        notifier.paid(orderId, by);
    }

    /** 대기 중인 주문 알림 보내기 (결제 승인 거래가 끝난 뒤 컨트롤러가 불러요) */
    public void dispatchNotices(String by) {
        try {
            notifier.dispatchPending(by);
        } catch (RuntimeException e) {
            log.warn("주문 알림 발송 실패(1분 정기 작업이 다시 보내요): {}", e.getMessage());
        }
    }

    /** 보상 취소: 돈은 빠졌는데 주문을 완료하지 못했을 때 전액 돌려줘요. 실패하면 관리자 확인용으로 남겨요 */
    private void compensate(long paymentId, String reason) {
        var c = tx.execute(s -> {
            String key = "cancel-" + paymentId + "-comp";
            // 금액을 먼저 읽고 넣어요. INSERT … SELECT FROM payment로 한 번에 하면 payment_cancel 트리거가 payment를 고쳐서
            // MySQL 1442 오류가 나요(2026-12-24 보안 점검 2차 테스트에서 발견한 기존 버그)
            long amount = jdbc.sql("SELECT cancelable_amount FROM payment WHERE payment_id = ? FOR UPDATE").param(paymentId).query(Long.class).single();
            jdbc.sql("""
                    INSERT INTO payment_cancel (payment_id, cancel_seq, cancel_idempotency_key, refund_method_type, cancel_amount, cancel_reason_type,
                           cancel_reason, requested_by_type, created_by, updated_by)
                    VALUES (?, 0, ?, 'REFUND_METHOD_TYPE.PG_CANCEL', ?, 'CANCEL_REASON_TYPE.COMPENSATION', ?,
                           'PAYMENT_ACTOR_TYPE.SYSTEM', 'SYSTEM:PAYMENT', 'SYSTEM:PAYMENT')""").params(paymentId, key, amount, reason).update();
            return jdbc.sql("SELECT p.pg_payment_key, c.cancel_seq, c.cancel_amount FROM payment_cancel c JOIN payment p USING (payment_id) WHERE c.cancel_idempotency_key = ?")
                    .param(key).query((rs, i) -> new Object[] { rs.getString(1), rs.getInt(2), rs.getLong(3), key }).single();
        });
        TossGateway.Result r = toss.cancel(paymentId, (int) c[1], (String) c[0], null, reason, (String) c[3]);
        tx.executeWithoutResult(s -> {
            if (r.ok()) {
                JsonNode cancels = r.body().get("cancels");
                String txKey = cancels != null && cancels.size() > 0 ? text(cancels.get(cancels.size() - 1), "transactionKey") : null;
                jdbc.sql("""
                        UPDATE payment_cancel SET status = 'CANCEL_STATUS.DONE', canceled_at = NOW(3), pg_cancel_key = ?, pg_balance_after_amount = ?,
                               updated_by = 'SYSTEM:PAYMENT' WHERE payment_id = ? AND cancel_seq = ?""")
                        .params(txKey == null ? "comp-" + paymentId : txKey,
                                r.body().hasNonNull("balanceAmount") ? r.body().get("balanceAmount").asLong() : 0L, paymentId, c[1]).update();
                long orderId = jdbc.sql("SELECT order_id FROM payment WHERE payment_id = ?").param(paymentId).query(Long.class).single();
                session.set(DbSession.ORDER_REASON_TYPE, "PAYMENT_FAILED");
                session.set(DbSession.ORDER_REASON, reason);
                int closed = jdbc.sql("UPDATE orders SET status = 'ORDER_STATUS.CANCELED', updated_by = 'SYSTEM:PAYMENT' WHERE order_id = ? AND status = 'ORDER_STATUS.PENDING'")
                        .param(orderId).update();
                if (closed == 1) benefits.releaseUnpaid(orderId, "SYSTEM:PAYMENT");
            } else {
                log.error("보상 취소 실패 (payment {}): {} {} → 관리자 확인 필요", paymentId, r.errorCode(), r.errorMessage());
                jdbc.sql("""
                        UPDATE payment_cancel SET status = ?, fail_code = ?, fail_message = ?, updated_by = 'SYSTEM:PAYMENT'
                         WHERE payment_id = ? AND cancel_seq = ?""")
                        .params(r.outcome() == TossGateway.Outcome.NO_RESPONSE ? "CANCEL_STATUS.UNKNOWN" : "CANCEL_STATUS.FAILED",
                                r.errorCode() == null ? "NO_RESPONSE" : r.errorCode(), r.errorMessage(), paymentId, c[1]).update();
            }
        });
    }

    // ================================================================ 3. 실패 주소로 돌아옴 / 결제창 닫음

    /** 고객이 결제창을 닫았거나 카드사가 거절. 주문은 그대로 결제 대기라 만료 전이면 다시 결제할 수 있어요 */
    public Outcome fail(long memberId, String pgOrderNo, String code, String message) {
        return tx.execute(s -> {
            var row = pgOrderNo == null || pgOrderNo.isBlank()
                    ? jdbc.sql("""
                            SELECT p.payment_id, p.status, p.pg_payment_key FROM payment p JOIN orders o ON o.order_id = p.order_id
                             WHERE o.customer_id = ? AND p.status = 'PAYMENT_STATUS.IN_PROGRESS' AND p.pg_payment_key IS NULL
                             ORDER BY p.payment_id DESC LIMIT 1 FOR UPDATE""").param(memberId).query().listOfRows().stream().findFirst().orElse(null)
                    : paymentOf(memberId, pgOrderNo, true);
            if (row == null) return new Outcome(Result.FAILED, null, PaymentMessages.guide("FAIL_GUIDE_TYPE.RETRY"));
            long paymentId = ((Number) row.get("payment_id")).longValue();
            // 승인 요청을 이미 보낸 결제(결제 키 있음)는 실패 주소 요청으로 바꾸지 않아요 (주소만 열어도 바뀌면 안 되니까)
            if ("PAYMENT_STATUS.IN_PROGRESS".equals(row.get("status")) && row.get("pg_payment_key") == null) {
                String c = code == null || code.isBlank() ? "USER_CANCEL" : code.replaceAll("[^A-Z0-9_]", "");
                if (c.length() > 100) c = c.substring(0, 100);
                String guide = PaymentMessages.guideFor(c);
                if (PaymentMessages.userStopped(c)) {
                    setPaymentStatus(paymentId, "PAYMENT_STATUS.ABORTED", "ABANDONED", null, Actor.customer(memberId), c);
                    jdbc.sql("UPDATE payment SET fail_guide_type = ?, fail_message = ? WHERE payment_id = ?")
                            .params(guide, cut(message, 500), paymentId).update();
                } else {
                    failPayment(paymentId, c, message, guide, Actor.customer(memberId));
                }
            }
            return outcomeOf(paymentId);
        });
    }

    // ================================================================ 4. 확인 필요(UNKNOWN) 다시 확인

    /** 결과 화면이 몇 초마다 물어봐요. 확인 필요면 토스에 조회해서 정리해요 */
    public Outcome status(long memberId, String pgOrderNo) {
        var row = tx.execute(s -> paymentOf(memberId, pgOrderNo, false));
        long paymentId = ((Number) row.get("payment_id")).longValue();
        if ("PAYMENT_STATUS.UNKNOWN".equals(row.get("status"))) recheck(paymentId, Actor.customer(memberId));
        return outcomeOf(paymentId);
    }

    /** 확인 필요 결제 1건 정리 (정기 작업도 불러요) */
    public void recheck(long paymentId, Actor actor) {
        var row = tx.execute(s -> jdbc.sql("""
                SELECT p.status, p.pg_payment_key, p.pg_order_no, p.request_amount, p.confirm_idempotency_key,
                       p.unknown_at > NOW(3) - INTERVAL %d MINUTE AS fresh,
                       p.last_pg_checked_at IS NULL OR p.last_pg_checked_at < NOW(3) - INTERVAL 3 SECOND AS due
                  FROM payment p WHERE p.payment_id = ?""".formatted(UNKNOWN_RECONFIRM_MINUTES)).param(paymentId).query().singleRow());
        if (!"PAYMENT_STATUS.UNKNOWN".equals(row.get("status")) || ((Number) row.get("due")).intValue() == 0) return;
        String key = (String) row.get("pg_payment_key");
        TossGateway.Result q = toss.query(paymentId, key);
        touchChecked(paymentId);
        if (q.outcome() == TossGateway.Outcome.NO_RESPONSE) return;   // 아직 모름: 다음에 다시
        String st = q.ok() ? text(q.body(), "status") : null;
        if ("DONE".equals(st)) {
            applyTossPayment(paymentId, q.body(), actor);
            return;
        }
        boolean fresh = ((Number) row.get("fresh")).intValue() == 1;
        if (fresh && (st == null || "IN_PROGRESS".equals(st) || "READY".equals(st))) {
            // 10분 안: 같은 멱등키로 다시 승인 (토스가 한 번만 처리해요)
            TossGateway.Result r = toss.confirm(paymentId, key, (String) row.get("pg_order_no"), ((Number) row.get("request_amount")).longValue(),
                    (String) row.get("confirm_idempotency_key"));
            handleConfirm(paymentId, key, (String) row.get("pg_order_no"), ((Number) row.get("request_amount")).longValue(), r, actor);
            return;
        }
        if (!fresh || st != null) {
            String code = st == null ? (q.errorCode() == null ? "NOT_FOUND_PAYMENT" : q.errorCode()) : "PG_" + st;
            tx.executeWithoutResult(s -> failPayment(paymentId, code, "확인 필요 결제를 정리: " + code, "FAIL_GUIDE_TYPE.RETRY", actor));
        }
    }

    // ================================================================ 내부

    private Map<String, Object> paymentOf(long memberId, String pgOrderNo, boolean lock) {
        return jdbc.sql("""
                SELECT p.payment_id, p.status, p.pg_payment_key, p.request_amount, p.confirm_idempotency_key
                  FROM payment p JOIN orders o ON o.order_id = p.order_id
                 WHERE p.pg_order_no = ? AND o.customer_id = ?""" + (lock ? " FOR UPDATE" : ""))
                .params(pgOrderNo, memberId).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("결제 정보를 찾을 수 없어요"));
    }

    /** 화면용 결과: 결제 완료 → PAID, 확인 중 → PROCESSING, 그 밖 → FAILED + 안내 문구 */
    public Outcome outcomeOf(long paymentId) {
        return tx.execute(s -> jdbc.sql("""
                SELECT p.status, o.order_no, o.status AS order_status, p.fail_guide_type
                  FROM payment p JOIN orders o ON o.order_id = p.order_id WHERE p.payment_id = ?""")
                .param(paymentId)
                .query((rs, i) -> {
                    String ps = rs.getString(1);
                    String os = rs.getString(3);
                    if (ps.equals("PAYMENT_STATUS.DONE") && os.equals("ORDER_STATUS.PAID")) return new Outcome(Result.PAID, rs.getString(2), null);
                    if (ps.equals("PAYMENT_STATUS.UNKNOWN") || ps.equals("PAYMENT_STATUS.IN_PROGRESS")) {
                        return new Outcome(Result.PROCESSING, rs.getString(2), "결제 결과를 확인하는 중이에요. 잠시만 기다려 주세요");
                    }
                    if (ps.equals("PAYMENT_STATUS.CANCELED")) {
                        return new Outcome(Result.FAILED, rs.getString(2), "주문을 처리하지 못해서 결제를 자동으로 취소했어요. 카드사 사정에 따라 환불까지 며칠 걸릴 수 있어요");
                    }
                    String msg = PaymentMessages.guide(rs.getString(4) == null ? "FAIL_GUIDE_TYPE.RETRY" : rs.getString(4));
                    if (!os.equals("ORDER_STATUS.PENDING")) msg = msg + " (이 주문은 결제 시간이 지나 닫혔어요. 장바구니에서 다시 주문해 주세요)";
                    return new Outcome(Result.FAILED, rs.getString(2), msg);
                })
                .single());
    }

    private void markUnknown(long paymentId, Actor actor) {
        tx.executeWithoutResult(s -> {
            String status = jdbc.sql("SELECT status FROM payment WHERE payment_id = ? FOR UPDATE").param(paymentId).query(String.class).single();
            if (!status.equals("PAYMENT_STATUS.IN_PROGRESS")) return;
            setPaymentStatus(paymentId, "PAYMENT_STATUS.UNKNOWN", "NO_RESPONSE", null, actor, null);
        });
    }

    private void touchChecked(long paymentId) {
        tx.executeWithoutResult(s -> jdbc.sql("UPDATE payment SET last_pg_checked_at = NOW(3) WHERE payment_id = ?").param(paymentId).update());
    }

    /** 실패: 진행 중·확인 필요 → 실패 (주문은 결제 대기 그대로 → 만료 전이면 다시 결제 가능) */
    private void failPayment(long paymentId, String code, String message, String guide, Actor actor) {
        String status = jdbc.sql("SELECT status FROM payment WHERE payment_id = ? FOR UPDATE").param(paymentId).query(String.class).single();
        if (!status.equals("PAYMENT_STATUS.IN_PROGRESS") && !status.equals("PAYMENT_STATUS.UNKNOWN")) return;
        session.set(DbSession.PAYMENT_REASON_TYPE, actor.reasonOverride() != null ? actor.reasonOverride() : "REJECTED");
        session.set(DbSession.PAYMENT_REASON, cut(code, 300));
        session.set(DbSession.PAYMENT_ACTOR_TYPE, actor.type());
        jdbc.sql("""
                UPDATE payment SET status = 'PAYMENT_STATUS.FAILED', fail_code = ?, fail_message = ?, fail_guide_type = ?, updated_by = ?
                 WHERE payment_id = ?""")
                .params(cut(code, 100), cut(message, 500), guide, actor.by(), paymentId).update();
    }

    private void setPaymentStatus(long paymentId, String status, String reasonType, String reason, Actor actor, String failCode) {
        session.set(DbSession.PAYMENT_REASON_TYPE, reasonType);
        if (reason != null) session.set(DbSession.PAYMENT_REASON, reason);
        else if ("ADMIN".equals(actor.type())) session.set(DbSession.PAYMENT_REASON, "관리자 결제 확인: " + reasonType);
        session.set(DbSession.PAYMENT_ACTOR_TYPE, actor.type());
        jdbc.sql("UPDATE payment SET status = ?, unknown_at = IF(? = 'PAYMENT_STATUS.UNKNOWN', NOW(3), unknown_at), fail_code = COALESCE(?, fail_code), updated_by = ? WHERE payment_id = ?")
                .params(status, status, failCode, actor.by(), paymentId).update();
    }

    static String text(JsonNode node, String field) {
        return node != null && node.hasNonNull(field) ? node.get(field).asString() : null;
    }

    static LocalDateTime parseTime(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return OffsetDateTime.parse(s).atZoneSameInstant(SEOUL).toLocalDateTime();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String cut(String s, int max) {
        return s == null ? null : s.length() <= max ? s : s.substring(0, max);
    }

    private String randomToken(int n) {
        String chars = "abcdefghijkmnpqrstuvwxyz23456789";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(chars.charAt(random.nextInt(chars.length())));
        return b.toString();
    }
}
