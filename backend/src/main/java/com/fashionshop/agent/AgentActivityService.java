package com.fashionshop.agent;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * AI 에이전트 요청 기록 보기 (최고 관리자). agent_request_log(V39)만 읽어요.
 * - 방문: 같은 에이전트 + 같은 회원 연결(위임)의 요청이 10분 넘게 끊기지 않고 이어진 묶음
 * - 머문 시간: 한 요청에서 다음 요청까지 걸린 시간. 에이전트는 화면을 보지 않아서 "다음 행동까지 걸린 시간"이 머문 시간 역할이에요.
 *   방문의 마지막 요청은 다음이 없어서 머문 시간이 없어요
 * - 회원 개인정보는 돌려주지 않아요 (위임 번호만)
 */
@Service
public class AgentActivityService {

    static final int VISIT_GAP_SEC = 600;
    static final int MAX_ROWS = 50_000;
    static final int VISITS_SHOWN = 30;
    static final int STEPS_SHOWN = 40;
    static final int VIEW_TO_ADD_MIN = 30;

    private final JdbcClient jdbc;

    public AgentActivityService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record ClientOpt(String code, String name) {
    }

    /** visits = 방문 수, addVisits = 담기에 성공한 방문 수, avgVisitSec = 요청 2개 이상인 방문의 평균 길이 */
    public record Summary(long requests, long failures, long rejected, long visits, long addVisits, Long avgVisitSec, Long avgMs) {
    }

    public record ActionRow(String action, long count, long failures, Long avgMs) {
    }

    /**
     * 상품별: 본 횟수, 본 뒤 담김(본 뒤 30분 안에 같은 에이전트가 그 상품을 담기에 성공한 횟수), 상품을 본 뒤 다음 요청까지 평균(초).
     * 에이전트는 토큰 없이 먼저 둘러보고 회원 연결 뒤에 담기도 해서, 방문이 아니라 "같은 에이전트 + 30분"으로 이어요.
     * 토큰과 함께 본 경우는 같은 회원 연결의 담기만 세요
     */
    public record ProductRow(int rank, String productCode, String productName, long views, long addedAfter, Long avgStaySec) {
    }

    public record SearchRow(String query, long count) {
    }

    public record Step(LocalDateTime at, String action, String productCode, String productName, String skuCode, String option, String query,
                       int status, boolean rejected, int durationMs, Long staySec) {
    }

    /**
     * entry = 들어온 방식: SEARCH(검색으로 시작) / PRODUCT(상품으로 바로 시작) / CART(담기·장바구니로 시작) / OTHER(토큰만 등). 토큰 받기는 건너뛰고 봐요.
     * outcome = 끝난 방식: ADDED(이 방문에서 담음) / ADDED_LATER(이 방문에선 안 담았지만 끝난 뒤 30분 안에 같은 에이전트가 담음)
     *           / VIEWED_LEFT(상품은 봤지만 안 담고 떠남) / SEARCH_LEFT(검색만 하고 상품은 안 봄) / OTHER(장바구니 보기·토큰만 등)
     * "떠남"은 추측이에요. 다른 사이트로 갔는지는 우리 서버가 알 수 없어요
     */
    public record Visit(String clientCode, String serviceName, Long grantId, LocalDateTime startedAt, long seconds, int requests, boolean added,
                        String entry, String outcome, boolean demo, List<Step> steps) {
    }

    /** 들어온 방식별 방문 수와 끝난 방식별 방문 수. 마지막 줄은 entry = "ALL" 합계 */
    public record OutcomeRow(String entry, long visits, long added, long addedLater, long viewedLeft, long searchLeft, long other) {
    }

    public record Activity(LocalDate from, LocalDate to, int days, int visitGapMin, int viewToAddMin, int keepDays, List<ClientOpt> clients, Summary summary,
                           List<ActionRow> actions, List<ProductRow> products, List<SearchRow> searches, List<OutcomeRow> outcomes,
                           List<SearchRow> leftSearches, List<Visit> visits, long demoRows, boolean truncated) {
    }

    private record Row(Long clientId, String clientCode, String serviceName, Long grantId, String action, String productCode, String productName,
                       String skuCode, String skuProductCode, String option, String query, int status, boolean rejected, int ms, LocalDateTime at,
                       boolean demo) {
        boolean ok() {
            return status < 400;
        }
    }

