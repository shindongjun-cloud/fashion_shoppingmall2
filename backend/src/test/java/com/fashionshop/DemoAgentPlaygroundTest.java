package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.ReflectionTestUtils;

import com.fashionshop.demo.agent.DemoAgentPlayground;

/**
 * AI 에이전트 체험(데모 전용): 켜지 않으면 404 → 켜면 데모 에이전트 자동 등록·승인·키 → 회원 동의 → 토큰 → 검색·상세
 * → 담기(내 장바구니에 에이전트 표시) → 6개 거절 → 빼기 → 철회하면 401. 매 단계 응답은 공개 에이전트 API의 진짜 응답이에요
 */
class DemoAgentPlaygroundTest extends AdminOrderTestBase {

    @Autowired DemoAgentPlayground playground;

    @AfterEach
    void off() {
        ReflectionTestUtils.setField(playground, "enabled", false);
    }

    @Test
    void 체험_화면으로_연결부터_철회까지_실제_에이전트_API가_돈다() throws Exception {
        Member m = member();
        // 데모가 아니면 없는 기능
        assertThat(m.b().get("/api/demo/agent/status").statusCode()).isEqualTo(404);

        ReflectionTestUtils.setField(playground, "enabled", true);
        String status = m.b().get("/api/demo/agent/status").body();
        assertThat(status).contains(DemoAgentPlayground.SERVICE_NAME).contains("\"connected\":false").contains("ak_live_");
        String code = field(status, "clientCode");
        assertThat(jdbc.queryForObject("SELECT status FROM agent_client WHERE client_code = ?", String.class, code)).isEqualTo("AGENT_CLIENT_STATUS.APPROVED");
        // 키 원문은 화면에 안 줘요 (앞 12글자 + …)
        assertThat(field(status, "keyPrefix")).hasSize(13).endsWith("…");

        // 동의 전에는 토큰 불가
        assertThat(m.b().post("/api/demo/agent/token", "{}").body()).contains("연결에 동의");

        // ① 회원 동의 (진짜 연결 API) → 돌아갈 주소를 가짜 에이전트에게
        String ticket = field(m.b().get("/api/agent-connect/" + code + "?level=EDIT_CART").body(), "consentTicket");
        var con = m.b().post("/api/agent-connect/" + code, "{\"consentTicket\":\"" + ticket + "\",\"days\":30,\"dailyLimit\":10,\"state\":\"demo\"}");
        assertThat(con.statusCode()).as(con.body()).isEqualTo(200);
        String redirect = field(con.body(), "redirectTo");
        assertThat(redirect).contains("code=ac_").doesNotContain("refresh_token");
        assertThat(m.b().post("/api/demo/agent/receive", "{\"redirectTo\":\"https://evil.example.com/cb?code=ac_x\"}").statusCode()).isEqualTo(400);
        assertThat(m.b().post("/api/demo/agent/receive", "{\"redirectTo\":\"" + redirect + "\"}").body()).contains("\"connected\":true");

        // ② 토큰: 실제 POST /api/agent/token 응답, 토큰은 앞부분만
        String tok = m.b().post("/api/demo/agent/token", "{}").body();
        assertThat(tok).contains("\"status\":200").contains("/api/agent/token").contains("at_").contains("…");
        assertThat(tok).doesNotContainPattern("rt_[A-Za-z0-9_-]{5,}");
        assertThat(tok).doesNotContainPattern("ac_[A-Za-z0-9_-]{5,}");   // 연결 코드도 앞부분만   // 갱신 토큰 원문도 안 보여요 (앞 4글자 + …)

        // ③ 검색·상세 (키로 호출)
        assertThat(m.b().get("/api/demo/agent/products?q=" + java.net.URLEncoder.encode("시험", "UTF-8")).body())
                .contains("\"status\":200").contains("items");
        String productCode = sku.substring(0, sku.lastIndexOf('-', sku.lastIndexOf('-') - 1));
        assertThat(m.b().get("/api/demo/agent/products/" + productCode).body()).contains(sku);

        // ④ 담기 → 내 장바구니에 데모 에이전트 표시
        assertThat(m.b().post("/api/demo/agent/cart/add", "{\"skuCode\":\"" + sku + "\",\"quantity\":2}").body()).contains("\\\"ok\\\":true");
        assertThat(m.b().get("/api/cart").body()).contains("\"agentName\":\"" + DemoAgentPlayground.SERVICE_NAME + "\"");
        assertThat(m.b().get("/api/demo/agent/cart").body()).contains("managedByYou").contains(sku);

        // ⑤ 거절: 한 번에 6개
        assertThat(m.b().post("/api/demo/agent/cart/add", "{\"skuCode\":\"" + sku + "\",\"quantity\":6}").body()).contains("QTY_LIMIT");

        // ⑥ 빼기
        assertThat(m.b().post("/api/demo/agent/cart/remove", "{\"skuCode\":\"" + sku + "\"}").body()).contains("\\\"ok\\\":true");

        // ⑦ 철회하면 가짜 에이전트의 호출이 401
        long grantId = jdbc.queryForObject("SELECT agent_grant_id FROM member_agent_grant WHERE member_id = ? AND status = 'AGENT_GRANT_STATUS.ACTIVE'",
                Long.class, m.id());
        Thread.sleep(5);
        assertThat(m.b().post("/api/me/agents/" + grantId + "/revoke", "{}").statusCode()).isEqualTo(200);
        assertThat(m.b().get("/api/demo/agent/cart").body()).contains("\"status\":401");

        // 서버를 다시 켠 것처럼 키를 잊으면 같은 에이전트에 새 키를 받아요(등록은 한 번만)
        ReflectionTestUtils.setField(playground, "apiKey", null);
        assertThat(field(m.b().get("/api/demo/agent/status").body(), "clientCode")).isEqualTo(code);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM agent_client WHERE service_name = ?", Long.class, DemoAgentPlayground.SERVICE_NAME))
                .isEqualTo(1);
    }
}
