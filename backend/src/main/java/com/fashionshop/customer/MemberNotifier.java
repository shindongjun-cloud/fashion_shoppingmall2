package com.fashionshop.customer;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.common.crypto.CryptoService;

/**
 * 회원 알림 (주문이 아닌 알림): 회원 알림 기록(member_notification)에 남기고 회원 이메일로 보내요. 설계 10 표 8.
 * 주문 알림(OrderNotifier)과 같은 아웃박스 방식이에요. 업무 거래 안에서는 "대기"로만 남기고,
 * 1분 정기 작업(OrderJobs)이 dispatchPending()으로 보내요. 거래가 롤백되면 알림도 남지 않아요.
 * 받는 곳 = 보낼 때의 회원 이메일. 개인정보가 파기됐으면 "실패"로 남겨요(AD-62).
 * 탈퇴 완료(WITHDRAW_DONE)만은 개인정보를 지우기 직전에 바로 보내요(설계: "탈퇴 완료는 개인정보 파기 전").
 *
 * 양식(template_code)과 보내는 때:
 * - PASSWORD_CHANGED 비밀번호 변경·재설정 / NEW_DEVICE_LOGIN 최근 3개월에 없던 접속 IP로 로그인
 * - WITHDRAW_DONE 탈퇴 완료 / MARKETING_RECONFIRM 마케팅 수신 동의 2년마다 확인(정보통신망법, 검증 필요)
 * - POINT_EXPIRE_SOON 포인트 소멸 30일 전, 소멸일마다 한 번(BN-89·91, AD-76 조건부 UK)
 * - REVIEW_REPLIED 리뷰 답변 등록 / REVIEW_HIDDEN 관리자가 리뷰를 숨김
 * - AGENT_GRANT_EXPIRE_SOON 에이전트 위임 만료 7일 전(위임의 만료 예정 알림 일시) / AGENT_SUSPENDED 관리자가 에이전트를 정지·해지
 * 휴면 예정·전환(DORMANT_NOTICE·DORMANT)은 보내지 않아요: 축소 설계에서 휴면 상태를 뺐어요(회원 상태에 휴면 없음)
 */
@Component
public class MemberNotifier {

    static final Logger log = LoggerFactory.getLogger(MemberNotifier.class);
    static final DateTimeFormatter MD = DateTimeFormatter.ofPattern("M월 d일");
    static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyy년 M월 d일");
    static final List<String> TEMPLATES = List.of("PASSWORD_CHANGED", "NEW_DEVICE_LOGIN", "WITHDRAW_DONE", "MARKETING_RECONFIRM",
            "POINT_EXPIRE_SOON", "REVIEW_REPLIED", "REVIEW_HIDDEN", "AGENT_GRANT_EXPIRE_SOON", "AGENT_SUSPENDED");

    private final JdbcClient jdbc;
    private final CryptoService crypto;
    private final ShopMailer mailer;
    private final TransactionTemplate tx;