    @Transactional(readOnly = true)
    public Activity activity(ActiveAdmin admin, int days, String client) {
        if (admin == null || !admin.can(AgentService.ROLES)) throw new BusinessRuleException("AI 에이전트 요청 기록은 최고 관리자만 볼 수 있어요");
        if (days != 1 && days != 7 && days != 30) throw new BusinessRuleException("기간은 1일·7일·30일 중에서 골라 주세요");
        String code = client == null || client.isBlank() ? null : client.trim();
        LocalDate to = jdbc.sql("SELECT CURDATE()").query(LocalDate.class).single();
        LocalDate from = to.minusDays(days - 1L);

        List<ClientOpt> clients = jdbc.sql("SELECT client_code, service_name FROM agent_client ORDER BY client_code")
                .query((rs, i) -> new ClientOpt(rs.getString(1), rs.getString(2))).list();

        // 에이전트·위임·시간 순으로 읽어서 방문으로 묶어요
        List<Row> rows = jdbc.sql("""
                SELECT l.agent_client_id, c.client_code, c.service_name, l.agent_grant_id, l.action_type, l.product_code, p.product_name,
                       l.sku_code, sp.product_code, CONCAT(co.color_name, ' / ', z.size_name), l.search_query, l.status_code, l.is_rejected,
                       l.duration_ms, l.requested_at, l.created_by = 'demo-seed'
                  FROM agent_request_log l
                  LEFT JOIN agent_client c ON c.agent_client_id = l.agent_client_id
                  LEFT JOIN sku k ON k.sku_code = l.sku_code
                  LEFT JOIN product sp ON sp.product_id = k.product_id
                  LEFT JOIN product_color pc ON pc.product_color_id = k.product_color_id
                  LEFT JOIN color co ON co.color_id = pc.color_id
                  LEFT JOIN size z ON z.size_id = k.size_id
                  LEFT JOIN product p ON p.product_code = COALESCE(l.product_code, sp.product_code)
                 WHERE l.requested_at >= ? AND (? IS NULL OR c.client_code = ?)
                 ORDER BY l.agent_client_id, l.agent_grant_id, l.requested_at, l.agent_request_log_id
                 LIMIT ?""")
                .params(from, code, code, MAX_ROWS + 1)
                .query((rs, i) -> new Row((Long) rs.getObject(1, Long.class), rs.getString(2), rs.getString(3), (Long) rs.getObject(4, Long.class),
                        rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10), rs.getString(11),
                        rs.getInt(12), rs.getBoolean(13), rs.getInt(14), rs.getObject(15, LocalDateTime.class), rs.getBoolean(16)))
                .list();
        boolean truncated = rows.size() > MAX_ROWS;
        if (truncated) rows = rows.subList(0, MAX_ROWS);

        // ---- 방문으로 묶기
        List<List<Row>> visits = new ArrayList<>();
        List<Row> cur = null;
        for (Row r : rows) {
            Row last = cur == null ? null : cur.get(cur.size() - 1);
            boolean same = last != null && Objects.equals(last.clientId(), r.clientId()) && Objects.equals(last.grantId(), r.grantId())
                    && Duration.between(last.at(), r.at()).getSeconds() <= VISIT_GAP_SEC;
            if (!same) {
                cur = new ArrayList<>();
                visits.add(cur);
            }
            cur.add(r);
        }

        // ---- 합계·요청 종류별
        long failures = rows.stream().filter(r -> !r.ok()).count();
        long rejected = rows.stream().filter(Row::rejected).count();
        Map<String, long[]> byAction = new LinkedHashMap<>();   // [건수, 실패, 시간 합]
        for (String a : List.of("SEARCH", "PRODUCT", "CART_ADD", "CART_VIEW", "CART_REMOVE", "TOKEN")) byAction.put(a, new long[3]);
        for (Row r : rows) {
            long[] v = byAction.get(r.action());
            if (v == null) continue;
            v[0]++;
            if (!r.ok()) v[1]++;
            v[2] += r.ms();
        }
        List<ActionRow> actions = byAction.entrySet().stream()
                .map(e -> new ActionRow(e.getKey(), e.getValue()[0], e.getValue()[1], e.getValue()[0] == 0 ? null : e.getValue()[2] / e.getValue()[0])).toList();

