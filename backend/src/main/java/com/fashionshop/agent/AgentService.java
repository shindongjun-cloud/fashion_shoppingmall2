package com.fashionshop.agent;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.cart.CartService;
import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.product.catalog.ProductCatalogService;

/**
 * AI 에이전트 (축소 설계 09-agent): 에이전트가 할 수 있는 일은 상품 조회 < 장바구니 보기 < 장바구니 담기·빼기 3단계뿐(주문·결제 없음).
 *
 * - 관리자: 에이전트 등록(신청) → 승인(이용 약관) → API 키 발급(원문은 한 번만, 교체 때 옛 키 7일 유예) → 허용 단계·정지·해지
 * - 회원: 연결 화면에서 단계·기간을 보고 동의 → 갱신 토큰을 에이전트 주소로 돌려보내요. 내 정보에서 목록·철회
 * - 에이전트 API: X-Agent-Key(키) + Bearer 접근 토큰(1시간, 서버 비밀키 서명, 저장 안 함). 철회·정지 때 "토큰 무효 기준"으로 바로 막아요
 * - 담기 규칙: 1회 5개, 하루 한도(위임마다 1~30회), 100종, 고객이 고친 줄은 손대지 않음, 고객이 뺀 상품은 7일 다시 담기 금지 → 모두 변경 기록
 */
@Service
public class AgentService {

    public static final String ROLES = com.fashionshop.admin.AdminPermissions.AGENT_MANAGE;
    public static final int ADD_MAX_QTY = 5;
    public static final int GRANT_DEFAULT_DAYS = 90;
    public static final int GRANT_MAX_DAYS = 365;
    public static final int KEY_GRACE_DAYS = 7;
    public static final int READD_BLOCK_DAYS = 7;
    public static final int ACCESS_TOKEN_SECONDS = 3600;
    public static final int ANON_PER_MINUTE = 30;
    public static final List<String> LEVELS = List.of("VIEW_PRODUCT", "VIEW_CART", "EDIT_CART");

    private final JdbcClient jdbc;
    private final CryptoService crypto;
    private final DbSession session;
    private final CartService cart;
    private final ProductCatalogService catalog;
    private final SecureRandom random = new SecureRandom();
    private com.fashionshop.customer.MemberNotifier notifier;

    /** 정지·해지 알림 (회원 알림). 생성자를 바꾸지 않으려고 setter로 받아요 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setNotifier(com.fashionshop.customer.MemberNotifier notifier) {
        this.notifier = notifier;
    }

    /** 이 에이전트에 위임 중(사용·일시 정지)인 회원 모두에게 "정지·해지" 알림을 대기로 남겨요 */
    private void noticeMembers(long clientId, String what, String by) {
        if (notifier == null) return;
        var r = jdbc.sql("SELECT service_name, client_code FROM agent_client WHERE agent_client_id = ?").param(clientId).query().singleRow();
        String related = "AI 에이전트 '" + r.get("service_name") + "'(" + r.get("client_code") + ") " + what;
        for (long m : jdbc.sql("""
                SELECT DISTINCT member_id FROM member_agent_grant
                 WHERE agent_client_id = ? AND status IN ('AGENT_GRANT_STATUS.ACTIVE', 'AGENT_GRANT_STATUS.PAUSED')""").param(clientId).query(Long.class).list())
            notifier.record(m, "AGENT_SUSPENDED", null, null, related, by);
    }
    /** 분당 요청 수 (키 또는 IP → [분, 횟수]). 서버 1대 기준. 여러 대면 Redis 같은 공용 캐시로 바꿔요 */
    private final Map<String, long[]> rate = new ConcurrentHashMap<>();

    // ---- 연결 동의 보안 (2026-12-24 외부 보안 점검 2차 A1·A2). 서버 메모리에만 있어서 다시 켜면 사라져요(다시 동의하면 돼요)
    /** 동의 화면 표: 화면에 보여 준 단계·문구를 이 회원·이 에이전트에 묶어 둬요. 동의할 때는 이 표의 단계만 발급해요 (A2) */
    record ConsentTicket(long memberId, String clientCode, String level, long expiresAtMs) {
    }

    /** 1회용 연결 코드: 돌아갈 주소에는 이것만 붙고, 에이전트 서버가 API 키와 함께 바꿔 가야 갱신 토큰을 받아요 (A1, OAuth 인가 코드 방식) */
    record PendingCode(long clientId, String refreshToken, long expiresAtMs) {
    }

    static final long CONSENT_TICKET_MS = 10 * 60_000L;
    static final long CONNECT_CODE_MS = 5 * 60_000L;
    private final Map<String, ConsentTicket> consentTickets = new ConcurrentHashMap<>();
    private final Map<String, PendingCode> connectCodes = new ConcurrentHashMap<>();

