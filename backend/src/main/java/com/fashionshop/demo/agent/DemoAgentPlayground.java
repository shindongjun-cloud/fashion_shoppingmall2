package com.fashionshop.demo.agent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.agent.AgentService;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.demo.agent.AgentTools.Exchange;

/**
 * AI 에이전트 체험 (데모 전용, shop.demo.agent-playground.enabled=true 일 때만).
 *
 * 이 부품이 "바깥 에이전트 서비스" 역할을 해요:
 *  - 데모 에이전트를 처음 쓸 때 등록 → 승인 → API 키 발급 (기존 AgentService 그대로, 처리자 = 최고 관리자)
 *  - API 키는 서버 메모리에만 두고 브라우저에는 앞부분만 보여 줘요. 서버를 다시 켜면 새 키를 받아요(옛 키는 7일 유예)
 *  - 회원이 동의해서 받은 1회용 연결 코드 → (API 키로 바꿔) 갱신 토큰 → 접근 토큰을 회원마다 메모리에 들고, AgentTools로 공개 에이전트 API를 불러요
 */
@Service
public class DemoAgentPlayground {

    public static final String SERVICE_NAME = "SLOW ARCHIVE 쇼핑 도우미(데모)";
    public static final String REDIRECT_URI = "https://agent-demo.example.com/callback";

    private static final Pattern CODE = Pattern.compile("[?&]code=(ac_[A-Za-z0-9_-]+)");
    private static final Pattern REFRESH = Pattern.compile("\"refreshToken\"\\s*:\\s*\"(rt_[^\"]+)\"");
    private static final Pattern ACCESS = Pattern.compile("\"accessToken\"\\s*:\\s*\"(at_[^\"]+)\"");

    private final AgentService agents;
    private final AgentTools tools;
    private final JdbcClient jdbc;
    /** 테스트가 켜고 끌 수 있게 final이 아니에요 */
    private boolean enabled;

    private String clientCode;
    private String apiKey;
    private final Map<Long, Session> sessions = new ConcurrentHashMap<>();

    /** code = 아직 안 바꾼 1회용 연결 코드(바꾸면 null), refreshToken·accessToken = 바꾼 뒤 */
    record Session(String code, String refreshToken, String accessToken) {
    }

    public DemoAgentPlayground(AgentService agents, AgentTools tools, JdbcClient jdbc,
                               @Value("${shop.demo.agent-playground.enabled:false}") boolean enabled) {
        this.agents = agents;
        this.tools = tools;
        this.jdbc = jdbc;
        this.enabled = enabled;
    }

    public record Status(String clientCode, String serviceName, String redirectUri, String keyPrefix, boolean connected, boolean hasAccessToken) {
    }

    public Status status(long memberId) {
        ready();
        Session s = sessions.get(memberId);
        return new Status(clientCode, SERVICE_NAME, REDIRECT_URI, AgentTools.mask(apiKey, 12), s != null, s != null && s.accessToken() != null);
    }

    /**
     * 회원 동의 결과 받기. 실제 서비스라면 브라우저가 에이전트 주소(redirectTo)로 넘어가고 에이전트 서버가 1회용 연결 코드를 받아요.
     * 체험에서는 그 주소를 화면이 넘겨줘요. 코드는 ② 토큰 받기에서 API 키와 함께 갱신 토큰으로 바꿔요
     */
    public Status receive(long memberId, String redirectTo) {
        ready();
        Matcher m = CODE.matcher(redirectTo == null ? "" : redirectTo);
        if (redirectTo == null || !redirectTo.startsWith(REDIRECT_URI) || !m.find()) {
            throw new BusinessRuleException("데모 에이전트의 돌아갈 주소와 연결 코드가 아니에요");
        }
        sessions.put(memberId, new Session(m.group(1), null, null));
        return status(memberId);
    }

    public Exchange token(long memberId) {
        ready();
        Session s = sessions.get(memberId);
        if (s == null) throw new BusinessRuleException("먼저 ① 연결에 동의해 주세요");
        Exchange ex = s.refreshToken() == null ? tools.exchangeCode(apiKey, s.code()) : tools.token(apiKey, s.refreshToken());
        String body = ex.responseBody() == null ? "" : ex.responseBody();
        Matcher m = ACCESS.matcher(body);
        if (ex.status() == 200 && m.find()) {
            Matcher r = REFRESH.matcher(body);
            String refresh = r.find() ? r.group(1) : s.refreshToken();
            sessions.put(memberId, new Session(null, refresh, m.group(1)));
        }
        return maskAccess(ex);
    }

    /** 조회는 토큰이 없어도 돼요. 토큰을 받아 두었으면 같이 보내서, 관리자 요청 기록에서 이 회원의 방문으로 묶여요 */
    public Exchange searchProducts(long memberId, String query) {
        ready();
        return tools.searchProducts(apiKey, accessOrNull(memberId), query);
    }

