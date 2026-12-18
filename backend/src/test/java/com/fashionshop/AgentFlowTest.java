package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.agent.AgentService;

/**
 * AI 에이전트: 관리자 등록 → 승인 → 키 발급 → 회원 연결 동의 → 갱신 토큰 → 접근 토큰 → 상품 조회·장바구니 담기·빼기,
 * 거절(수량·고객 관리·다시 담기 금지), 철회하면 토큰 즉시 무효, 키 교체 유예·무효
 */
class AgentFlowTest extends AdminOrderTestBase {

    @Autowired AgentService agents;

    String register(String level) {
        String code = agents.register(superA, new AgentService.NewClient("쇼핑도우미", "도우미주식회사", "ops@helper.example.com",
                "https://helper.example.com/callback", level, "BASIC"));
        agents.approve(superA, code);
        return code;
    }

    HttpResponse<String> call(String method, String path, String key, String bearer, String json) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Content-Type", "application/json");
        if (key != null) b.header("X-Agent-Key", key);
        if (bearer != null) b.header("Authorization", "Bearer " + bearer);
        b.method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        return java.net.http.HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void 회원이_맡기면_에이전트가_장바구니를_보고_담고_빼고_철회하면_바로_막힌다() throws Exception {
        String code = register("EDIT_CART");
        // 신청·승인 확인: 승인 전 키 발급 불가(새로 등록한 것)
        String pending = agents.register(superA, new AgentService.NewClient("대기", "대기사", "a@b.example.com", "https://x.example.com/cb", "VIEW_PRODUCT", null));
        assertThatThrownBy(() -> agents.issueKey(superA, pending)).hasMessageContaining("승인된 에이전트");
        assertThatThrownBy(() -> agents.register(superA, new AgentService.NewClient("x", "y", "z@z.example.com", "http://insecure", "VIEW_PRODUCT", null)))
                .hasMessageContaining("https://");
        // 최고 관리자만
        assertThatThrownBy(() -> agents.clients(cs)).hasMessageContaining("최고 관리자");
        // 목록이 실제로 열려요 (예전에 별칭 lines가 MySQL 예약어라 500이 났어요)
        assertThat(agents.clients(superA)).extracting(AgentService.ClientRow::clientCode).contains(code, pending);

        var key = agents.issueKey(superA, code);
        assertThat(key.apiKey()).startsWith("ak_live_");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM agent_api_key WHERE key_prefix = ? AND key_hash <> ?", Long.class, key.keyPrefix(), key.apiKey()))
                .isEqualTo(1);   // 원문은 저장 안 함

        // 키 없이 상품 조회는 돼요(익명), 키가 틀리면 401
        assertThat(call("GET", "/api/agent/products", null, null, null).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/api/agent/products", "ak_live_wrong", null, null).statusCode()).isEqualTo(401);
        String found = call("GET", "/api/agent/products?q=" + java.net.URLEncoder.encode("시험", "UTF-8"), key.apiKey(), null, null).body();
        assertThat(found).contains("\"items\"");

        // 회원 연결: 화면 정보 → 동의 → 돌아갈 주소에 갱신 토큰
        Member m = member();
        String info = m.b().get("/api/agent-connect/" + code + "?level=EDIT_CART&redirect_uri=https://helper.example.com/callback").body();
        assertThat(info).contains("쇼핑도우미").contains("주문·결제는 할 수 없어요");
        assertThat(m.b().get("/api/agent-connect/" + code + "?redirect_uri=https://evil.example.com/cb").body()).contains("등록된 돌아갈 주소와 달라요");
        var con = m.b().post("/api/agent-connect/" + code, "{\"level\":\"EDIT_CART\",\"days\":90,\"dailyLimit\":3,\"state\":\"s1\"}");
        assertThat(con.statusCode()).as(con.body()).isEqualTo(200);
        String redirect = field(con.body(), "redirectTo");
        assertThat(redirect).startsWith("https://helper.example.com/callback?refresh_token=rt_").endsWith("&state=s1");
        String refresh = redirect.replaceAll(".*refresh_token=([^&]+).*", "$1");
        assertThat(jdbc.queryForObject("SELECT change_type FROM member_agent_grant_history h JOIN member_agent_grant g USING (agent_grant_id) WHERE g.member_id = ?",
                String.class, m.id())).isEqualTo("AGENT_GRANT_CHANGE_TYPE.CONSENT");   // T24 이력

        // 갱신 토큰 → 접근 토큰
        String at = field(call("POST", "/api/agent/token", key.apiKey(), null, "{\"refreshToken\":\"" + refresh + "\"}").body(), "accessToken");
        assertThat(at).startsWith("at_");
        assertThat(call("GET", "/api/agent/cart", key.apiKey(), null, null).statusCode()).isEqualTo(401);   // 토큰 없이 장바구니 불가

        // 담기: 6개는 거절(1회 5개), 2개는 OK → 고객 장바구니에 "쇼핑도우미" 표시
        assertThat(call("POST", "/api/agent/cart/items", key.apiKey(), at, "{\"skuCode\":\"" + sku + "\",\"quantity\":6}").body())
                .contains("\"ok\":false").contains("QTY_LIMIT");
        assertThat(call("POST", "/api/agent/cart/items", key.apiKey(), at, "{\"skuCode\":\"" + sku + "\",\"quantity\":2}").body()).contains("\"ok\":true");
        assertThat(m.b().get("/api/cart").body()).contains("\"agentName\":\"쇼핑도우미\"").contains("\"quantity\":2");
        assertThat(call("GET", "/api/agent/cart", key.apiKey(), at, null).body()).contains(sku).contains("managedByYou");

        // 빼기 → 다시 담기 → 하루 한도 3회(담기 2회째)
        assertThat(call("POST", "/api/agent/cart/remove", key.apiKey(), at, "{\"skuCode\":\"" + sku + "\"}").body()).contains("\"ok\":true");
        assertThat(call("POST", "/api/agent/cart/items", key.apiKey(), at, "{\"skuCode\":\"" + sku + "\",\"quantity\":1}").body()).contains("\"ok\":true");

        // 고객이 빼면 7일 다시 담기 금지
        m.b().post("/api/cart/remove", "{\"skuCodes\":[\"" + sku + "\"]}");
        assertThat(call("POST", "/api/agent/cart/items", key.apiKey(), at, "{\"skuCode\":\"" + sku + "\",\"quantity\":1}").body()).contains("READD_BLOCKED");

        // 고객이 직접 담은 줄은 에이전트가 못 바꿔요
        jdbc.update("DELETE FROM agent_cart_change_log WHERE member_id = ? AND change_action_type = 'AGENT_CART_ACTION_TYPE.CUSTOMER_REMOVE'", m.id());
        m.b().post("/api/cart/items", "{\"skuCode\":\"" + sku + "\",\"quantity\":1}");
        assertThat(call("POST", "/api/agent/cart/items", key.apiKey(), at, "{\"skuCode\":\"" + sku + "\",\"quantity\":1}").body()).contains("CUSTOMER_MANAGED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM agent_cart_change_log WHERE member_id = ? AND change_action_type = 'AGENT_CART_ACTION_TYPE.ADD_REJECTED'",
                Long.class, m.id())).isEqualTo(3);

        // 회원이 철회하면 이미 받은 접근 토큰도 바로 거부
        long grantId = jdbc.queryForObject("SELECT agent_grant_id FROM member_agent_grant WHERE member_id = ?", Long.class, m.id());
        assertThat(m.b().get("/api/me/agents").body()).contains("쇼핑도우미").contains("EDIT_CART");
        Thread.sleep(5);
        assertThat(m.b().post("/api/me/agents/" + grantId + "/revoke", "{}").statusCode()).isEqualTo(200);
        assertThat(call("GET", "/api/agent/cart", key.apiKey(), at, null).statusCode()).isEqualTo(401);
        assertThat(call("POST", "/api/agent/token", key.apiKey(), null, "{\"refreshToken\":\"" + refresh + "\"}").statusCode()).isEqualTo(401);
    }

