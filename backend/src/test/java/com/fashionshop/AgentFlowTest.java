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
    @Autowired com.fashionshop.agent.AgentCartStatsService cartStats;
    @Autowired com.fashionshop.agent.AgentActivityService activity;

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

        // 회원 연결: 화면 정보(로그인 필요, 동의 표) → 동의 → 돌아갈 주소에는 1회용 연결 코드만 (보안 점검 2차 A1·A2)
        Member m = member();
        assertThat(new TestBrowser(port).get("/api/agent-connect/" + code).statusCode()).isEqualTo(401);
        String info = m.b().get("/api/agent-connect/" + code + "?level=EDIT_CART&redirect_uri=https://helper.example.com/callback").body();
        assertThat(info).contains("쇼핑도우미").contains("주문·결제는 할 수 없어요").contains("\"consentTicket\":\"ct_");
        assertThat(m.b().get("/api/agent-connect/" + code + "?redirect_uri=https://evil.example.com/cb").body()).contains("등록된 돌아갈 주소와 달라요");
        var con = m.b().post("/api/agent-connect/" + code, "{\"consentTicket\":\"" + field(info, "consentTicket") + "\",\"days\":90,\"dailyLimit\":3,\"state\":\"s1\"}");
        assertThat(con.statusCode()).as(con.body()).isEqualTo(200);
        String redirect = field(con.body(), "redirectTo");
        assertThat(redirect).startsWith("https://helper.example.com/callback?code=ac_").endsWith("&state=s1").doesNotContain("refresh_token").doesNotContain("rt_");
        String connectCode = redirect.replaceAll(".*[?&]code=([^&]+).*", "$1");
        assertThat(jdbc.queryForObject("SELECT change_type FROM member_agent_grant_history h JOIN member_agent_grant g USING (agent_grant_id) WHERE g.member_id = ?",
                String.class, m.id())).isEqualTo("AGENT_GRANT_CHANGE_TYPE.CONSENT");   // T24 이력

        // 연결 코드 → (API 키로만) 갱신 토큰 + 접근 토큰. 키 없이·다른 에이전트 키로는 안 되고, 한 번만 돼요
        assertThat(call("POST", "/api/agent/token", null, null, "{\"code\":\"" + connectCode + "\"}").statusCode()).isEqualTo(401);
        var exchanged = call("POST", "/api/agent/token", key.apiKey(), null, "{\"code\":\"" + connectCode + "\"}");
        assertThat(exchanged.statusCode()).as(exchanged.body()).isEqualTo(200);
        String refresh = field(exchanged.body(), "refreshToken");
        assertThat(refresh).startsWith("rt_");
        assertThat(field(exchanged.body(), "accessToken")).startsWith("at_");
        assertThat(call("POST", "/api/agent/token", key.apiKey(), null, "{\"code\":\"" + connectCode + "\"}").statusCode()).isEqualTo(401);   // 두 번째는 무효

        // 갱신 토큰 → 접근 토큰
        String at = field(call("POST", "/api/agent/token", key.apiKey(), null, "{\"refreshToken\":\"" + refresh + "\"}").body(), "accessToken");
        assertThat(at).startsWith("at_");
        assertThat(call("GET", "/api/agent/cart", key.apiKey(), null, null).statusCode()).isEqualTo(401);   // 토큰 없이 장바구니 불가

        // 담기 전에 토큰과 함께 상품을 봐요 (요청 기록에서 "본 뒤 담김"으로 이어져요)
        String viewed = jdbc.queryForObject("SELECT p.product_code FROM sku k JOIN product p ON p.product_id = k.product_id WHERE k.sku_code = ?", String.class, sku);
        assertThat(call("GET", "/api/agent/products/" + viewed, key.apiKey(), at, null).statusCode()).isEqualTo(200);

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

        // 장바구니 통계: 이 에이전트는 담기 2번(2개 + 1개), 거절 3번(수량 상한·다시 담기 금지·고객 관리), 사유별로 나와요
        var st = cartStats.stats(superA, null, null);
        var row = st.agents().stream().filter(x -> x.clientCode().equals(code)).findFirst().orElseThrow();
        assertThat(row.adds()).isEqualTo(2);
        assertThat(row.addedQty()).isEqualTo(3);
        assertThat(row.rejected()).isEqualTo(3);
        assertThat(row.members()).isEqualTo(1);
        assertThat(row.bought()).isZero();
        String pcode = jdbc.queryForObject("SELECT p.product_code FROM sku k JOIN product p ON p.product_id = k.product_id WHERE k.sku_code = ?", String.class, sku);
        assertThat(st.products()).anyMatch(p -> p.productCode().equals(pcode) && p.adds() >= 2);
        assertThat(st.reasons()).hasSizeGreaterThanOrEqualTo(3);
        assertThat(st.summary().adds()).isGreaterThanOrEqualTo(2);
        assertThatThrownBy(() -> cartStats.stats(cs, null, null)).hasMessageContaining("최고 관리자");
        assertThat(loggedInAdmin("SUPER").get("/api/admin/agents/cart-stats").statusCode()).isEqualTo(200);

        // 요청 기록(V39): 위 요청이 한 줄씩 남아요. 담기 5번 중 거절 3번, 토큰·토큰 함께 본 상품은 회원 연결(위임)로 묶여요
        assertThat(call("GET", "/api/agent/products/" + pcode, key.apiKey(), at, null).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/api/agent/products/NO-SUCH-CODE", key.apiKey(), null, null).statusCode()).isEqualTo(404);
        long clientId = jdbc.queryForObject("SELECT agent_client_id FROM agent_client WHERE client_code = ?", Long.class, code);
        long grant = jdbc.queryForObject("SELECT agent_grant_id FROM member_agent_grant WHERE member_id = ?", Long.class, m.id());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM agent_request_log WHERE agent_client_id = ? AND action_type = 'CART_ADD' AND sku_code = ? AND agent_grant_id = ?",
                Long.class, clientId, sku, grant)).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM agent_request_log WHERE agent_client_id = ? AND is_rejected", Long.class, clientId)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM agent_request_log WHERE agent_client_id = ? AND action_type = 'CART_REMOVE'", Long.class, clientId)).isEqualTo(1);
        // 토큰 요청 3번: 코드 교환(성공) · 같은 코드 다시(거절) · 갱신 토큰으로(성공). 성공한 2번은 모두 이 위임으로 묶여요
        assertThat(jdbc.queryForList("SELECT agent_grant_id FROM agent_request_log WHERE agent_client_id = ? AND action_type = 'TOKEN' AND status_code = 200 ORDER BY 1",
                Long.class, clientId)).containsExactly(grant, grant);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM agent_request_log WHERE agent_client_id = ? AND action_type = 'TOKEN' AND status_code = 401", Long.class, clientId))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM agent_request_log WHERE agent_client_id = ? AND action_type = 'PRODUCT' AND product_code = ? AND agent_grant_id = ?",
                Long.class, clientId, pcode, grant)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT status_code FROM agent_request_log WHERE agent_client_id = ? AND product_code = 'NO-SUCH-CODE'", Integer.class, clientId)).isEqualTo(404);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM agent_request_log WHERE agent_client_id = ? AND action_type = 'CART_VIEW' AND status_code = 401 AND agent_grant_id IS NULL",
                Long.class, clientId)).isEqualTo(1);   // 토큰 없이 장바구니 → 401도 남아요
        assertThat(jdbc.queryForObject("SELECT search_query FROM agent_request_log WHERE agent_client_id = ? AND action_type = 'SEARCH'", String.class, clientId)).isEqualTo("시험");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM agent_request_log WHERE agent_client_id IS NULL AND status_code = 401", Long.class)).isPositive();   // 틀린 키

        // 요청 기록 화면 데이터: 이 에이전트만 골라서
        var act = activity.activity(superA, 1, code);
        long rows = jdbc.queryForObject("SELECT COUNT(*) FROM agent_request_log WHERE agent_client_id = ?", Long.class, clientId);
        assertThat(act.summary().requests()).isEqualTo(rows);
        assertThat(act.summary().rejected()).isEqualTo(3);
        assertThat(act.summary().failures()).isEqualTo(3);   // 장바구니 401, 없는 상품 404, 같은 연결 코드 다시 쓰기 401
        assertThat(act.summary().addVisits()).isPositive();
        // 2번 봤고, 담기 전에 본 1번만 "본 뒤 담김" (담은 뒤에 본 건 안 세요)
        assertThat(act.products()).anyMatch(p -> p.productCode().equals(pcode) && p.views() == 2 && p.addedAfter() == 1);
        assertThat(act.visits()).anyMatch(v -> v.grantId() != null && v.grantId() == grant && v.added()
                && v.steps().stream().anyMatch(s -> "TOKEN".equals(s.action())) && v.steps().stream().filter(s -> s.staySec() == null).count() == 1);
        assertThat(act.demoRows()).isZero();
        // 방문 결과: 토큰 없이 검색으로 시작한 방문은 거기서 안 담았지만, 같은 에이전트가 회원 연결로 담아서 "이어서 담음"
        assertThat(act.visits()).anyMatch(v -> v.grantId() == null && "SEARCH".equals(v.entry()) && "ADDED_LATER".equals(v.outcome()));
        assertThat(act.visits()).anyMatch(v -> v.grantId() != null && v.grantId() == grant && "ADDED".equals(v.outcome()));
        var allRow = act.outcomes().get(act.outcomes().size() - 1);
        assertThat(allRow.entry()).isEqualTo("ALL");
        assertThat(allRow.visits()).isEqualTo(act.summary().visits());
        assertThat(allRow.added()).isEqualTo(act.summary().addVisits());   // "이 방문에서 담음" = KPI 담기까지 간 방문
        assertThat(allRow.added() + allRow.addedLater() + allRow.viewedLeft() + allRow.searchLeft() + allRow.other()).isEqualTo(allRow.visits());

        // 방문 결과 분류를 정해 둔 기록으로 확인 (다른 에이전트, 몇 시간 전)
        String code2 = register("VIEW_PRODUCT");
        long client2 = jdbc.queryForObject("SELECT agent_client_id FROM agent_client WHERE client_code = ?", Long.class, code2);
        String ins = "INSERT INTO agent_request_log (agent_client_id, agent_grant_id, action_type, product_code, sku_code, search_query, status_code, duration_ms, requested_at, created_by)"
                + " VALUES (?, ?, ?, ?, ?, ?, 200, 5, NOW(3) - INTERVAL ? MINUTE, 'agent-api')";
        jdbc.update(ins, client2, null, "SEARCH", null, null, "없는코트", 300);    // 검색만 하고 떠남
        jdbc.update(ins, client2, null, "SEARCH", null, null, "코트", 200);        // 보고 떠남
        jdbc.update(ins, client2, null, "PRODUCT", pcode, null, null, 199);
        jdbc.update(ins, client2, null, "PRODUCT", pcode, null, null, 100);       // 상품으로 바로 → 15분 뒤 회원 연결로 담음
        jdbc.update(ins, client2, grant, "CART_ADD", null, sku, null, 85);        // 장바구니부터, 이 방문에서 담음
        jdbc.update(ins, client2, null, "TOKEN", null, null, null, 50);           // 토큰만 (기타)
        var act2 = activity.activity(superA, 7, code2);
        var oc = act2.outcomes().stream().collect(java.util.stream.Collectors.toMap(com.fashionshop.agent.AgentActivityService.OutcomeRow::entry, o -> o));
        assertThat(oc.get("SEARCH")).extracting("visits", "searchLeft", "viewedLeft").containsExactly(2L, 1L, 1L);
        assertThat(oc.get("PRODUCT")).extracting("visits", "addedLater").containsExactly(1L, 1L);
        assertThat(oc.get("CART")).extracting("visits", "added").containsExactly(1L, 1L);
        assertThat(oc.get("OTHER")).extracting("visits", "other").containsExactly(1L, 1L);
        assertThat(oc.get("ALL").visits()).isEqualTo(5);
        assertThat(act2.leftSearches()).extracting(com.fashionshop.agent.AgentActivityService.SearchRow::query).containsExactly("없는코트");
        jdbc.update("DELETE FROM agent_request_log WHERE agent_client_id = ?", client2);

        assertThatThrownBy(() -> activity.activity(cs, 1, null)).hasMessageContaining("최고 관리자");
        assertThatThrownBy(() -> activity.activity(superA, 90, null)).hasMessageContaining("1일·7일·30일");
        assertThat(loggedInAdmin("SUPER").get("/api/admin/agents/activity?days=7").statusCode()).isEqualTo(200);

        // 30일 지난 기록은 정리돼요 (최근 기록은 그대로)
        jdbc.update("INSERT INTO agent_request_log (agent_client_id, action_type, status_code, duration_ms, requested_at, created_by) VALUES (?, 'SEARCH', 200, 5, NOW(3) - INTERVAL 31 DAY, 'test')", clientId);
        assertThat(activity.purge(30)).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM agent_request_log WHERE created_by = 'test'", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM agent_request_log WHERE agent_client_id = ?", Long.class, clientId)).isEqualTo(rows);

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
        String info = m.b().get("/api/agent-connect/" + code + "?level=VIEW_CART").body();
        var con = m.b().post("/api/agent-connect/" + code, "{\"consentTicket\":\"" + field(info, "consentTicket") + "\"}");
        String connectCode = field(con.body(), "redirectTo").replaceAll(".*[?&]code=([^&]+).*", "$1");
        String at = field(call("POST", "/api/agent/token", k2.apiKey(), null, "{\"code\":\"" + connectCode + "\"}").body(), "accessToken");
        assertThat(call("GET", "/api/agent/cart", k2.apiKey(), at, null).statusCode()).isEqualTo(200);
        assertThat(call("POST", "/api/agent/cart/items", k2.apiKey(), at, "{\"skuCode\":\"" + sku + "\",\"quantity\":1}").statusCode()).isEqualTo(403);

        // 정지 → 위임 일시 정지(T24), 토큰 거부 / 재개 → 다시 사용
        agents.changeStatus(superA, code, "SUSPEND", "이용 약관 위반 조사");
        assertThat(jdbc.queryForObject("""
                SELECT related_target_text FROM member_notification WHERE customer_id = ? AND notification_type = 'NOTIFICATION_TYPE.AGENT_SUSPENDED'""",
                String.class, m.id())).endsWith("정지").contains(code);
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

    @Test
    void 동의_화면에서_본_단계만_발급되고_동의_표는_그_회원이_한_번만_쓴다() throws Exception {
        String code = register("EDIT_CART");
        Member m = member();
        Member other = member();
        // 화면은 "장바구니 보기"였는데 본문에 EDIT_CART를 넣으면 거절 (보안 점검 2차 A2)
        String info = m.b().get("/api/agent-connect/" + code + "?level=VIEW_CART").body();
        String ticket = field(info, "consentTicket");
        assertThat(m.b().post("/api/agent-connect/" + code, "{\"consentTicket\":\"" + ticket + "\",\"level\":\"EDIT_CART\"}").body()).contains("동의 화면에서 본 단계와 달라요");
        // 동의 표 없이, 남의 동의 표로는 안 돼요
        String info2 = m.b().get("/api/agent-connect/" + code + "?level=VIEW_CART").body();
        assertThat(m.b().post("/api/agent-connect/" + code, "{\"level\":\"VIEW_CART\"}").body()).contains("동의 화면이 오래됐어요");
        assertThat(other.b().post("/api/agent-connect/" + code, "{\"consentTicket\":\"" + field(info2, "consentTicket") + "\"}").body()).contains("동의 화면이 오래됐어요");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM member_agent_grant WHERE member_id IN (?, ?)", Long.class, m.id(), other.id())).isZero();
        // 화면에서 본 대로(본문 단계 없이) 보내면 보기 단계로만 발급
        String info3 = m.b().get("/api/agent-connect/" + code + "?level=VIEW_CART").body();
        var ok = m.b().post("/api/agent-connect/" + code, "{\"consentTicket\":\"" + field(info3, "consentTicket") + "\"}");
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT grant_level_type FROM member_agent_grant WHERE member_id = ?", String.class, m.id())).isEqualTo("AGENT_LEVEL.VIEW_CART");
        // 같은 동의 표는 다시 못 써요
        assertThat(m.b().post("/api/agent-connect/" + code, "{\"consentTicket\":\"" + field(info3, "consentTicket") + "\"}").body()).contains("동의 화면이 오래됐어요");
    }
}
