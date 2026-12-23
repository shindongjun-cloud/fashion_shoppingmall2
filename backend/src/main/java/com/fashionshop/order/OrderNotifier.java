package com.fashionshop.order;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.customer.ShopMailer;

/**
 * 주문 알림: 회원 알림 기록(member_notification)에 남기고 메일로 보내요.
 * 지금 발송기는 LogMailer(서버 로그)라 실제로 나가지 않아요. 업체를 붙이면 ShopMailer 구현만 바꿔요.
 *
 * - 결제 완료(PAYMENT_DONE): 주문 완료 안내. 비회원이면 주문번호와 비회원 주문 조회 방법을 함께 보내요
 * - 배송 완료(DELIVERED): "MM월 dd일 자동 구매 확정 예정"을 함께 알려요
 * - 구매 확정 예정(CONFIRM_SOON): 확정 하루 전. 같은 주문·같은 확정일로는 한 번만 (V26 조건부 고유키)
 * 발송 순서(아웃박스): 업무 거래 안에서는 기록을 "대기"로만 남겨요(delivered, confirmSoon). 거래가 끝난 뒤 호출한 쪽이
 * dispatchPending()을 불러 메일을 보내고 "발송 완료/실패"로 바꿔요. 놓친 대기 건은 1분 정기 작업이 다시 보내요.
 * 그래서 거래가 롤백되면 메일도 나가지 않고, 메일이 늦어도 업무 거래·DB 연결을 붙잡지 않아요.
 * 메일 내용은 양식 코드 + 주문 + 기준일로 다시 만들어요(template_version).
 * 받는 곳 = 주문자 이메일(주문 당시 값). 없으면 "실패"로 남겨요(AD-62)
 */
@Component
public class OrderNotifier {

    static final Logger log = LoggerFactory.getLogger(OrderNotifier.class);
    static final DateTimeFormatter MD = DateTimeFormatter.ofPattern("M월 d일");

    private final JdbcClient jdbc;
    private final CryptoService crypto;
    private final ShopMailer mailer;
    private final TransactionTemplate tx;