    public MemberNotifier(JdbcClient jdbc, CryptoService crypto, ShopMailer mailer, PlatformTransactionManager txm) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.mailer = mailer;
        this.tx = new TransactionTemplate(txm);
    }

    /** 알림을 "대기"로 남겨요(호출하는 쪽 거래 안에서). 양식 코드 = 알림 구분 이름. 돌려준 값 = 알림ID */
    public long record(long customerId, String template, Long orderId, LocalDate baseDate, String related, String by) {
        if (!TEMPLATES.contains(template)) throw new IllegalArgumentException("모르는 회원 알림 양식: " + template);
        String masked = jdbc.sql("SELECT email_masked FROM customer_privacy WHERE customer_id = ?").param(customerId)
                .query(String.class).optional().orElse(null);
        jdbc.sql("""
                INSERT INTO member_notification (customer_id, notification_type, channel_type, recipient_masked, template_code, template_version,
                                                 order_id, notice_base_date, related_target_text, status, fail_reason, created_by, updated_by)
                VALUES (?, ?, 'NOTIFICATION_CHANNEL_TYPE.EMAIL', ?, ?, 1, ?, ?, ?, ?, ?, ?, ?)""")
                .params(customerId, "NOTIFICATION_TYPE." + template, masked == null ? "(이메일 없음)" : masked, template, orderId, baseDate,
                        related, masked == null ? "NOTIFICATION_STATUS.FAILED" : "NOTIFICATION_STATUS.PENDING",
                        masked == null ? "회원 이메일이 없어요" : null, by, by)
                .update();
        return jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
    }

    /** 남기고 바로 보내요 (탈퇴 완료처럼 곧 개인정보가 지워지는 경우). 같은 거래 안에서 불러요 */
    public void recordAndSendNow(long customerId, String template, String related, String by) {
        long id = record(customerId, template, null, null, related, by);
        sendOne(id, by);
    }

    /** 대기 중인 회원 알림을 보내요. 거래 밖에서 불러요(1분 정기 작업). 한 건씩 짧은 거래 */
    public int dispatchPending(String by) {
        List<Long> ids = jdbc.sql("""
                SELECT member_notification_id FROM member_notification
                 WHERE status = 'NOTIFICATION_STATUS.PENDING' AND template_code IN (:t)
                 ORDER BY member_notification_id LIMIT 200""").param("t", TEMPLATES).query(Long.class).list();
        int done = 0;
        for (long id : ids) {
            try {
                if (Boolean.TRUE.equals(tx.execute(s -> sendOne(id, by)))) done++;
            } catch (RuntimeException e) {
                log.error("회원 알림 발송 처리 실패 (알림 {}): {}", id, e.getMessage());
            }
        }
        return done;
    }

    private boolean sendOne(long id, String by) {
        Map<String, Object> n = jdbc.sql("""
                SELECT n.template_code, n.notice_base_date, n.related_target_text, n.customer_id, n.order_id, o.order_no,
                       p.email_encrypted, p.status AS privacy_status
                  FROM member_notification n LEFT JOIN customer_privacy p ON p.customer_id = n.customer_id
                  LEFT JOIN orders o ON o.order_id = n.order_id
                 WHERE n.member_notification_id = ? AND n.status = 'NOTIFICATION_STATUS.PENDING' FOR UPDATE OF n SKIP LOCKED""")
                .param(id).query().listOfRows().stream().findFirst().orElse(null);
        if (n == null) return false;
        String[] msg = message(n);
        String providerId = null, fail = null;
        byte[] enc = (byte[]) n.get("email_encrypted");
        if (enc == null) {
            fail = "PRIVACY_STATUS.DESTROYED".equals(n.get("privacy_status")) ? "개인정보가 파기돼서 보낼 곳이 없어요" : "회원 이메일이 없어요";
        } else {
            try {
                providerId = mailer.sendOrderNotice(crypto.decrypt(enc), msg[0], msg[1]);
            } catch (RuntimeException e) {
                log.warn("회원 알림 발송 실패 (알림 {}, {}): {}", id, n.get("template_code"), e.getMessage());
                fail = "발송 실패: " + e.getMessage();
            }
        }
        String reason = fail == null ? null : fail.substring(0, Math.min(500, fail.length()));
        jdbc.sql("""
                UPDATE member_notification SET status = ?, provider_message_id = ?, sent_at = IF(? IS NULL, NOW(3), NULL), fail_reason = ?, updated_by = ?
                 WHERE member_notification_id = ?""")
                .params(reason == null ? "NOTIFICATION_STATUS.SENT" : "NOTIFICATION_STATUS.FAILED", providerId, reason, reason, by, id).update();
        return true;
    }

    /** {제목, 본문}. 내용은 양식 코드 + 기준일 + 관련 대상으로 다시 만들어요(template_version 1) */
    private String[] message(Map<String, Object> n) {
        String related = (String) n.get("related_target_text");
        LocalDate base = n.get("notice_base_date") == null ? null : LocalDate.parse(n.get("notice_base_date").toString());
        return switch ((String) n.get("template_code")) {
            case "PASSWORD_CHANGED" -> new String[] { "[안내] 비밀번호가 바뀌었어요",
                    "회원님의 비밀번호가 바뀌었어요. 직접 바꾸지 않았다면 바로 '비밀번호 찾기'로 다시 설정하고 고객센터에 알려 주세요." };
            case "NEW_DEVICE_LOGIN" -> new String[] { "[안내] 새로운 곳에서 로그인했어요",
                    "최근 3개월 동안 없던 곳에서 로그인했어요(" + related + "). 본인이 아니라면 '마이페이지 > 내 정보'에서 비밀번호를 바꿔 주세요. 비밀번호를 바꾸면 다른 기기는 모두 로그아웃돼요." };
            case "WITHDRAW_DONE" -> new String[] { "[안내] 탈퇴가 완료됐어요",
                    "그동안 이용해 주셔서 고마워요. 회원 정보는 파기했고, 법으로 보관해야 하는 주문·결제 기록만 정해진 기간 동안 따로 보관해요." };
            case "MARKETING_RECONFIRM" -> new String[] { "[안내] 광고성 정보 수신 동의 확인",
                    "회원님은 " + (base == null ? "" : base.minusYears(2).format(YMD) + "에 ") + "광고성 정보(이메일) 수신에 동의하셨어요. "
                            + "계속 받기를 원하지 않으면 '마이페이지 > 내 정보'의 마케팅 수신 철회로 언제든 끌 수 있어요." };
            case "POINT_EXPIRE_SOON" -> new String[] { "[안내] 포인트가 곧 소멸돼요",
                    (related == null ? "포인트" : related) + "가 " + (base == null ? "" : base.format(MD)) + "에 소멸돼요. 그 전에 주문할 때 써 주세요." };
            case "REVIEW_REPLIED" -> new String[] { "[안내] 리뷰에 답변이 달렸어요",
                    "작성하신 리뷰에 답변을 남겼어요. '내 리뷰'에서 확인해 주세요." + (n.get("order_no") == null ? "" : " (주문 " + n.get("order_no") + ")") };
            case "REVIEW_HIDDEN" -> new String[] { "[안내] 리뷰가 숨김 처리됐어요",
                    "작성하신 리뷰가 리뷰 운영 정책에 따라 숨김 처리됐어요(" + related + "). 이의가 있으면 고객센터로 알려 주세요." };
            case "AGENT_GRANT_EXPIRE_SOON" -> new String[] { "[안내] AI 에이전트 연결이 곧 끝나요",
                    related + " 연결이 " + (base == null ? "" : base.format(MD)) + "에 끝나요. 계속 쓰려면 그 에이전트에서 다시 연결해 주세요. 연결 상태는 '마이페이지 > AI 에이전트'에서 볼 수 있어요." };
            case "AGENT_SUSPENDED" -> new String[] { "[안내] 연결된 AI 에이전트가 정지됐어요",
                    related + "가 운영 정책에 따라 멈췄어요. 이 에이전트는 지금부터 장바구니를 보거나 바꿀 수 없어요." };
            default -> throw new IllegalStateException("모르는 양식: " + n.get("template_code"));
        };
    }
}