    public AgentService(JdbcClient jdbc, CryptoService crypto, DbSession session, CartService cart, ProductCatalogService catalog) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.session = session;
        this.cart = cart;
        this.catalog = catalog;
    }

    static int level(String code) {
        return LEVELS.indexOf(code.replace("AGENT_LEVEL.", "")) + 1;
    }

    // ================================================================ 관리자

    public record ClientRow(String clientCode, String serviceName, String operatorName, String operatorEmail, String redirectUri, String tier,
                            String allowedLevel, String status, String suspendReason, LocalDateTime approvedAt, String keyPrefix,
                            LocalDateTime keyExpiresAt, int rotatingKeys, long activeGrants, long agentCartLines) {
    }

    @Transactional(readOnly = true)
    public List<ClientRow> clients(ActiveAdmin admin) {
        require(admin);
        return jdbc.sql("""
                SELECT c.client_code, c.service_name, c.operator_name, c.operator_contact_email, c.redirect_uri, c.rate_tier_type, c.allowed_level_type,
                       c.status, c.suspend_reason, c.approved_at,
                       (SELECT k.key_prefix FROM agent_api_key k WHERE k.agent_client_id = c.agent_client_id AND k.status = 'API_KEY_STATUS.ACTIVE') AS key_prefix,
                       (SELECT k.expires_at FROM agent_api_key k WHERE k.agent_client_id = c.agent_client_id AND k.status = 'API_KEY_STATUS.ACTIVE') AS key_exp,
                       (SELECT COUNT(*) FROM agent_api_key k WHERE k.agent_client_id = c.agent_client_id AND k.status = 'API_KEY_STATUS.ROTATING'
                           AND k.grace_until_at > NOW(3)) AS rotating,
                       (SELECT COUNT(*) FROM member_agent_grant g WHERE g.agent_client_id = c.agent_client_id AND g.status = 'AGENT_GRANT_STATUS.ACTIVE') AS grants,
                       (SELECT COUNT(*) FROM cart_item ci JOIN member_agent_grant g ON g.agent_grant_id = ci.first_agent_grant_id
                         WHERE g.agent_client_id = c.agent_client_id AND ci.is_agent_managed = 1) AS cart_lines
                  FROM agent_client c ORDER BY c.agent_client_id DESC""")
                .query((rs, i) -> new ClientRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        code(rs.getString(6)), code(rs.getString(7)), code(rs.getString(8)), rs.getString(9), ts(rs.getTimestamp(10)),
                        rs.getString(11), ts(rs.getTimestamp(12)), rs.getInt(13), rs.getLong(14), rs.getLong(15)))
                .list();
    }

    public record NewClient(String serviceName, String operatorName, String operatorEmail, String redirectUri, String allowedLevel, String tier) {
    }

    @Transactional
    public String register(ActiveAdmin admin, NewClient f) {
        String by = actor(admin);
        List<String> problems = new java.util.ArrayList<>();
        if (blank(f.serviceName()) || f.serviceName().length() > 100) problems.add("서비스 이름을 적어 주세요(100자까지)");
        if (blank(f.operatorName())) problems.add("운영사 이름을 적어 주세요");
        if (blank(f.operatorEmail()) || !f.operatorEmail().matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) problems.add("운영사 연락 이메일 형식이 아니에요(회사 대표 주소)");
        if (blank(f.redirectUri()) || !f.redirectUri().startsWith("https://") || f.redirectUri().length() > 500) problems.add("돌아갈 주소는 https://로 시작해야 해요 (AG-07)");
        String lv = f.allowedLevel() == null ? "VIEW_PRODUCT" : f.allowedLevel();
        if (!LEVELS.contains(lv)) problems.add("허용 단계를 골라 주세요");
        String tier = "PARTNER".equals(f.tier()) ? "PARTNER" : "BASIC";
        if (!problems.isEmpty()) throw new BusinessRuleException(problems);
        int next = jdbc.sql("SELECT IFNULL(MAX(CAST(SUBSTRING(client_code, 5) AS UNSIGNED)), 0) + 1 FROM agent_client").query(Integer.class).single();
        String code = String.format("AGT-%04d", next);
        session.set(DbSession.AUDIT_REASON, "에이전트 등록");
        jdbc.sql("""
                INSERT INTO agent_client (client_code, service_name, operator_name, operator_contact_email, rate_tier_type, redirect_uri, allowed_level_type,
                                          created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(code, f.serviceName().strip(), f.operatorName().strip(), f.operatorEmail().strip(), "AGENT_RATE_TIER." + tier,
                        f.redirectUri().strip(), "AGENT_LEVEL." + lv, by, by)
                .update();
        return code;
    }

    /** 승인: 운영사가 지금 에이전트 이용 약관에 동의했음을 확인하고 승인 (AG-05) */
    @Transactional
    public void approve(ActiveAdmin admin, String clientCode) {
        String by = actor(admin);
        var c = lockClient(clientCode);
        if (!"AGENT_CLIENT_STATUS.APPLIED".equals(c.get("status"))) throw new BusinessRuleException("신청 상태인 에이전트만 승인할 수 있어요");
        long termsId = jdbc.sql("""
                SELECT terms_id FROM terms WHERE terms_type = 'TERMS_TYPE.AGENT' AND status = 'TERMS_STATUS.FINAL' AND start_at <= NOW(3)
                 ORDER BY start_at DESC LIMIT 1""").query(Long.class).optional()
                .orElseThrow(() -> new BusinessRuleException("에이전트 이용 약관이 없어요"));
        session.set(DbSession.AUDIT_REASON, "에이전트 승인");
        jdbc.sql("""
                UPDATE agent_client SET status = 'AGENT_CLIENT_STATUS.APPROVED', terms_id = ?, terms_agreed_at = NOW(3), approved_by_id = ?, approved_at = NOW(3),
                       updated_by = ? WHERE agent_client_id = ?""").params(termsId, admin.adminId(), by, c.get("agent_client_id")).update();
    }

    public record IssuedKey(String apiKey, String keyPrefix, LocalDateTime expiresAt, String oldKeyGraceUntil) {
    }

    /** 키 발급·교체: 원문은 이 응답에서 한 번만 보여 줘요. 쓰던 키는 7일 동안 함께 써요(교체 유예) */
    @Transactional
    public IssuedKey issueKey(ActiveAdmin admin, String clientCode) {
        String by = actor(admin);
        var c = lockClient(clientCode);
        if (!"AGENT_CLIENT_STATUS.APPROVED".equals(c.get("status"))) throw new BusinessRuleException("승인된 에이전트에만 키를 발급해요 (AG-13)");
        long id = ((Number) c.get("agent_client_id")).longValue();
        int rotated = jdbc.sql("""
                UPDATE agent_api_key SET status = 'API_KEY_STATUS.ROTATING', grace_until_at = NOW(3) + INTERVAL %d DAY, updated_by = ?
                 WHERE agent_client_id = ? AND status = 'API_KEY_STATUS.ACTIVE'""".formatted(KEY_GRACE_DAYS)).params(by, id).update();
        byte[] b = new byte[24];
        random.nextBytes(b);
        String key = "ak_live_" + Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        LocalDateTime now = jdbc.sql("SELECT NOW(3)").query(LocalDateTime.class).single();
        int seq = jdbc.sql("SELECT IFNULL(MAX(api_key_seq), 0) + 1 FROM agent_api_key WHERE agent_client_id = ?").param(id).query(Integer.class).single();
        jdbc.sql("""
                INSERT INTO agent_api_key (agent_client_id, api_key_seq, key_hash, key_prefix, expires_at, created_at, created_by, updated_by)
                VALUES (?, ?, ?, ?, ? + INTERVAL 1 YEAR, ?, ?, ?)""")
                .params(id, seq, keyHash(key), key.substring(0, 12), now, now, by, by).update();
        return new IssuedKey(key, key.substring(0, 12), now.plusYears(1), rotated > 0 ? KEY_GRACE_DAYS + "일" : null);
    }

    /** 키 모두 무효(유출 의심): 사용·유예 키를 무효로, 이미 나간 접근 토큰도 거부 */
    @Transactional
    public void revokeKeys(ActiveAdmin admin, String clientCode, String reason) {
        String by = actor(admin);
        String why = reason(reason, "무효 사유");
        var c = lockClient(clientCode);
        long id = ((Number) c.get("agent_client_id")).longValue();
        jdbc.sql("""
                UPDATE agent_api_key SET status = 'API_KEY_STATUS.REVOKED', revoked_at = NOW(3), revoked_by_admin_id = ?, revoke_reason = ?, updated_by = ?
                 WHERE agent_client_id = ? AND status IN ('API_KEY_STATUS.ACTIVE', 'API_KEY_STATUS.ROTATING')""").params(admin.adminId(), why, by, id).update();
        session.set(DbSession.AUDIT_REASON, "키 무효: " + why);
        jdbc.sql("UPDATE agent_client SET tokens_invalid_before_at = NOW(3), updated_by = ? WHERE agent_client_id = ?").params(by, id).update();
    }

    /** 허용 단계 바꾸기: 낮추면 T24가 위임을 낮추거나(장바구니 보기까지) 철회해요 */
    @Transactional
    public void setLevel(ActiveAdmin admin, String clientCode, String lv) {
        String by = actor(admin);
        if (!LEVELS.contains(lv)) throw new BusinessRuleException("허용 단계를 골라 주세요");
        var c = lockClient(clientCode);
        session.set(DbSession.AUDIT_REASON, "허용 단계 변경");
        jdbc.sql("UPDATE agent_client SET allowed_level_type = ?, updated_by = ? WHERE agent_client_id = ?")
                .params("AGENT_LEVEL." + lv, by, c.get("agent_client_id")).update();
    }

    /** 정지(위임 일시 정지) / 재개 / 해지(위임 철회·키 무효). 정지·해지는 사유 필수 (AG-06) */
    @Transactional
    public void changeStatus(ActiveAdmin admin, String clientCode, String action, String reason) {
        String by = actor(admin);
        var c = lockClient(clientCode);
        long id = ((Number) c.get("agent_client_id")).longValue();
        String st = (String) c.get("status");
        switch (action) {
            case "SUSPEND" -> {
                if (!"AGENT_CLIENT_STATUS.APPROVED".equals(st)) throw new BusinessRuleException("승인된 에이전트만 정지할 수 있어요");
                String why = reason(reason, "정지 사유");
                session.set(DbSession.AUDIT_REASON, "정지: " + why);
                noticeMembers(id, "정지", by);
                jdbc.sql("""
                        UPDATE agent_client SET status = 'AGENT_CLIENT_STATUS.SUSPENDED', suspend_reason = ?, tokens_invalid_before_at = NOW(3), updated_by = ?
                         WHERE agent_client_id = ?""").params(why, by, id).update();
            }
            case "RESUME" -> {
                if (!"AGENT_CLIENT_STATUS.SUSPENDED".equals(st)) throw new BusinessRuleException("정지된 에이전트만 재개할 수 있어요");
                if (((Number) c.get("block_count")).intValue() >= 3) throw new BusinessRuleException("반복 차단 3회로 정지된 에이전트는 다시 열 수 없어요 (AG-45)");
                session.set(DbSession.AUDIT_REASON, "재개");
                jdbc.sql("UPDATE agent_client SET status = 'AGENT_CLIENT_STATUS.APPROVED', suspend_reason = NULL, updated_by = ? WHERE agent_client_id = ?")
                        .params(by, id).update();
            }
            case "TERMINATE" -> {
                if ("AGENT_CLIENT_STATUS.TERMINATED".equals(st)) throw new BusinessRuleException("이미 해지된 에이전트예요");
                String why = reason(reason, "해지 사유");
                jdbc.sql("""
                        UPDATE agent_api_key SET status = 'API_KEY_STATUS.REVOKED', revoked_at = NOW(3), revoked_by_admin_id = ?, revoke_reason = ?, updated_by = ?
                         WHERE agent_client_id = ? AND status IN ('API_KEY_STATUS.ACTIVE', 'API_KEY_STATUS.ROTATING')""")
                        .params(admin.adminId(), "해지: " + why, by, id).update();
                session.set(DbSession.AUDIT_REASON, "해지: " + why);
                if ("AGENT_CLIENT_STATUS.APPLIED".equals(st)) {
                    // 신청만 하고 승인 전: 승인 칸 없이 해지할 수 없어서(CHECK) 기록만 남기고 지워요
                    jdbc.sql("DELETE FROM agent_client WHERE agent_client_id = ?").param(id).update();
                } else {
                    noticeMembers(id, "해지", by);
                    jdbc.sql("""
                            UPDATE agent_client SET status = 'AGENT_CLIENT_STATUS.TERMINATED', suspend_reason = ?, tokens_invalid_before_at = NOW(3), updated_by = ?
                             WHERE agent_client_id = ?""").params(why, by, id).update();
                }
            }
            default -> throw new BusinessRuleException("알 수 없는 처리예요");
        }
    }

    private Map<String, Object> lockClient(String clientCode) {
        return jdbc.sql("SELECT agent_client_id, status, allowed_level_type, block_count FROM agent_client WHERE client_code = ? FOR UPDATE")
                .param(clientCode).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("에이전트를 찾을 수 없어요"));
    }

    // ================================================================ 회원: 연결(위임)·목록·철회

    public record ConnectInfo(String clientCode, String serviceName, String operatorName, String level, String levelName, String consentText,
                              int days, String redirectUri, String consentTicket) {
    }

    /** 연결 화면(로그인한 회원): 정보 + 동의 표. 동의할 때 이 표를 보내야 하고, 표에 적힌 단계만 발급해요 */
    public ConnectInfo consentScreen(long memberId, String clientCode, String requestedLevel, String redirectUri) {
        ConnectInfo info = connectInfo(clientCode, requestedLevel, redirectUri);
        long now = System.currentTimeMillis();
        if (consentTickets.size() > 10_000) consentTickets.values().removeIf(t -> t.expiresAtMs() < now);
        String ticket = "ct_" + token(24);
        consentTickets.put(ticket, new ConsentTicket(memberId, clientCode, info.level(), now + CONSENT_TICKET_MS));
        return new ConnectInfo(info.clientCode(), info.serviceName(), info.operatorName(), info.level(), info.levelName(), info.consentText(),
                info.days(), info.redirectUri(), ticket);
    }

    /** 연결 화면: 에이전트가 요청한 단계(허용 단계 이하, 장바구니 보기 이상)와 동의 문구 */
    @Transactional(readOnly = true)
    public ConnectInfo connectInfo(String clientCode, String requestedLevel, String redirectUri) {
        var c = jdbc.sql("SELECT service_name, operator_name, allowed_level_type, status, redirect_uri FROM agent_client WHERE client_code = ?")
                .param(clientCode).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("등록되지 않은 에이전트예요"));
        if (!"AGENT_CLIENT_STATUS.APPROVED".equals(c.get("status"))) throw new BusinessRuleException("지금은 연결할 수 없는 에이전트예요");
        if (redirectUri != null && !redirectUri.isBlank() && !redirectUri.equals(c.get("redirect_uri"))) {
            throw new BusinessRuleException("등록된 돌아갈 주소와 달라요. 에이전트 운영사에 문의해 주세요 (AG-07)");
        }
        String lv = requestedLevel == null || requestedLevel.isBlank() ? "VIEW_CART" : requestedLevel;
        if (!"VIEW_CART".equals(lv) && !"EDIT_CART".equals(lv)) throw new BusinessRuleException("맡길 수 있는 단계는 장바구니 보기, 장바구니 담기·빼기예요");
        if (level(lv) > level((String) c.get("allowed_level_type"))) throw new BusinessRuleException("이 에이전트는 그 단계까지 허용되지 않았어요");
        String name = (String) c.get("service_name");
        String text = consentText(name, lv);
        return new ConnectInfo(clientCode, name, (String) c.get("operator_name"), lv, "EDIT_CART".equals(lv) ? "장바구니 담기·빼기" : "장바구니 보기",
                text, GRANT_DEFAULT_DAYS, (String) c.get("redirect_uri"), null);
    }

    static String consentText(String serviceName, String lv) {
        return "EDIT_CART".equals(lv)
                ? serviceName + "가 내 장바구니를 보고, 상품을 담거나(한 번에 5개, 하루 정해진 횟수까지) 자기가 담은 상품을 뺄 수 있어요. "
                        + "내가 직접 고친 상품은 바꾸지 못하고, 주문·결제는 할 수 없어요. 내 정보에서 언제든 철회할 수 있어요."
                : serviceName + "가 내 장바구니에 담긴 상품과 수량을 볼 수 있어요. 담기·빼기·주문·결제는 할 수 없어요. 내 정보에서 언제든 철회할 수 있어요.";
    }

    public record Connected(String redirectTo) {
    }

    /**
     * 동의: 위임을 만들고(같은 에이전트의 살아 있는 위임은 "재연결"로 철회) 1회용 연결 코드를 돌아갈 주소에 붙여 보내요.
     * - 단계는 요청 본문이 아니라 동의 표(화면에 보여 준 것)에서 가져와요. 본문 단계가 다르면 거절 (A2)
     * - 갱신 토큰은 주소에 싣지 않아요: 주소는 브라우저 기록·Referer·로그에 남아서요. 에이전트가 코드 + API 키로 /api/agent/token에서 바꿔 가요 (A1)
     */
    @Transactional
    public Connected connect(long memberId, String clientCode, String ticket, String bodyLevel, int days, int dailyLimit, String state) {
        ConsentTicket t = ticket == null ? null : consentTickets.remove(ticket);
        if (t == null || t.memberId() != memberId || !t.clientCode().equals(clientCode) || t.expiresAtMs() < System.currentTimeMillis()) {
            throw new BusinessRuleException("동의 화면이 오래됐어요. 연결 화면을 새로 열어 주세요");
        }
        if (bodyLevel != null && !bodyLevel.isBlank() && !bodyLevel.equals(t.level())) {
            throw new BusinessRuleException("동의 화면에서 본 단계와 달라요. 연결 화면을 새로 열어 주세요");
        }
        ConnectInfo info = connectInfo(clientCode, t.level(), null);   // 그 사이 에이전트가 정지·단계 하향됐는지 다시 확인
        String mst = jdbc.sql("SELECT status FROM member WHERE member_id = ? FOR UPDATE").param(memberId).query(String.class).single();
        if (!"MEMBER_STATUS.ACTIVE".equals(mst)) throw new BusinessRuleException("정상 상태 회원만 에이전트를 연결할 수 있어요");
        int d = Math.clamp(days, 1, GRANT_MAX_DAYS);
        int limit = Math.clamp(dailyLimit, 1, 30);
        long clientId = jdbc.sql("SELECT agent_client_id FROM agent_client WHERE client_code = ?").param(clientCode).query(Long.class).single();
        String by = "CUSTOMER:" + memberId;
        session.set(DbSession.GRANT_REASON, "재연결");
        jdbc.sql("""
                UPDATE member_agent_grant SET status = 'AGENT_GRANT_STATUS.REVOKED', revoked_at = NOW(3), revoke_type = 'AGENT_REVOKE_TYPE.RECONNECT', updated_by = ?
                 WHERE member_id = ? AND agent_client_id = ? AND status IN ('AGENT_GRANT_STATUS.ACTIVE', 'AGENT_GRANT_STATUS.PAUSED')""")
                .params(by, memberId, clientId).update();
        session.set(DbSession.GRANT_REASON, null);
        String refresh = "rt_" + token(32);
        jdbc.sql("""
                INSERT INTO member_agent_grant (member_id, agent_client_id, refresh_token_hash, grant_level_type, level_consented_at, consent_text_snapshot,
                                                expires_at, daily_cart_limit, created_by, updated_by)
                VALUES (?, ?, ?, ?, NOW(3), ?, NOW(3) + INTERVAL ? DAY, ?, ?, ?)""")
                .params(memberId, clientId, crypto.hash("agent-rt:" + refresh), "AGENT_LEVEL." + info.level(), info.consentText(), d, limit, by, by)
                .update();
        long now = System.currentTimeMillis();
        if (connectCodes.size() > 10_000) connectCodes.values().removeIf(c -> c.expiresAtMs() < now);
        String code = "ac_" + token(32);
        connectCodes.put(crypto.hash("agent-ac:" + code), new PendingCode(clientId, refresh, now + CONNECT_CODE_MS));
        String sep = info.redirectUri().contains("?") ? "&" : "?";
        String st = state == null ? "" : "&state=" + java.net.URLEncoder.encode(state, StandardCharsets.UTF_8);
        return new Connected(info.redirectUri() + sep + "code=" + code + st);
    }

    /** 1회용 연결 코드 → 갱신 토큰 (그 에이전트의 API 키로만, 5분 안, 한 번만) */
    public String exchangeCode(Caller c, String code) {
        if (c.clientId() == null) throw new AgentDenied(401, "API 키가 필요해요");
        PendingCode p = code == null ? null : connectCodes.remove(crypto.hash("agent-ac:" + code));
        if (p == null || p.clientId() != c.clientId() || p.expiresAtMs() < System.currentTimeMillis()) {
            throw new AgentDenied(401, "연결 코드가 무효예요 (5분 안에 한 번만, 이 에이전트의 키로만 쓸 수 있어요)");
        }
        return p.refreshToken();
    }

    public record MyGrant(long grantId, String serviceName, String level, String status, LocalDateTime createdAt, LocalDateTime expiresAt,
                          int dailyLimit, String consentText, LocalDateTime lastUsedAt) {
    }

    @Transactional(readOnly = true)
    public List<MyGrant> myGrants(long memberId) {
        return jdbc.sql("""
                SELECT g.agent_grant_id, c.service_name, g.grant_level_type, g.status, g.created_at, g.expires_at, g.daily_cart_limit, g.consent_text_snapshot, g.last_used_at
                  FROM member_agent_grant g JOIN agent_client c ON c.agent_client_id = g.agent_client_id
                 WHERE g.member_id = ? ORDER BY g.status = 'AGENT_GRANT_STATUS.ACTIVE' DESC, g.agent_grant_id DESC LIMIT 30""").param(memberId)
                .query((rs, i) -> new MyGrant(rs.getLong(1), rs.getString(2), code(rs.getString(3)), code(rs.getString(4)), ts(rs.getTimestamp(5)),
                        ts(rs.getTimestamp(6)), rs.getInt(7), rs.getString(8), ts(rs.getTimestamp(9))))
                .list();
    }

    @Transactional
    public void revokeMine(long memberId, long grantId) {
        String by = "CUSTOMER:" + memberId;
        session.set(DbSession.GRANT_REASON, "고객 철회");
        int n = jdbc.sql("""
                UPDATE member_agent_grant SET status = 'AGENT_GRANT_STATUS.REVOKED', revoked_at = NOW(3), revoke_type = 'AGENT_REVOKE_TYPE.CUSTOMER', updated_by = ?
                 WHERE agent_grant_id = ? AND member_id = ? AND status IN ('AGENT_GRANT_STATUS.ACTIVE', 'AGENT_GRANT_STATUS.PAUSED')""")
                .params(by, grantId, memberId).update();
        if (n != 1) throw new BusinessRuleException("철회할 수 있는 연결이 아니에요");
        // 에이전트가 관리하던 줄은 고객 것으로 (다시 손대지 못하게)
        jdbc.sql("UPDATE cart_item SET is_agent_managed = 0, updated_by = ? WHERE member_id = ? AND first_agent_grant_id = ?").params(by, memberId, grantId).update();
    }

    // ================================================================ 에이전트 API: 인증·속도 한도

    /** 요청한 에이전트 (키가 없으면 익명 상품 조회만) */
    public record Caller(Long clientId, String serviceName, int level, String rateKey) {
    }

    /** X-Agent-Key 확인 + 분당 한도. 키가 없으면 IP로 분당 30회(상품 조회만) */
    public Caller caller(String apiKey, String ip) {
        Caller c;
        if (apiKey == null || apiKey.isBlank()) {
            c = new Caller(null, null, 1, "ip:" + ip);
            limit(c.rateKey(), ANON_PER_MINUTE);
            return c;
        }
        var row = jdbc.sql("""
                SELECT c.agent_client_id, c.service_name, c.allowed_level_type, c.status, c.blocked_until_at > NOW(3) AS blocked,
                       (SELECT CAST(setting_value AS SIGNED) FROM common_code WHERE code_id = c.rate_tier_type) AS per_min
                  FROM agent_api_key k JOIN agent_client c ON c.agent_client_id = k.agent_client_id
                 WHERE k.key_hash = ? AND k.expires_at > NOW(3)
                   AND (k.status = 'API_KEY_STATUS.ACTIVE' OR (k.status = 'API_KEY_STATUS.ROTATING' AND k.grace_until_at > NOW(3)))""")
                .param(keyHash(apiKey)).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new AgentDenied(401, "API 키가 없거나 무효예요"));
        if (!"AGENT_CLIENT_STATUS.APPROVED".equals(row.get("status"))) throw new AgentDenied(403, "정지·해지된 에이전트예요");
        if (truthy(row.get("blocked"))) throw new AgentDenied(429, "차단 중이에요");
        c = new Caller(((Number) row.get("agent_client_id")).longValue(), (String) row.get("service_name"), level((String) row.get("allowed_level_type")),
                "key:" + row.get("agent_client_id"));
        Number perMin = (Number) row.get("per_min");
        limit(c.rateKey(), perMin == null ? 60 : perMin.intValue());
        return c;
    }

    private void limit(String key, int perMinute) {
        long minute = System.currentTimeMillis() / 60_000;
        long[] slot = rate.compute(key, (k, v) -> v == null || v[0] != minute ? new long[] { minute, 1 } : new long[] { minute, v[1] + 1 });
        if (slot[1] > perMinute) throw new AgentDenied(429, "분당 요청 한도(" + perMinute + "회)를 넘었어요");
        if (rate.size() > 10_000) rate.entrySet().removeIf(e -> e.getValue()[0] < minute);
    }

    /** 갱신 토큰 → 접근 토큰(1시간). 위임이 살아 있고 이 에이전트 것이어야 해요 */
    @Transactional
    public Map<String, Object> token(Caller c, String refreshToken) {
        if (c.clientId() == null) throw new AgentDenied(401, "API 키가 필요해요");
        var g = jdbc.sql("""
                SELECT agent_grant_id, expires_at > NOW(3) AS alive, status FROM member_agent_grant WHERE refresh_token_hash = ? AND agent_client_id = ?""")
                .params(crypto.hash("agent-rt:" + (refreshToken == null ? "" : refreshToken)), c.clientId()).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new AgentDenied(401, "갱신 토큰이 무효예요"));
        if (!"AGENT_GRANT_STATUS.ACTIVE".equals(g.get("status")) || !truthy(g.get("alive"))) throw new AgentDenied(401, "철회·정지·만료된 위임이에요");
        long grantId = ((Number) g.get("agent_grant_id")).longValue();
        long now = jdbc.sql("SELECT UNIX_TIMESTAMP(NOW(3)) * 1000").query(Long.class).single();
        String payload = grantId + "." + now + "." + (now + ACCESS_TOKEN_SECONDS * 1000L);
        String at = "at_" + Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + "." + crypto.hash("agent-at:" + payload);
        return Map.of("accessToken", at, "tokenType", "Bearer", "expiresIn", ACCESS_TOKEN_SECONDS);
    }

    /** 접근 토큰 → 위임 (서명·만료·무효 기준·위임 상태·이 에이전트 것) */
    public record Grant(long grantId, long memberId, int level, int dailyLimit) {
    }

    @Transactional
    public Grant grant(Caller c, String bearer) {
        if (c.clientId() == null) throw new AgentDenied(401, "API 키가 필요해요");
        String t = bearer == null ? "" : bearer.replaceFirst("^Bearer\\s+", "");
        if (!t.startsWith("at_") || !t.contains(".")) throw new AgentDenied(401, "접근 토큰이 필요해요");
        int dot = t.lastIndexOf('.');
        String payload;
        try {
            payload = new String(Base64.getUrlDecoder().decode(t.substring(3, dot)), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new AgentDenied(401, "접근 토큰이 무효예요");
        }
        if (!crypto.hash("agent-at:" + payload).equals(t.substring(dot + 1))) throw new AgentDenied(401, "접근 토큰이 무효예요");
        String[] p = payload.split("\\.");
        long grantId = Long.parseLong(p[0]), issued = Long.parseLong(p[1]), exp = Long.parseLong(p[2]);
        var g = jdbc.sql("""
                SELECT g.member_id, g.grant_level_type, g.daily_cart_limit, g.status, g.agent_client_id, g.expires_at > NOW(3) AS alive,
                       UNIX_TIMESTAMP(NOW(3)) * 1000 AS now_ms,
                       IFNULL(UNIX_TIMESTAMP(g.tokens_invalid_before_at) * 1000, 0) AS g_inv, IFNULL(UNIX_TIMESTAMP(c.tokens_invalid_before_at) * 1000, 0) AS c_inv
                  FROM member_agent_grant g JOIN agent_client c ON c.agent_client_id = g.agent_client_id WHERE g.agent_grant_id = ?""")
                .param(grantId).query().listOfRows().stream().findFirst().orElseThrow(() -> new AgentDenied(401, "접근 토큰이 무효예요"));
        long nowMs = ((Number) g.get("now_ms")).longValue();
        if (((Number) g.get("agent_client_id")).longValue() != c.clientId()) throw new AgentDenied(401, "이 에이전트의 토큰이 아니에요");
        if (exp < nowMs) throw new AgentDenied(401, "접근 토큰이 만료됐어요. 갱신 토큰으로 다시 받아 주세요");
        if (issued < ((Number) g.get("g_inv")).longValue() || issued < ((Number) g.get("c_inv")).longValue()) throw new AgentDenied(401, "철회·정지 전에 받은 토큰이에요");
        if (!"AGENT_GRANT_STATUS.ACTIVE".equals(g.get("status")) || !truthy(g.get("alive"))) throw new AgentDenied(401, "철회·정지·만료된 위임이에요");
        jdbc.sql("UPDATE member_agent_grant SET last_used_at = NOW(3), updated_by = updated_by WHERE agent_grant_id = ? AND (last_used_at IS NULL OR last_used_at < CURDATE())")
                .param(grantId).update();
        return new Grant(grantId, ((Number) g.get("member_id")).longValue(), level((String) g.get("grant_level_type")), ((Number) g.get("daily_cart_limit")).intValue());
    }

    // ================================================================ 에이전트 API: 상품·장바구니

    public ProductCatalogService.Page<ProductCatalogService.ProductCard> products(Caller c, String q, String category, int page) {
        return catalog.list(blank(category) ? null : category, q, "new", page, true);   // 에이전트는 회원 대신 움직여요
    }

    public Optional<ProductCatalogService.ProductDetail> product(Caller c, String code) {
        return catalog.detail(code, true);
    }

    /** 장바구니 보기 (위임 단계 ≥ 장바구니 보기). 줄마다 이 에이전트가 관리하는 줄인지 표시 */
    @Transactional
    public Map<String, Object> viewCart(Caller c, Grant g) {
        if (g.level() < 2 || c.level() < 2) throw new AgentDenied(403, "장바구니 보기 권한이 없어요");
        var view = cart.view(g.memberId());
        List<String> managed = jdbc.sql("""
                SELECT k.sku_code FROM cart_item ci JOIN sku k ON k.sku_id = ci.sku_id JOIN member_agent_grant mg ON mg.agent_grant_id = ci.first_agent_grant_id
                 WHERE ci.member_id = ? AND ci.is_agent_managed = 1 AND mg.agent_client_id = ?""").params(g.memberId(), c.clientId()).query(String.class).list();
        return Map.of("cart", view, "managedByYou", managed);
    }

    public record AgentCartResult(boolean ok, String rejectReason, String message, int quantity) {
    }

    /** 담기 (위임 단계 = 담기·빼기). 거절도 변경 기록에 남겨요 */
    @Transactional
    public AgentCartResult add(Caller c, Grant g, String skuCode, int quantity) {
        if (g.level() < 3 || c.level() < 3) throw new AgentDenied(403, "장바구니 담기 권한이 없어요");
        jdbc.sql("SELECT member_id FROM member WHERE member_id = ? FOR UPDATE").param(g.memberId()).query(Long.class).single();
        var sku = catalog.findSellableSkuByCode(skuCode);
        Long skuId = sku.map(s -> s.skuId()).orElseGet(() -> jdbc.sql("SELECT sku_id FROM sku WHERE sku_code = ?").param(skuCode).query(Long.class).optional().orElse(null));
        if (skuId == null) throw new AgentDenied(404, "없는 상품이에요");
        var line = jdbc.sql("SELECT cart_quantity, is_agent_managed, first_agent_grant_id FROM cart_item WHERE member_id = ? AND sku_id = ? FOR UPDATE")
                .params(g.memberId(), skuId).query().listOfRows().stream().findFirst();
        int before = line.map(r -> ((Number) r.get("cart_quantity")).intValue()).orElse(0);
        String reject = null;
        String message = null;
        if (quantity < 1 || quantity > ADD_MAX_QTY) { reject = "QTY_LIMIT"; message = "한 번에 1~" + ADD_MAX_QTY + "개까지 담을 수 있어요"; }
        else if (sku.isEmpty() || sku.get().available() <= 0) { reject = "NOT_SELLABLE"; message = "판매 중이 아니거나 품절이에요"; }
        else if (line.isPresent() && !truthy(line.get().get("is_agent_managed"))) { reject = "CUSTOMER_MANAGED"; message = "고객이 직접 관리하는 상품이에요"; }
        else if (line.isEmpty() && jdbc.sql("SELECT COUNT(*) FROM cart_item WHERE member_id = ?").param(g.memberId()).query(Long.class).single() >= 100) {
            reject = "ITEM_LIMIT"; message = "장바구니가 100종으로 가득 찼어요";
        } else if (jdbc.sql("""
                SELECT COUNT(*) FROM agent_cart_change_log WHERE agent_grant_id = ? AND change_action_type = 'AGENT_CART_ACTION_TYPE.AGENT_ADD'
                   AND created_at >= CURDATE()""").param(g.grantId()).query(Long.class).single() >= g.dailyLimit()) {
            reject = "DAILY_LIMIT"; message = "오늘 담기 한도(" + g.dailyLimit() + "회)를 다 썼어요";
        } else if (jdbc.sql("""
                SELECT COUNT(*) FROM agent_cart_change_log WHERE agent_client_id = ? AND member_id = ? AND sku_id = ?
                   AND change_action_type = 'AGENT_CART_ACTION_TYPE.CUSTOMER_REMOVE' AND created_at > NOW(3) - INTERVAL %d DAY""".formatted(READD_BLOCK_DAYS))
                .params(c.clientId(), g.memberId(), skuId).query(Long.class).single() > 0) {
            reject = "READD_BLOCKED"; message = "고객이 뺀 상품이라 " + READD_BLOCK_DAYS + "일 동안 다시 담을 수 없어요";
        } else if (before + quantity > 99 || before + quantity > sku.get().available()) {
            reject = "QTY_LIMIT"; message = "재고·수량 한도를 넘어요 (남은 재고 " + sku.get().available() + "개)";
        }
        String by = "AGENT:" + c.clientId();
        if (reject != null) {
            log(g, c, skuId, "ADD_REJECTED", reject, before, before);
            return new AgentCartResult(false, reject, message, before);
        }
        int after = before + quantity;
        if (line.isEmpty()) {
            jdbc.sql("""
                    INSERT INTO cart_item (member_id, sku_id, cart_quantity, is_selected, first_added_by_type, first_agent_grant_id, is_agent_managed, last_added_at,
                                           created_by, updated_by)
                    VALUES (?, ?, ?, 1, 'ACTOR_TYPE.AGENT', ?, 1, NOW(3), ?, ?)""").params(g.memberId(), skuId, after, g.grantId(), by, by).update();
        } else {
            jdbc.sql("UPDATE cart_item SET cart_quantity = ?, last_added_at = NOW(3), updated_by = ? WHERE member_id = ? AND sku_id = ?")
                    .params(after, by, g.memberId(), skuId).update();
        }
        log(g, c, skuId, line.isEmpty() ? "AGENT_ADD" : "AGENT_QTY_CHANGE", null, before, after);
        return new AgentCartResult(true, null, null, after);
    }

    /** 빼기: 이 에이전트가 관리하는 줄만 */
    @Transactional
    public AgentCartResult remove(Caller c, Grant g, String skuCode) {
        if (g.level() < 3 || c.level() < 3) throw new AgentDenied(403, "장바구니 빼기 권한이 없어요");
        var row = jdbc.sql("""
                SELECT ci.sku_id, ci.cart_quantity FROM cart_item ci JOIN sku k ON k.sku_id = ci.sku_id
                  JOIN member_agent_grant mg ON mg.agent_grant_id = ci.first_agent_grant_id
                 WHERE ci.member_id = ? AND k.sku_code = ? AND ci.is_agent_managed = 1 AND mg.agent_client_id = ? FOR UPDATE""")
                .params(g.memberId(), skuCode, c.clientId()).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new AgentDenied(409, "이 에이전트가 관리하는 상품이 아니에요"));
        long skuId = ((Number) row.get("sku_id")).longValue();
        jdbc.sql("DELETE FROM cart_item WHERE member_id = ? AND sku_id = ?").params(g.memberId(), skuId).update();
        log(g, c, skuId, "AGENT_REMOVE", null, ((Number) row.get("cart_quantity")).intValue(), 0);
        return new AgentCartResult(true, null, null, 0);
    }

    private void log(Grant g, Caller c, long skuId, String action, String reject, int before, int after) {
        String by = "AGENT:" + c.clientId();
        jdbc.sql("""
                INSERT INTO agent_cart_change_log (member_id, sku_id, agent_grant_id, agent_client_id, change_action_type, reject_reason_type,
                                                   before_quantity, after_quantity, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(g.memberId(), skuId, g.grantId(), c.clientId(), "AGENT_CART_ACTION_TYPE." + action, reject == null ? null : "AGENT_REJECT_REASON_TYPE." + reject,
                        before, after, by, by)
                .update();
    }

    // ================================================================ 도우미

    /** 에이전트 API 거절 (HTTP 상태 + 문구) */
    public static class AgentDenied extends RuntimeException {
        public final int status;

        public AgentDenied(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private String keyHash(String key) {
        return crypto.hash("agent-key:" + key);
    }

    private String token(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private String actor(ActiveAdmin admin) {
        require(admin);
        session.set(DbSession.ADMIN_ID, admin.adminId());
        return "ADMIN:" + admin.adminId();
    }

    private static void require(ActiveAdmin admin) {
        if (admin == null || !admin.can(ROLES)) throw new BusinessRuleException("AI 에이전트 관리는 최고 관리자만 할 수 있어요");
    }

    private static String reason(String r, String label) {
        if (r == null || r.isBlank()) throw new BusinessRuleException(label + "를 적어 주세요");
        if (r.length() > 300) throw new BusinessRuleException(label + "는 300자까지 적을 수 있어요");
        return r.strip();
    }

    private static boolean truthy(Object o) {
        return o instanceof Boolean b ? b : o instanceof Number n && n.intValue() != 0;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String code(String c) {
        return c == null ? null : c.substring(c.indexOf('.') + 1);
    }

    private static LocalDateTime ts(java.sql.Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }

    /** DB 오류 문구 정리 (트리거 메시지) */
    static String dbMessage(DataAccessException e) {
        Throwable t = e.getMostSpecificCause();
        return t == null ? "저장하지 못했어요" : t.getMessage();
    }
}