    @Test
    void 키를_교체하면_옛_키는_7일_함께_쓰고_무효로_하면_둘_다_막히고_정지하면_위임이_멈춘다() throws Exception {
        String code = register("VIEW_CART");
        var k1 = agents.issueKey(superA, code);
        var k2 = agents.issueKey(superA, code);
        assertThat(k2.oldKeyGraceUntil()).isEqualTo("7일");
        assertThat(call("GET", "/api/agent/products", k1.apiKey(), null, null).statusCode()).isEqualTo(200);   // 유예 중
        assertThat(call("GET", "/api/agent/products", k2.apiKey(), null, null).statusCode()).isEqualTo(200);

        // 장바구니 보기 단계 에이전트는 담기 단계로 연결할 수 없어요
        Member m = member();
        assertThat(m.b().get("/api/agent-connect/" + code + "?level=EDIT_CART").body()).contains("허용되지 않았어요");
        var con = m.b().post("/api/agent-connect/" + code, "{\"level\":\"VIEW_CART\"}");
        String refresh = field(con.body(), "redirectTo").replaceAll(".*refresh_token=([^&]+).*", "$1");
        String at = field(call("POST", "/api/agent/token", k2.apiKey(), null, "{\"refreshToken\":\"" + refresh + "\"}").body(), "accessToken");
        assertThat(call("GET", "/api/agent/cart", k2.apiKey(), at, null).statusCode()).isEqualTo(200);
        assertThat(call("POST", "/api/agent/cart/items", k2.apiKey(), at, "{\"skuCode\":\"" + sku + "\",\"quantity\":1}").statusCode()).isEqualTo(403);

        // 정지 → 위임 일시 정지(T24), 토큰 거부 / 재개 → 다시 사용
        agents.changeStatus(superA, code, "SUSPEND", "이용 약관 위반 조사");
        assertThat(jdbc.queryForObject("SELECT status FROM member_agent_grant WHERE member_id = ?", String.class, m.id())).isEqualTo("AGENT_GRANT_STATUS.PAUSED");
        assertThat(call("GET", "/api/agent/products", k2.apiKey(), null, null).statusCode()).isEqualTo(403);
        agents.changeStatus(superA, code, "RESUME", null);
        assertThat(jdbc.queryForObject("SELECT status FROM member_agent_grant WHERE member_id = ?", String.class, m.id())).isEqualTo("AGENT_GRANT_STATUS.ACTIVE");

        // 키 무효: 두 키 다 막혀요
        agents.revokeKeys(superA, code, "운영사 신고로 유출 의심");
        assertThat(call("GET", "/api/agent/products", k1.apiKey(), null, null).statusCode()).isEqualTo(401);
        assertThat(call("GET", "/api/agent/products", k2.apiKey(), null, null).statusCode()).isEqualTo(401);
        Map<String, Object> audit = jdbc.queryForMap("""
                SELECT COUNT(*) AS n FROM audit_log WHERE target_table = 'AUDIT_TARGET_TABLE.AGENT_CLIENT' AND change_reason LIKE '키 무효%'""");
        assertThat(((Number) audit.get("n")).longValue()).isPositive();

        // 해지 → 위임 철회
        agents.changeStatus(superA, code, "TERMINATE", "계약 종료");
        assertThat(jdbc.queryForObject("SELECT revoke_type FROM member_agent_grant WHERE member_id = ?", String.class, m.id()))
                .isEqualTo("AGENT_REVOKE_TYPE.AGENT_TERMINATED");
    }
}
