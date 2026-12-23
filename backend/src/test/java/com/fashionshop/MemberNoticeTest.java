package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.customer.CustomerSessionService;
import com.fashionshop.customer.MemberNoticeService;
import com.fashionshop.customer.MemberNotifier;
import com.fashionshop.customer.MyAccountService;

/** 회원 알림: 비밀번호 변경, 새 접속 IP 로그인, 포인트 소멸 예정, 마케팅 동의 확인, 위임 만료 예정 + 보내기 */
class MemberNoticeTest extends AdminOrderTestBase {

    @Autowired MyAccountService account;
    @Autowired CustomerSessionService sessions;
    @Autowired MemberNotifier notifier;
    @Autowired MemberNoticeService notices;
    @Autowired com.fashionshop.benefit.AdminBenefitService benefitAdmin;
    @Autowired com.fashionshop.agent.AgentService agents;

    private java.util.List<String> notes(long memberId) {
        return jdbc.queryForList("""
                SELECT CONCAT(template_code, '|', status) FROM member_notification
                 WHERE customer_id = ? AND order_id IS NULL ORDER BY member_notification_id""", String.class, memberId);
    }

    private String loginIdOf(long memberId) {
        return jdbc.queryForObject("SELECT login_id FROM login_method WHERE member_id = ? AND login_method_type = 'LOGIN_METHOD_TYPE.OWN'", String.class, memberId);
    }

    @Test
    void 비밀번호를_바꾸면_알리고_처음_보는_접속_IP로_로그인하면_알린다() throws Exception {
        long id = member().id();   // 가입 + 로그인(테스트 브라우저) 1번
        String loginId = loginIdOf(id);
        jdbc.update("UPDATE session SET ip_masked = '10.1.*.*' WHERE customer_id = ?", id);
        sessions.login(loginId, PW, false, "10.1.*.*");     // 전에 쓴 IP → 알림 없음
        assertThat(notes(id)).isEmpty();
        sessions.login(loginId, PW, false, "203.0.*.*");    // 처음 보는 IP → 알림
        assertThat(notes(id)).containsExactly("NEW_DEVICE_LOGIN|NOTIFICATION_STATUS.PENDING");
        assertThat(jdbc.queryForObject("SELECT related_target_text FROM member_notification WHERE customer_id = ? AND template_code = 'NEW_DEVICE_LOGIN'",
                String.class, id)).isEqualTo("접속 IP 203.0.*.*");

        long sid = jdbc.queryForObject("SELECT MAX(session_id) FROM session WHERE customer_id = ?", Long.class, id);
        account.changePassword(id, sid, PW, PW + "x9");
        assertThat(notes(id)).contains("PASSWORD_CHANGED|NOTIFICATION_STATUS.PENDING");

        assertThat(notifier.dispatchPending("test")).isGreaterThanOrEqualTo(2);
        assertThat(notes(id)).containsExactly("NEW_DEVICE_LOGIN|NOTIFICATION_STATUS.SENT", "PASSWORD_CHANGED|NOTIFICATION_STATUS.SENT");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM member_notification WHERE customer_id = ? AND sent_at IS NULL", Long.class, id)).isZero();
    }

    @Test
    void 포인트_소멸_예정은_소멸일마다_한_번만_남긴다() throws Exception {
        long id = member().id();
        // 관리자 지급으로 적립을 만들고 만료를 20일 뒤로 당겨요
        benefitAdmin.grant(superA, id, 1200, "EVENT", "알림 시험");
        jdbc.update("UPDATE point_earning SET expires_at = TIMESTAMP(CURDATE() + INTERVAL 20 DAY, '23:59:59') WHERE member_id = ? AND status = 'POINT_EARNING_STATUS.CONFIRMED'", id);
        assertThat(notices.queueDue().pointExpire()).isGreaterThanOrEqualTo(1);
        assertThat(notices.queueDue().pointExpire()).isZero();   // 두 번째는 남기지 않아요
        assertThat(jdbc.queryForObject("""
                SELECT related_target_text FROM member_notification WHERE customer_id = ? AND notification_type = 'NOTIFICATION_TYPE.POINT_EXPIRE_SOON'""",
                String.class, id)).isEqualTo("포인트 1,200P");
    }

    @Test
    void 마케팅_동의_2년이_지나면_확인_알림을_남기고_다음_2년까지는_다시_남기지_않는다() throws Exception {
        long id = member().id();
        jdbc.update("""
                INSERT INTO customer_consent (customer_id, terms_id, consent_action_type, ip_masked, created_at, created_by, updated_at, updated_by)
                SELECT ?, terms_id, 'CONSENT_ACTION_TYPE.AGREE', NULL, NOW(3) - INTERVAL 25 MONTH, 'test', NOW(3) - INTERVAL 25 MONTH, 'test'
                  FROM terms WHERE terms_type = 'TERMS_TYPE.MARKETING' AND status = 'TERMS_STATUS.FINAL' ORDER BY start_at LIMIT 1""", id);
        assertThat(notices.queueDue().marketing()).isGreaterThanOrEqualTo(1);
        assertThat(notes(id)).contains("MARKETING_RECONFIRM|NOTIFICATION_STATUS.PENDING");
        notices.queueDue();
        assertThat(notes(id).stream().filter(s -> s.startsWith("MARKETING_RECONFIRM")).count()).isEqualTo(1);
    }

    @Test
    void 위임_만료_7일_전에_한_번_알린다() throws Exception {
        long id = member().id();
        String code = agents.register(superA, new com.fashionshop.agent.AgentService.NewClient("알림도우미", "도우미주식회사", "ops@notice.example.com",
                "https://notice.example.com/callback", "VIEW_CART", "BASIC"));
        agents.approve(superA, code);
        long client = jdbc.queryForObject("SELECT agent_client_id FROM agent_client WHERE client_code = ?", Long.class, code);
        jdbc.update("""
                INSERT INTO member_agent_grant (member_id, agent_client_id, refresh_token_hash, grant_level_type, level_consented_at, consent_text_snapshot,
                       expires_at, daily_cart_limit, status, created_by, updated_by)
                VALUES (?, ?, ?, 'AGENT_LEVEL.VIEW_CART', NOW(3), '장바구니 보기', NOW(3) + INTERVAL 5 DAY, 20, 'AGENT_GRANT_STATUS.ACTIVE', 'test', 'test')""",
                id, client, Long.toHexString(System.nanoTime()).repeat(8).substring(0, 64));
        assertThat(notices.queueDue().agentExpire()).isGreaterThanOrEqualTo(1);
        assertThat(notices.queueDue().agentExpire()).isZero();
        assertThat(notes(id)).containsExactly("AGENT_GRANT_EXPIRE_SOON|NOTIFICATION_STATUS.PENDING");
        assertThat(jdbc.queryForObject("SELECT expiry_noticed_at IS NOT NULL FROM member_agent_grant WHERE member_id = ?", Boolean.class, id)).isTrue();
    }
}