        // 성공한 담기 (본 뒤 담김·이어서 담음 판단에 같이 써요)
        List<Row> adds = rows.stream().filter(r -> "CART_ADD".equals(r.action()) && r.ok() && !r.rejected() && r.clientId() != null && r.skuProductCode() != null).toList();
        Map<String, long[]> outcomeMap = new LinkedHashMap<>();   // 들어온 방식 → [방문, ADDED, ADDED_LATER, VIEWED_LEFT, SEARCH_LEFT, OTHER]
        for (String e : List.of("SEARCH", "PRODUCT", "CART", "OTHER")) outcomeMap.put(e, new long[6]);
        Map<String, Long> left = new LinkedHashMap<>();   // 검색만 하고 떠난 방문의 검색어

        // ---- 상품별 머문 시간, 방문별 담기
        Map<String, long[]> prod = new LinkedHashMap<>();   // [본 횟수, 본 뒤 담김, (안 씀), 머문 합(초), 머문 수]
        Map<String, String> names = new LinkedHashMap<>();
        long addVisits = 0, longVisits = 0, longVisitSec = 0;
        List<Visit> out = new ArrayList<>();
        for (List<Row> v : visits) {
            boolean anyAdd = false;
            List<Step> steps = new ArrayList<>();
            for (int i = 0; i < v.size(); i++) {
                Row r = v.get(i);
                Long stay = i + 1 < v.size() ? Duration.between(r.at(), v.get(i + 1).at()).getSeconds() : null;
                steps.add(new Step(r.at(), r.action(), r.productCode() != null ? r.productCode() : r.skuProductCode(), r.productName(), r.skuCode(),
                        r.option(), r.query(), r.status(), r.rejected(), r.ms(), stay));
                if ("PRODUCT".equals(r.action()) && r.ok() && r.productName() != null) {
                    long[] p = prod.computeIfAbsent(r.productCode(), k -> new long[5]);
                    names.put(r.productCode(), r.productName());
                    p[0]++;
                    if (stay != null) {
                        p[3] += stay;
                        p[4]++;
                    }
                }
                if ("CART_ADD".equals(r.action()) && r.ok() && !r.rejected()) {
                    anyAdd = true;
                }
            }
            if (anyAdd) addVisits++;
            long sec = Duration.between(v.get(0).at(), v.get(v.size() - 1).at()).getSeconds();
            String entry = entryOf(v);
            String outcome = outcomeOf(v, anyAdd, adds);
            long[] oc = outcomeMap.get(entry);
            oc[0]++;
            oc[1 + OUTCOMES.indexOf(outcome)]++;
            if ("SEARCH_LEFT".equals(outcome)) {
                for (Row r : v) if ("SEARCH".equals(r.action()) && r.ok() && r.query() != null) left.merge(r.query(), 1L, Long::sum);
            }
            if (v.size() > 1) {
                longVisits++;
                longVisitSec += sec;
            }
            Row first = v.get(0);
            out.add(new Visit(first.clientCode(), first.serviceName(), first.grantId(), first.at(), sec, v.size(), anyAdd, entry, outcome,
                    v.stream().allMatch(Row::demo), steps.size() > STEPS_SHOWN ? steps.subList(0, STEPS_SHOWN) : steps));
        }
        // 본 뒤 30분 안에 같은 에이전트(토큰과 함께 봤으면 같은 회원 연결)가 그 상품을 담았나
        for (Row r : rows) {
            if (!"PRODUCT".equals(r.action()) || !r.ok() || r.clientId() == null || !prod.containsKey(r.productCode())) continue;
            LocalDateTime until = r.at().plusMinutes(VIEW_TO_ADD_MIN);
            boolean hit = adds.stream().anyMatch(a -> a.clientId().equals(r.clientId()) && a.skuProductCode().equals(r.productCode())
                    && a.at().isAfter(r.at()) && !a.at().isAfter(until) && (r.grantId() == null || r.grantId().equals(a.grantId())));
            if (hit) prod.get(r.productCode())[1]++;
        }
        int[] rank = { 0 };
        List<ProductRow> products = prod.entrySet().stream()
                .sorted(Comparator.comparingLong((Map.Entry<String, long[]> e) -> -e.getValue()[0]).thenComparing(Map.Entry::getKey))
                .limit(20)
                .map(e -> {
                    long[] p = e.getValue();
                    return new ProductRow(++rank[0], e.getKey(), names.get(e.getKey()), p[0], p[1], p[4] == 0 ? null : Math.round((double) p[3] / p[4]));
                }).toList();