    public OrderNotifier(JdbcClient jdbc, CryptoService crypto, ShopMailer mailer, PlatformTransactionManager txm) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.mailer = mailer;
        this.tx = new TransactionTemplate(txm);
    }

    /** 결제 완료(주문 완료) 알림을 대기로 남겨요 (결제 완료 거래 안에서) */
    public void paid(long orderId, String by) {
        record(orderId, "NOTIFICATION_TYPE.PAYMENT_DONE", "ORDER_PAID", null, by);
    }

    /** 결제 기한 만료 알림을 대기로 남겨요 (만료 처리 거래 안에서). 담았던 상품은 다시 주문할 수 있다고 알려요 */
    public void paymentExpired(long orderId, String by) {
        record(orderId, "NOTIFICATION_TYPE.PAYMENT_EXPIRED", "ORDER_PAYMENT_EXPIRED", null, by);
    }

    /** 배송 완료 알림을 대기로 남겨요 (호출하는 쪽 트랜잭션 안에서). 기준일 = 확정 예정일 */
    public void delivered(long orderId, LocalDateTime autoConfirmAt, String by) {
        record(orderId, "NOTIFICATION_TYPE.DELIVERED", "ORDER_DELIVERED", autoConfirmAt.toLocalDate(), by);
    }

    /** 구매 확정 하루 전 알림을 대기로 남겨요. 같은 주문·같은 확정일로 이미 보냈으면 건너뛰어요. 돌려준 값 = 새로 남겼는지 */
    public boolean confirmSoon(long orderId, LocalDateTime autoConfirmAt, String by) {
        LocalDate base = autoConfirmAt.toLocalDate();
        boolean sent = jdbc.sql("""
                SELECT COUNT(*) FROM member_notification
                 WHERE order_id = ? AND notification_type = 'NOTIFICATION_TYPE.CONFIRM_SOON' AND notice_base_date = ?""")
                .params(orderId, base).query(Long.class).single() > 0;
        if (sent) return false;
        try {
            record(orderId, "NOTIFICATION_TYPE.CONFIRM_SOON", "ORDER_CONFIRM_SOON", base, by);
        } catch (DuplicateKeyException e) {
            return false;   // 다른 서버·실행이 먼저 남김 (고유키)
        }
        return true;
    }

    /**
     * 클레임 알림을 대기로 남겨요 (호출하는 쪽 거래 안). template:
     * CLAIM_RECEIVED(접수) / PICKUP_REGISTERED(회수 접수) / RETURN_REJECTED(반품 거절, 이의 기한 = 발송 + 7일) / REFUND_DONE(환불 완료) / EXCHANGE_SHIPPED(교환품 발송)
     * / SOLD_OUT_CANCEL(판매 후 품절로 취소)
     */
    public void claim(long orderId, long claimId, String template, String by) {
        String type = switch (template) {
            case "EXCHANGE_SHIPPED" -> "NOTIFICATION_TYPE.SHIPPED";
            default -> "NOTIFICATION_TYPE." + template;
        };
        record(orderId, type, template, null, by, claimId);
    }

    /** 환불 계좌 요청 (직접 송금·지연배상금). 기준일 = 요청한 날(재요청마다 1건) */
    public void refundAccountRequest(long orderId, LocalDate baseDate, String by) {
        record(orderId, "NOTIFICATION_TYPE.REFUND_ACCOUNT_REQUEST", "REFUND_ACCOUNT_REQUEST", baseDate, by);
    }

    private void record(long orderId, String type, String template, LocalDate baseDate, String by) {
        record(orderId, type, template, baseDate, by, null);
    }

    private void record(long orderId, String type, String template, LocalDate baseDate, String by, Long claimId) {
        Map<String, Object> o = jdbc.sql("""
                SELECT o.customer_id, oo.orderer_email_masked, oo.orderer_email_encrypted IS NULL AS no_email
                  FROM orders o JOIN order_orderer oo ON oo.order_id = o.order_id WHERE o.order_id = ?""")
                .param(orderId).query().singleRow();
        String masked = (String) o.get("orderer_email_masked");
        boolean noEmail = masked == null || ((Number) o.get("no_email")).intValue() == 1;
        jdbc.sql("""
                INSERT INTO member_notification (customer_id, notification_type, channel_type, recipient_masked, template_code, order_id,
                                                 claim_id, notice_base_date, status, fail_reason, created_by, updated_by)
                VALUES (?, ?, 'NOTIFICATION_CHANNEL_TYPE.EMAIL', ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(o.get("customer_id"), type, noEmail ? "(이메일 없음)" : masked, template, orderId, claimId, baseDate,
                        noEmail ? "NOTIFICATION_STATUS.FAILED" : "NOTIFICATION_STATUS.PENDING", noEmail ? "주문자 이메일이 없어요" : null, by, by)
                .update();
    }

    /**
     * 대기 중인 주문 알림을 보내요. 업무 거래가 끝난 뒤(거래 밖에서) 불러요. 돌려준 값 = 처리한 건수.
     * 한 건씩 짧은 거래: 행을 잠그고(SKIP LOCKED, 다른 서버가 잡은 건 건너뜀) 보내고 결과를 남겨요.
     */
    public int dispatchPending(String by) {
        List<Long> ids = jdbc.sql("""
                SELECT member_notification_id FROM member_notification
                 WHERE status = 'NOTIFICATION_STATUS.PENDING' AND template_code IN ('ORDER_PAID', 'ORDER_PAYMENT_EXPIRED', 'ORDER_DELIVERED', 'ORDER_CONFIRM_SOON', 'CLAIM_RECEIVED', 'PICKUP_REGISTERED', 'RETURN_REJECTED', 'REFUND_DONE', 'EXCHANGE_SHIPPED', 'REFUND_ACCOUNT_REQUEST', 'SOLD_OUT_CANCEL')
                 ORDER BY member_notification_id LIMIT 200""").query(Long.class).list();
        int done = 0;
        for (long id : ids) {
            try {
                Boolean handled = tx.execute(s -> dispatchOne(id, by));
                if (Boolean.TRUE.equals(handled)) done++;
            } catch (RuntimeException e) {
                log.error("주문 알림 발송 처리 실패 (알림 {}): {}", id, e.getMessage());
            }
        }
        return done;
    }

    private boolean dispatchOne(long id, String by) {
        Map<String, Object> n = jdbc.sql("""
                SELECT n.order_id, n.template_code, n.notice_base_date, n.notification_type, o.order_no, oo.orderer_email_encrypted, c.claim_no,
                       n.created_at, o.orderer_type = 'CUSTOMER_TYPE.GUEST' AS is_guest, o.final_payment_amount
                  FROM member_notification n JOIN orders o ON o.order_id = n.order_id JOIN order_orderer oo ON oo.order_id = n.order_id
                  LEFT JOIN claim c ON c.claim_id = n.claim_id
                 WHERE n.member_notification_id = ? AND n.status = 'NOTIFICATION_STATUS.PENDING' FOR UPDATE OF n SKIP LOCKED""")
                .param(id).query().listOfRows().stream().findFirst().orElse(null);
        if (n == null) return false;   // 이미 보냈거나 다른 쪽이 보내는 중
        String orderNo = (String) n.get("order_no");
        String day = n.get("notice_base_date") == null ? null : LocalDate.parse(n.get("notice_base_date").toString()).format(MD);
        String claimNo = (String) n.get("claim_no");
        String subject, body;
        switch ((String) n.get("template_code")) {
            case "ORDER_PAID" -> {
                boolean guest = ((Number) n.get("is_guest")).intValue() == 1;
                subject = "[주문 " + orderNo + "] 주문이 완료됐어요";
                body = "주문해 주셔서 고마워요. 결제 금액은 " + String.format("%,d", ((Number) n.get("final_payment_amount")).longValue()) + "원이에요.\n"
                        + "주문번호: " + orderNo + "\n"
                        + (guest
                        ? "비회원 주문은 '비회원 주문조회'에서 주문번호와 주문할 때 정한 비밀번호로 확인할 수 있어요. 이 메일을 지우지 말고 보관해 주세요."
                        : "주문 내역은 로그인 뒤 '주문내역'에서 볼 수 있어요.")
                        + "\n출고되면 배송 상태를 다시 알려 드려요.";
            }
            case "ORDER_PAYMENT_EXPIRED" -> {
                subject = "[주문 " + orderNo + "] 결제 시간이 지나 주문이 취소됐어요";
                body = "결제를 마치지 않아 주문이 자동으로 취소됐어요. 결제된 금액은 없어요. 상품을 다시 원하시면 새로 주문해 주세요.";
            }
            case "ORDER_DELIVERED" -> {
                subject = "[주문 " + orderNo + "] 배송이 완료됐어요";
                body = "주문하신 상품이 배송 완료됐어요. " + day + "에 자동으로 구매 확정돼요. 교환·반품은 구매 확정 전에 신청해 주세요.";
            }
            case "ORDER_CONFIRM_SOON" -> {
                subject = "[주문 " + orderNo + "] 내일 자동으로 구매 확정돼요";
                body = day + "에 자동으로 구매 확정돼요. 상품에 문제가 있으면 그 전에 교환·반품을 신청해 주세요.";
            }
            case "CLAIM_RECEIVED" -> {
                subject = "[주문 " + orderNo + "] 교환·반품 신청을 받았어요 (" + claimNo + ")";
                body = "신청하신 교환·반품을 접수했어요. 택배 기사님이 상품을 가지러 방문할 예정이에요. 수거 전까지는 주문 상세에서 철회할 수 있어요.";
            }
            case "PICKUP_REGISTERED" -> {
                subject = "[주문 " + orderNo + "] 상품 수거를 접수했어요 (" + claimNo + ")";
                body = "택배사에 수거를 접수했어요. 상품을 받은 상자에 담아 문 앞에 두시면 기사님이 가져가요.";
            }
            case "RETURN_REJECTED" -> {
                LocalDate due = ((java.time.LocalDateTime) n.get("created_at")).toLocalDate().plusDays(7);
                subject = "[주문 " + orderNo + "] 반품을 진행할 수 없어요 (" + claimNo + ")";
                body = "검수 결과 반품·교환을 진행할 수 없어 상품을 다시 보내 드려요. 결과에 이의가 있으면 " + due.format(MD)
                        + "까지 고객센터로 알려 주세요. 그 뒤에 회사 부담으로 보내 드려요.";
            }
            case "REFUND_DONE" -> {
                subject = "[주문 " + orderNo + "] 환불을 마쳤어요 (" + claimNo + ")";
                body = "결제 수단으로 환불했어요. 카드사에 따라 반영까지 며칠 걸릴 수 있어요. 금액은 주문 상세에서 볼 수 있어요.";
            }
            case "REFUND_ACCOUNT_REQUEST" -> {
                subject = "[주문 " + orderNo + "] 환불받을 계좌를 알려 주세요";
                body = "결제 수단으로 돌려 드릴 수 없는 환불(또는 늦어진 환불의 지연배상금)이 있어요. 로그인 뒤 '주문내역 > 주문 상세'에서 "
                        + "본인 명의 계좌를 입력해 주시면 확인 후 송금해 드려요. 입력 전까지의 기간은 환불이 늦어진 기간에서 빼요.";
            }
            case "SOLD_OUT_CANCEL" -> {
                subject = "[주문 " + orderNo + "] 상품이 품절되어 주문을 취소했어요" + (claimNo == null ? "" : " (" + claimNo + ")");
                body = "죄송해요. 결제 뒤 재고가 부족해 일부(또는 전체) 상품을 보내 드릴 수 없게 됐어요. 그 상품 금액은 결제 수단으로 환불하고, "
                        + "쓰신 쿠폰은 조건에 따라 돌려 드려요. 자세한 금액은 주문 상세에서 볼 수 있어요.";
            }
            default -> {   // EXCHANGE_SHIPPED
                subject = "[주문 " + orderNo + "] 교환 상품을 보냈어요 (" + claimNo + ")";
                body = "교환 상품을 택배사에 넘겼어요. 주문 상세에서 배송을 조회할 수 있어요.";
            }
        }
        String providerId = null;
        String fail = null;
        try {
            providerId = mailer.sendOrderNotice(crypto.decrypt((byte[]) n.get("orderer_email_encrypted")), subject, body);
        } catch (RuntimeException e) {
            log.warn("주문 알림 발송 실패 (order {}, {}): {}", n.get("order_id"), n.get("notification_type"), e.getMessage());
            fail = "발송 실패: " + e.getMessage();
        }
        String reason = fail == null ? null : fail.substring(0, Math.min(500, fail.length()));
        jdbc.sql("""
                UPDATE member_notification SET status = ?, provider_message_id = ?, sent_at = IF(? IS NULL, NOW(3), NULL), fail_reason = ?, updated_by = ?
                 WHERE member_notification_id = ?""")
                .params(reason == null ? "NOTIFICATION_STATUS.SENT" : "NOTIFICATION_STATUS.FAILED", providerId, reason, reason, by, id)
                .update();
        return true;
    }

}
