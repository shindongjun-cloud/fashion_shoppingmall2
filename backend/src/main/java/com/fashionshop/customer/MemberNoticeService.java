package com.fashionshop.customer;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 정해진 때 보내는 회원 알림을 "대기"로 남겨요(보내기는 MemberNotifier.dispatchPending). 매일 MemberNoticeJobs가 불러요.
 * - 포인트 소멸 예정(BN-89·91): 30일 안에 소멸할 포인트가 있으면 소멸일마다 한 번(조건부 UK)
 * - 마케팅 수신 동의 확인: 동의(또는 마지막 확인 알림) 뒤 2년이 지나면 다시 알려요(정보통신망법 시행령 62조, 검증 필요)
 * - 에이전트 위임 만료 예정: 만료 7일 전, 위임마다 한 번(위임의 만료 예정 알림 일시)
 */
@Service
public class MemberNoticeService {

    static final String BY = "SYSTEM:JOB";

    private final JdbcClient jdbc;
    private final MemberNotifier notifier;

    public MemberNoticeService(JdbcClient jdbc, MemberNotifier notifier) {
        this.jdbc = jdbc;
        this.notifier = notifier;
    }

    public record Result(int pointExpire, int marketing, int agentExpire) {
    }

    @Transactional
    public Result queueDue() {
        return new Result(pointExpireSoon(), marketingReconfirm(), agentGrantExpireSoon());
    }

    int pointExpireSoon() {
        List<Map<String, Object>> due = jdbc.sql("""
                SELECT e.member_id, DATE(e.expires_at) AS d, SUM(e.remaining_amount) AS amount
                  FROM point_earning e JOIN member m ON m.member_id = e.member_id
                 WHERE e.status = 'POINT_EARNING_STATUS.CONFIRMED' AND e.remaining_amount > 0
                   AND e.expires_at > NOW(3) AND e.expires_at <= NOW(3) + INTERVAL 30 DAY
                   AND m.status IN ('MEMBER_STATUS.ACTIVE', 'MEMBER_STATUS.SUSPENDED')
                   AND NOT EXISTS (SELECT 1 FROM member_notification n WHERE n.customer_id = e.member_id
                                      AND n.notification_type = 'NOTIFICATION_TYPE.POINT_EXPIRE_SOON' AND n.notice_base_date = DATE(e.expires_at))
                 GROUP BY e.member_id, DATE(e.expires_at)""").query().listOfRows();
        for (var r : due)
            notifier.record(((Number) r.get("member_id")).longValue(), "POINT_EXPIRE_SOON", null, java.time.LocalDate.parse(r.get("d").toString()),
                    String.format("포인트 %,dP", ((Number) r.get("amount")).longValue()), BY);
        return due.size();
    }

    int marketingReconfirm() {
        List<Long> due = jdbc.sql("""
                SELECT m.member_id FROM member m
                  JOIN (SELECT cc.customer_id, MAX(cc.consent_id) AS last_id FROM customer_consent cc JOIN terms t ON t.terms_id = cc.terms_id
                         WHERE t.terms_type = 'TERMS_TYPE.MARKETING' GROUP BY cc.customer_id) x ON x.customer_id = m.member_id
                  JOIN customer_consent c ON c.consent_id = x.last_id
                 WHERE c.consent_action_type = 'CONSENT_ACTION_TYPE.AGREE'
                   AND m.status IN ('MEMBER_STATUS.ACTIVE', 'MEMBER_STATUS.SUSPENDED')
                   AND GREATEST(c.created_at, COALESCE((SELECT MAX(n.created_at) FROM member_notification n WHERE n.customer_id = m.member_id
                                                          AND n.notification_type = 'NOTIFICATION_TYPE.MARKETING_RECONFIRM'), c.created_at))
                       <= NOW(3) - INTERVAL 2 YEAR""").query(Long.class).list();
        for (long m : due) {
            java.time.LocalDate agreed = jdbc.sql("""
                    SELECT DATE(MAX(cc.created_at)) FROM customer_consent cc JOIN terms t ON t.terms_id = cc.terms_id
                     WHERE cc.customer_id = ? AND t.terms_type = 'TERMS_TYPE.MARKETING' AND cc.consent_action_type = 'CONSENT_ACTION_TYPE.AGREE'""")
                    .param(m).query(java.time.LocalDate.class).single();
            notifier.record(m, "MARKETING_RECONFIRM", null, agreed.plusYears(2), null, BY);
        }
        return due.size();
    }

    int agentGrantExpireSoon() {
        List<Map<String, Object>> due = jdbc.sql("""
                SELECT g.agent_grant_id, g.member_id, DATE(g.expires_at) AS d, c.service_name, c.client_code
                  FROM member_agent_grant g JOIN agent_client c ON c.agent_client_id = g.agent_client_id
                 WHERE g.status = 'AGENT_GRANT_STATUS.ACTIVE' AND g.expiry_noticed_at IS NULL
                   AND g.expires_at > NOW(3) AND g.expires_at <= NOW(3) + INTERVAL 7 DAY
                 FOR UPDATE OF g""").query().listOfRows();
        for (var r : due) {
            notifier.record(((Number) r.get("member_id")).longValue(), "AGENT_GRANT_EXPIRE_SOON", null, java.time.LocalDate.parse(r.get("d").toString()),
                    "AI 에이전트 '" + r.get("service_name") + "'(" + r.get("client_code") + ")", BY);
            jdbc.sql("UPDATE member_agent_grant SET expiry_noticed_at = NOW(3), updated_by = ? WHERE agent_grant_id = ?").params(BY, r.get("agent_grant_id")).update();
        }
        return due.size();
    }
}