    public Exchange productDetail(long memberId, String productCode) {
        ready();
        return tools.productDetail(apiKey, accessOrNull(memberId), productCode);
    }

    private String accessOrNull(long memberId) {
        Session s = sessions.get(memberId);
        return s == null ? null : s.accessToken();
    }

    public Exchange viewCart(long memberId) {
        return tools.viewCart(apiKey, access(memberId));
    }

    public Exchange addToCart(long memberId, String skuCode, int quantity) {
        return tools.addToCart(apiKey, access(memberId), skuCode, quantity);
    }

    public Exchange removeFromCart(long memberId, String skuCode) {
        return tools.removeFromCart(apiKey, access(memberId), skuCode);
    }

    /** 체험 처음부터 (에이전트가 들고 있던 토큰을 잊어요. 위임 자체는 내 정보에서 철회) */
    public void reset(long memberId) {
        ready();
        sessions.remove(memberId);
    }

    private String access(long memberId) {
        ready();
        Session s = sessions.get(memberId);
        if (s == null) throw new BusinessRuleException("먼저 ① 연결에 동의해 주세요");
        if (s.accessToken() == null) throw new BusinessRuleException("먼저 ② 접근 토큰을 받아 주세요");
        return s.accessToken();
    }

    /** 응답 본문의 접근 토큰·갱신 토큰도 앞부분만 보여 줘요 */
    private static Exchange maskAccess(Exchange ex) {
        String body = ex.responseBody() == null ? null : ex.responseBody()
                .replaceAll("(\"accessToken\"\\s*:\\s*\"at_[A-Za-z0-9_-]{8})[^\"]*", "$1…")
                .replaceAll("(\"refreshToken\"\\s*:\\s*\"rt_[A-Za-z0-9_-]{4})[^\"]*", "$1…");
        // 요청 본문의 1회용 연결 코드도 앞부분만 (이미 쓴 코드라도 원문은 안 보여 줘요)
        String req = ex.requestBody() == null ? null : ex.requestBody().replaceAll("(ac_[A-Za-z0-9_-]{4})[A-Za-z0-9_-]*", "$1…");
        return new Exchange(ex.method(), ex.path(), ex.requestHeaders(), req, ex.status(), body);
    }

    /** 꺼져 있으면 404. 처음 쓸 때 데모 에이전트를 준비해요(등록·승인·키) */
    private synchronized void ready() {
        if (!enabled) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (apiKey != null && keyStillActive()) return;
        ActiveAdmin admin = superAdmin();
        var row = jdbc.sql("SELECT client_code, status FROM agent_client WHERE service_name = ? ORDER BY agent_client_id DESC LIMIT 1")
                .param(SERVICE_NAME).query().listOfRows().stream().findFirst();
        String code;
        String status;
        if (row.isEmpty()) {
            code = agents.register(admin, new AgentService.NewClient(SERVICE_NAME, "데모 운영사", "agent-demo@example.com", REDIRECT_URI, "EDIT_CART", "BASIC"));
            status = "AGENT_CLIENT_STATUS.APPLIED";
        } else {
            code = (String) row.get().get("client_code");
            status = (String) row.get().get("status");
        }
        if ("AGENT_CLIENT_STATUS.APPLIED".equals(status)) {
            agents.approve(admin, code);
        } else if (!"AGENT_CLIENT_STATUS.APPROVED".equals(status)) {
            throw new BusinessRuleException("데모 에이전트가 정지·해지돼 있어요. 관리자 화면(AI 에이전트)에서 재개해 주세요");
        }
        clientCode = code;
        apiKey = agents.issueKey(admin, code).apiKey();
        sessions.clear();   // 새 키라 이전 토큰은 다시 받아요(위임은 그대로라 갱신 토큰은 계속 쓸 수 있어요)
    }

    private boolean keyStillActive() {
        return jdbc.sql("""
                SELECT COUNT(*) FROM agent_api_key k JOIN agent_client c ON c.agent_client_id = k.agent_client_id
                 WHERE c.client_code = ? AND k.key_prefix = ? AND k.status = 'API_KEY_STATUS.ACTIVE' AND k.expires_at > NOW(3)
                   AND c.status = 'AGENT_CLIENT_STATUS.APPROVED'""")
                .params(clientCode, apiKey.substring(0, 12)).query(Long.class).single() > 0;
    }

    private ActiveAdmin superAdmin() {
        Long id = jdbc.sql("""
                SELECT a.admin_id FROM admin a JOIN admin_role r ON r.role_id = a.role_id
                 WHERE a.status = 'ADMIN_STATUS.ACTIVE' AND r.role_code = 'SUPER' AND a.admin_type = 'ADMIN_TYPE.STAFF'
                 ORDER BY a.admin_id LIMIT 1""").query(Long.class).optional()
                .orElseThrow(() -> new BusinessRuleException("데모 에이전트를 등록할 최고 관리자가 없어요"));
        return new ActiveAdmin(id, 0, "SUPER", true, false, true, true);
    }
}