        // ---- 검색어
        Map<String, Long> q = new LinkedHashMap<>();
        for (Row r : rows) if ("SEARCH".equals(r.action()) && r.query() != null) q.merge(r.query(), 1L, Long::sum);
        List<SearchRow> searches = q.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry::getKey))
                .limit(10).map(e -> new SearchRow(e.getKey(), e.getValue())).toList();

        List<SearchRow> leftSearches = left.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry::getKey))
                .limit(10).map(e -> new SearchRow(e.getKey(), e.getValue())).toList();
        List<OutcomeRow> outcomes = new ArrayList<>();
        long[] all = new long[6];
        outcomeMap.forEach((e, c) -> {
            for (int i = 0; i < 6; i++) all[i] += c[i];
            if (c[0] > 0 || !"OTHER".equals(e)) outcomes.add(new OutcomeRow(e, c[0], c[1], c[2], c[3], c[4], c[5]));
        });
        outcomes.add(new OutcomeRow("ALL", all[0], all[1], all[2], all[3], all[4], all[5]));

        out.sort(Comparator.comparing(Visit::startedAt).reversed());
        long avgMs = rows.isEmpty() ? 0 : rows.stream().mapToLong(Row::ms).sum() / rows.size();
        Summary summary = new Summary(rows.size(), failures, rejected, visits.size(), addVisits,
                longVisits == 0 ? null : Math.round((double) longVisitSec / longVisits), rows.isEmpty() ? null : avgMs);
        long demoRows = rows.stream().filter(Row::demo).count();
        return new Activity(from, to, days, VISIT_GAP_SEC / 60, VIEW_TO_ADD_MIN, AgentRequestLogJobs.KEEP_DAYS, clients, summary, actions, products, searches,
                outcomes, leftSearches, out.size() > VISITS_SHOWN ? out.subList(0, VISITS_SHOWN) : out, demoRows, truncated);
    }

    static final List<String> OUTCOMES = List.of("ADDED", "ADDED_LATER", "VIEWED_LEFT", "SEARCH_LEFT", "OTHER");

    /** 들어온 방식: 토큰 받기를 건너뛴 첫 요청으로 정해요 */
    private static String entryOf(List<Row> v) {
        for (Row r : v) {
            switch (r.action()) {
                case "TOKEN": continue;
                case "SEARCH": return "SEARCH";
                case "PRODUCT": return "PRODUCT";
                default: return r.action().startsWith("CART_") ? "CART" : "OTHER";
            }
        }
        return "OTHER";
    }

    /**
     * 끝난 방식. 이 방문에서 담지 않았어도, 방문이 시작된 뒤부터 끝나고 30분 안에 같은 에이전트가 (다른 방문으로) 담았으면 ADDED_LATER예요
     * (토큰 없이 둘러본 뒤 회원 연결로 담는 경우가 따로 묶이기 때문. 토큰과 함께 온 방문이면 같은 회원 연결의 담기만 세요)
     */
    private static String outcomeOf(List<Row> v, boolean anyAdd, List<Row> adds) {
        if (anyAdd) return "ADDED";
        Row first = v.get(0), last = v.get(v.size() - 1);
        if (first.clientId() != null) {
            LocalDateTime until = last.at().plusMinutes(VIEW_TO_ADD_MIN);
            boolean later = adds.stream().anyMatch(a -> a.clientId().equals(first.clientId()) && a.at().isAfter(first.at()) && !a.at().isAfter(until)
                    && (first.grantId() == null || first.grantId().equals(a.grantId())));
            if (later) return "ADDED_LATER";
        }
        if (v.stream().anyMatch(r -> "PRODUCT".equals(r.action()) && r.ok())) return "VIEWED_LEFT";
        if (v.stream().anyMatch(r -> "SEARCH".equals(r.action()) && r.ok())) return "SEARCH_LEFT";
        return "OTHER";
    }

    /** keepDays일 지난 기록 삭제, 지운 줄 수. 5천 줄씩 나눠서 지워요 (매일 AgentRequestLogJobs, 테스트에서도 불러요) */
    public int purge(int keepDays) {
        int total = 0, n;
        do {
            n = jdbc.sql("DELETE FROM agent_request_log WHERE requested_at < NOW(3) - INTERVAL ? DAY LIMIT 5000").param(keepDays).update();
            total += n;
        } while (n == 5000);
        return total;
    }
}
