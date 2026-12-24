package com.fashionshop.common.security;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 요청 속도 제한 (보안 점검 02 무차별 대입 · 10 요청 속도 제한, 2026-12-24)
 * - IP 하나가 정해진 시간 안에 보낼 수 있는 요청 수를 묶음별로 정해요. 넘으면 429 + Retry-After(초)로 거절해요.
 * - IP는 request.getRemoteAddr()로 읽어요. Tomcat RemoteIpValve가 "믿는 프록시가 보낸 X-Forwarded-For"만
 *   반영하므로(application.yml server.tomcat.remoteip), 고객이 헤더를 꾸며도 다른 IP인 척할 수 없어요.
 * - 서버가 1대라서 서버 메모리에 세요(Redis 없음). 서버를 다시 켜면 숫자가 비워져요.
 *   서버를 여러 대로 늘리면 Redis 같은 공용 저장소로 옮겨야 해요.
 * - 계정 잠금(관리자 5번·고객 10번 실패)은 그대로 있고, 이 필터는 그 앞에서 "한 IP가 여러 계정을 두드리는 것"을 막아요.
 * - 테스트는 모두 127.0.0.1에서 와서 끄고(IntegrationTest), RateLimitTest에서만 켜서 확인해요.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)   // 스프링 시큐리티(로그인 확인)보다 먼저: 로그인 안 한 요청도 세요
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

    /** 한 묶음의 규칙: windowSeconds초 동안 limit번까지 */
    record Rule(int limit, int windowSeconds) {}

    /** 묶음 이름, 해당 주소(POST만), 규칙들 */
    record Group(String name, List<String> postPaths, List<Rule> rules, String message) {}

    static final List<Group> GROUPS = List.of(
            // 로그인·비회원 주문 조회: 비밀번호를 맞혀 보는 공격
            new Group("login", List.of("/api/auth/login", "/api/admin/login", "/api/guest/lookup"),
                    List.of(new Rule(10, 60), new Rule(50, 3600)),
                    "로그인 시도가 너무 많아요. 잠시 뒤 다시 해 주세요"),
            // 인증번호·메일 보내기: 문자·메일 비용과 남에게 보내는 스팸
            new Group("code", List.of("/api/auth/signup/code", "/api/auth/phone/code", "/api/auth/password-reset/code",
                            "/api/admin/login/code", "/api/admin/reverify/code", "/api/me/phone/code", "/api/me/email/code"),
                    List.of(new Rule(5, 60), new Rule(20, 3600)),
                    "인증번호 요청이 너무 많아요. 잠시 뒤 다시 해 주세요"),
            // 가입·아이디 찾기·비밀번호 재설정·인증번호 확인: 계정을 대량으로 만들거나 맞혀 보는 공격
            new Group("account", List.of("/api/auth/signup", "/api/auth/find-id", "/api/auth/password-reset", "/api/auth/phone/verify"),
                    List.of(new Rule(10, 60), new Rule(60, 3600)),
                    "요청이 너무 많아요. 잠시 뒤 다시 해 주세요"),
            // 주문·결제 승인: 재고를 묶어 두는 대량 주문
            new Group("order", List.of("/api/orders", "/api/guest/orders", "/api/payments/confirm"),
                    List.of(new Rule(30, 60)),
                    "주문 요청이 너무 많아요. 잠시 뒤 다시 해 주세요"));

    /** 모든 API(/api/...): 화면을 빠르게 긁어 가는 봇. 관리자 화면 한 장이 10번 안팎 부르므로 넉넉하게 */
    static final Group ALL = new Group("all", List.of(), List.of(new Rule(600, 60)), "요청이 너무 많아요. 잠시 뒤 다시 해 주세요");

    /** 묶음|규칙|IP → [창 시작(초), 센 수] */
    private final Map<String, long[]> counters = new ConcurrentHashMap<>();
    private final boolean enabled;
    private final LongSupplier clock;   // 지금(초). 테스트에서 바꿔 끼울 수 있게

    @org.springframework.beans.factory.annotation.Autowired
    public RateLimitFilter(@Value("${shop.rate-limit.enabled:true}") boolean enabled) {
        this(enabled, () -> System.currentTimeMillis() / 1000);
    }

    RateLimitFilter(boolean enabled, LongSupplier clock) {
        this.enabled = enabled;
        this.clock = clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        return !enabled || !req.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        String ip = req.getRemoteAddr();
        String uri = req.getRequestURI();
        boolean post = "POST".equalsIgnoreCase(req.getMethod());
        long now = clock.getAsLong();
        if (counters.size() > 50_000) sweep(now);

        Group group = post ? GROUPS.stream().filter(g -> g.postPaths().contains(uri)).findFirst().orElse(null) : null;
        Group blocked = null;
        long wait = hit(ALL, ip, now);
        if (wait > 0) blocked = ALL;
        else if (group != null && (wait = hit(group, ip, now)) > 0) blocked = group;
        if (blocked != null) {
            log.warn("요청 속도 제한: 묶음={} 주소={}", blocked.name(), uri);   // IP는 개인정보라 남기지 않아요
            res.setStatus(429);
            res.setHeader("Retry-After", String.valueOf(wait));
            res.setContentType("application/json;charset=UTF-8");
            String msg = blocked.message().replace("\"", "'");
            res.getWriter().write("{\"message\":\"" + msg + "\",\"problems\":[\"" + msg + "\"],\"retryAfter\":" + wait + "}");
            return;
        }
        chain.doFilter(req, res);
    }

    /** 이 묶음의 규칙을 하나씩 세요. 넘은 규칙이 있으면 기다릴 초, 없으면 0 */
    private long hit(Group g, String ip, long now) {
        long wait = 0;
        for (Rule r : g.rules()) {
            long[] c = counters.computeIfAbsent(g.name() + "|" + r.windowSeconds() + "|" + ip, k -> new long[] { now, 0 });
            synchronized (c) {
                if (now - c[0] >= r.windowSeconds()) { c[0] = now; c[1] = 0; }
                c[1]++;
                if (c[1] > r.limit()) wait = Math.max(wait, Math.max(1, c[0] + r.windowSeconds() - now));
            }
        }
        return wait;
    }

    /** 끝난 창을 지워 메모리가 계속 늘지 않게 해요 (가장 긴 창 1시간) */
    private void sweep(long now) {
        counters.entrySet().removeIf(e -> now - e.getValue()[0] >= 3600);
    }

    /** 테스트용: 센 수를 모두 비워요 */
    public void reset() {
        counters.clear();
    }
}
