package com.fashionshop.benefit;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 관리자 혜택 관리 (카페24 "쿠폰 관리·적립금 관리" 참고).
 * - 쿠폰: 정책 만들기(작성) → 발급 시작 → (가입 쿠폰은 자동 / 그 밖은 회원에게 직접 발급) → 일시 중지·종료. 발급을 시작하면 조건은 못 고쳐요(T20)
 * - 적립금: 회원별 잔고·적립 건·원장, 관리자 지급(사유 필수)·차감(만료 가까운 적립 건부터). 잔고는 원장으로만 바뀌어요(T18)
 */
@Service
public class AdminBenefitService {

    static final String COUPON_EDIT = com.fashionshop.admin.AdminPermissions.COUPON_EDIT;
    static final String COUPON_ISSUE = com.fashionshop.admin.AdminPermissions.COUPON_ISSUE;
    static final String POINT_EDIT = com.fashionshop.admin.AdminPermissions.POINT_GRANT;
    static final String VIEW = com.fashionshop.admin.AdminPermissions.BENEFIT_VIEW;

    private final JdbcClient jdbc;
    private final DbSession session;
    private final BenefitService benefits;
    private final SecureRandom random = new SecureRandom();

    public AdminBenefitService(JdbcClient jdbc, DbSession session, BenefitService benefits) {
        this.jdbc = jdbc;
        this.session = session;
        this.benefits = benefits;
    }

    // ================================================================ 쿠폰 정책

    public record PolicyRow(String code, String name, String purpose, String condition, String validity, String target, String status,
                            LocalDateTime issueStartAt, LocalDateTime issueEndAt, long issued, long available, long used, LocalDateTime createdAt) {
    }

    @Transactional(readOnly = true)
    public List<PolicyRow> policies(ActiveAdmin admin) {
        require(admin, VIEW);
        return jdbc.sql("""
                SELECT cp.*, pc.admin_code_name AS purpose_name,
                       (SELECT COUNT(*) FROM coupon_issue ci WHERE ci.coupon_policy_id = cp.coupon_policy_id) AS issued,
                       (SELECT COUNT(*) FROM coupon_issue ci WHERE ci.coupon_policy_id = cp.coupon_policy_id AND ci.status = 'COUPON_ISSUE_STATUS.AVAILABLE') AS avail,
                       (SELECT COUNT(*) FROM coupon_issue ci WHERE ci.coupon_policy_id = cp.coupon_policy_id AND ci.status = 'COUPON_ISSUE_STATUS.USED') AS used,
                       (SELECT GROUP_CONCAT(CONCAT(IF(t.include_type = 'INCLUDE_TYPE.EXCLUDE', '제외 ', ''),
                                COALESCE(c.category_name, p.product_name, CONCAT(t.season_year, ' ', SUBSTRING_INDEX(t.season_term, '.', -1)))) SEPARATOR ', ')
                          FROM coupon_policy_target t LEFT JOIN category c ON c.category_id = t.category_id LEFT JOIN product p ON p.product_id = t.product_id
                         WHERE t.coupon_policy_id = cp.coupon_policy_id) AS targets
                  FROM coupon_policy cp JOIN common_code pc ON pc.code_id = cp.coupon_purpose_type
                 ORDER BY cp.coupon_policy_id DESC""")
                .query().listOfRows().stream().map(r -> new PolicyRow((String) r.get("coupon_policy_code"), (String) r.get("coupon_name"),
                        (String) r.get("purpose_name"), BenefitService.condition(r),
                        "VALIDITY_TYPE.DAYS_FROM_ISSUE".equals(r.get("validity_type")) ? "발급일부터 " + r.get("valid_days") + "일"
                                : BenefitService.ts(r.get("valid_from")).toLocalDate() + " ~ " + BenefitService.ts(r.get("valid_to")).toLocalDate(),
                        "COUPON_SCOPE_TYPE.ALL".equals(r.get("target_scope_type")) ? "전체 상품" + (r.get("targets") == null ? "" : " (" + r.get("targets") + ")")
                                : String.valueOf(r.get("targets")),
                        code((String) r.get("status")), BenefitService.ts(r.get("issue_start_at")), BenefitService.ts(r.get("issue_end_at")),
                        BenefitService.num(r, "issued"), BenefitService.num(r, "avail"), BenefitService.num(r, "used"), BenefitService.ts(r.get("created_at"))))
                .toList();
    }

    public record TargetForm(boolean exclude, String type, String key, boolean includeChildren) {
    }

    /** saleItemAllowed = 할인 행사 상품에도 쓰는 쿠폰인가. 비우면 아니오(축소 설계 기본값). 배송비 쿠폰은 늘 예 */
    public record PolicyForm(String name, String purpose, String discountType, Integer discountValue, Long maxDiscount, long minOrder,
                             boolean firstPurchaseOnly, Integer validDays, LocalDate validFrom, LocalDate validTo, List<TargetForm> targets,
                             String displayText, String kind, Boolean saleItemAllowed) {
        /** 할인 행사 전에 만든 호출(테스트)용: 할인 상품에도 사용 = 예 (그때 동작 그대로) */
        public PolicyForm(String name, String purpose, String discountType, Integer discountValue, Long maxDiscount, long minOrder,
                          boolean firstPurchaseOnly, Integer validDays, LocalDate validFrom, LocalDate validTo, List<TargetForm> targets,
                          String displayText, String kind) {
            this(name, purpose, discountType, discountValue, maxDiscount, minOrder, firstPurchaseOnly, validDays, validFrom, validTo, targets,
                    displayText, kind, true);
        }
    }

    /** 쿠폰 정책 만들기 (작성 상태). 용도별 발급 한도: 가입 = 평생 1회, 생일 = 연 1회, 회원 정기 = 월 1회, 보상 = 제한 없음 (BN-22) */
    @Transactional
    public String createPolicy(ActiveAdmin admin, PolicyForm f) {
        require(admin, COUPON_EDIT);
        List<String> problems = new ArrayList<>();
        String name = f.name() == null ? "" : f.name().strip();
        if (name.isEmpty() || name.length() > 100) problems.add("쿠폰 이름을 100자 안으로 적어 주세요");
        String limit = switch (f.purpose() == null ? "" : f.purpose()) {
            case "SIGNUP" -> "ONCE";
            case "BIRTHDAY" -> "YEARLY";
            case "REGULAR" -> "MONTHLY";
            case "COMPENSATION" -> "UNLIMITED";
            default -> null;
        };
        if (limit == null) problems.add("쿠폰 용도를 골라 주세요");
        // 종류: 주문 쿠폰(정률·정액) 또는 배송비 쿠폰(무료·정액, 기본 배송비까지만, BN-18)
        boolean shipKind = "SHIPPING".equals(f.kind());
        if (f.kind() != null && !f.kind().isBlank() && !shipKind && !"ORDER".equals(f.kind())) problems.add("쿠폰 종류를 골라 주세요");
        boolean free = "FREE_SHIPPING".equals(f.discountType());
        boolean rate = "RATE".equals(f.discountType());
        if (shipKind && !free && !"AMOUNT".equals(f.discountType())) problems.add("배송비 쿠폰은 배송비 무료 또는 정액 할인이에요");
        if (!shipKind && !rate && !"AMOUNT".equals(f.discountType())) problems.add("할인 방식을 골라 주세요");
        if (rate && (f.discountValue() == null || f.discountValue() < 1 || f.discountValue() > 90)) problems.add("할인율은 1~90%예요");
        if (rate && (f.maxDiscount() == null || f.maxDiscount() <= 0)) problems.add("정률 쿠폰은 최대 할인 금액이 필요해요");
        if (!rate && !free && (f.discountValue() == null || f.discountValue() < 10 || f.discountValue() % 10 != 0)) problems.add("할인 금액은 10원 단위로 10원 이상이에요");
        if (f.minOrder() < 0) problems.add("최소 주문 금액은 0원 이상이에요");
        boolean days = f.validDays() != null;
        if (days && f.validDays() < 1) problems.add("유효 일수는 1일 이상이에요");
        if (!days && (f.validFrom() == null || f.validTo() == null || !f.validTo().isAfter(f.validFrom()))) problems.add("유효 기간(시작 < 끝)을 넣어 주세요");
        if (!problems.isEmpty()) throw new BusinessRuleException(problems);

        List<Object[]> targets = new ArrayList<>();
        boolean anyInclude = false;
        for (TargetForm t : f.targets() == null ? List.<TargetForm>of() : f.targets()) {
            String key = t.key() == null ? "" : t.key().strip();
            if (key.isEmpty()) continue;
            Object[] row = switch (t.type() == null ? "" : t.type()) {
                case "CATEGORY" -> new Object[] { "COUPON_TARGET_TYPE.CATEGORY", jdbc.sql("SELECT category_id FROM category WHERE category_code = ?").param(key.toUpperCase())
                        .query(Long.class).optional().orElseThrow(() -> new BusinessRuleException("분류 코드 " + key + "가 없어요")), null, null, null, t.includeChildren() };
                case "PRODUCT" -> new Object[] { "COUPON_TARGET_TYPE.PRODUCT", null, jdbc.sql("SELECT product_id FROM product WHERE product_code = ?").param(key.toUpperCase())
                        .query(Long.class).optional().orElseThrow(() -> new BusinessRuleException("상품 코드 " + key + "가 없어요")), null, null, false };
                case "SEASON" -> {
                    if (!key.matches("\\d{4}(SS|FW)")) throw new BusinessRuleException("시즌은 2026SS처럼 적어 주세요");
                    yield new Object[] { "COUPON_TARGET_TYPE.SEASON", null, null, Integer.parseInt(key.substring(0, 4)), "SEASON_TERM." + key.substring(4), false };
                }
                default -> throw new BusinessRuleException("대상 종류를 골라 주세요");
            };
            targets.add(new Object[] { t.exclude() ? "INCLUDE_TYPE.EXCLUDE" : "INCLUDE_TYPE.INCLUDE", row });
            if (!t.exclude()) anyInclude = true;
        }

        String by = actor(admin);
        String codeNo = "CP" + jdbc.sql("SELECT DATE_FORMAT(NOW(), '%y%m%d')").query(String.class).single() + String.format("%04d", random.nextInt(10_000));
        jdbc.sql("""
                INSERT INTO coupon_policy (coupon_policy_code, coupon_name, coupon_purpose_type, coupon_kind_type, discount_type, discount_value,
                       max_discount_amount, min_order_amount, is_sale_item_allowed, is_first_purchase_only, target_scope_type, validity_type, valid_days,
                       valid_from, valid_to, issue_limit_type, display_text, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(codeNo, name, "COUPON_PURPOSE_TYPE." + f.purpose(), shipKind ? "COUPON_KIND_TYPE.SHIPPING" : "COUPON_KIND_TYPE.ORDER",
                        "COUPON_DISCOUNT_TYPE." + f.discountType(), free ? null : f.discountValue(),
                        rate ? f.maxDiscount() : null, f.minOrder(), shipKind || Boolean.TRUE.equals(f.saleItemAllowed()), f.firstPurchaseOnly(), anyInclude ? "COUPON_SCOPE_TYPE.TARGETED" : "COUPON_SCOPE_TYPE.ALL",
                        days ? "VALIDITY_TYPE.DAYS_FROM_ISSUE" : "VALIDITY_TYPE.FIXED_PERIOD", days ? f.validDays() : null,
                        days ? null : f.validFrom().atStartOfDay(), days ? null : f.validTo().atTime(23, 59, 59), "ISSUE_LIMIT_TYPE." + limit,
                        f.displayText() == null || f.displayText().isBlank() ? null : f.displayText().strip(), by, by).update();
        long id = benefits.lastId();
        int seq = 0;
        for (Object[] t : targets) {
            Object[] r = (Object[]) t[1];
            seq++;
            jdbc.sql("""
                    INSERT INTO coupon_policy_target (coupon_policy_id, coupon_target_seq, include_type, target_scope_type, category_id, is_include_children,
                           product_id, season_year, season_term, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""").params(id, seq, t[0], r[0], r[1], r[5], r[2], r[3], r[4], by, by).update();
        }
        return codeNo;
    }

    /** 발급 시작·일시 중지·종료. 가입·생일·정기·보상은 용도마다 발급 중 1개만 (uk_coupon_policy_2) */
    @Transactional
    public void setPolicyStatus(ActiveAdmin admin, String code, String action) {
        require(admin, COUPON_EDIT);
        String cur = jdbc.sql("SELECT status FROM coupon_policy WHERE coupon_policy_code = ? FOR UPDATE").param(code).query(String.class).optional()
                .orElseThrow(() -> new BusinessRuleException("쿠폰 정책을 찾을 수 없어요"));
        String next = switch (action == null ? "" : action) {
            case "START" -> {
                if (!Set.of("COUPON_POLICY_STATUS.DRAFT", "COUPON_POLICY_STATUS.PAUSED").contains(cur)) throw new BusinessRuleException("작성·일시 중지 상태에서만 발급을 시작해요");
                yield "COUPON_POLICY_STATUS.ISSUING";
            }
            case "PAUSE" -> {
                if (!"COUPON_POLICY_STATUS.ISSUING".equals(cur)) throw new BusinessRuleException("발급 중인 쿠폰만 멈출 수 있어요");
                yield "COUPON_POLICY_STATUS.PAUSED";
            }
            case "END" -> {
                if ("COUPON_POLICY_STATUS.ENDED".equals(cur)) throw new BusinessRuleException("이미 종료됐어요");
                yield "COUPON_POLICY_STATUS.ENDED";
            }
            default -> throw new BusinessRuleException("할 일을 골라 주세요");
        };
        try {
            jdbc.sql("UPDATE coupon_policy SET status = ?, issue_start_at = IF(? = 'COUPON_POLICY_STATUS.ISSUING' AND issue_start_at IS NULL, NOW(3), issue_start_at), updated_by = ? WHERE coupon_policy_code = ?")
                    .params(next, next, actor(admin), code).update();
        } catch (DuplicateKeyException e) {
            throw new BusinessRuleException("같은 용도로 발급 중인 쿠폰이 이미 있어요(가입·생일·정기는 용도마다, 보상은 주문·배송비 종류마다 1개). 그 쿠폰을 먼저 멈춰 주세요");
        }
    }

    public record IssueResult(int issued, List<String> skipped) {
    }

    /** 회원에게 직접 발급 (관리자 발급 = 사유 필수, BN-42). 회원 번호를 쉼표·줄바꿈으로 여러 명 */
    @Transactional
    public IssueResult issue(ActiveAdmin admin, String code, List<Long> memberIds, String reason) {
        require(admin, COUPON_ISSUE);
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) throw new BusinessRuleException("발급 사유를 적어 주세요");
        if (memberIds == null || memberIds.isEmpty() || memberIds.size() > 500) throw new BusinessRuleException("회원 번호를 1~500명 넣어 주세요");
        Map<String, Object> p = jdbc.sql("SELECT coupon_policy_id, status, issue_limit_type FROM coupon_policy WHERE coupon_policy_code = ?").param(code)
                .query().listOfRows().stream().findFirst().orElseThrow(() -> new BusinessRuleException("쿠폰 정책을 찾을 수 없어요"));
        if (!"COUPON_POLICY_STATUS.ISSUING".equals(p.get("status"))) throw new BusinessRuleException("발급 중인 쿠폰만 줄 수 있어요 (먼저 [발급 시작])");
        String by = actor(admin);
        LocalDate today = jdbc.sql("SELECT CURDATE()").query(LocalDate.class).single();   // DB 날짜 기준 (발급 회차: 생일 = 연, 정기 = 월)
        int ok = 0;
        List<String> skipped = new ArrayList<>();
        for (long m : memberIds.stream().distinct().toList()) {
            String st = jdbc.sql("SELECT status FROM member WHERE member_id = ?").param(m).query(String.class).optional().orElse(null);
            if (!"MEMBER_STATUS.ACTIVE".equals(st)) {
                skipped.add(m + "(회원 아님·정상 아님)");
                continue;
            }
            String round = switch ((String) p.get("issue_limit_type")) {
                case "ISSUE_LIMIT_TYPE.ONCE" -> "ONCE";
                case "ISSUE_LIMIT_TYPE.YEARLY" -> String.valueOf(today.getYear());
                case "ISSUE_LIMIT_TYPE.MONTHLY" -> today.toString().substring(0, 7);
                default -> "A" + System.currentTimeMillis() + "-" + random.nextInt(1_000_000);
            };
            try {
                benefits.issue(((Number) p.get("coupon_policy_id")).longValue(), m, round, "ISSUE_CHANNEL_TYPE.ADMIN", cut(why, 300), by);
                ok++;
            } catch (DuplicateKeyException e) {
                skipped.add(m + "(이미 받음)");
            }
        }
        return new IssueResult(ok, skipped);
    }

    public record IssueRow(long couponIssueId, long memberId, String memberName, String channel, String round, String status, LocalDateTime issuedAt,
                           LocalDateTime expiresAt, String reason, String orderNo) {
    }

    @Transactional(readOnly = true)
    public List<IssueRow> issues(ActiveAdmin admin, String code) {
        require(admin, VIEW);
        return jdbc.sql("""
                SELECT ci.coupon_issue_id, ci.member_id, cp2.name_masked, ch.admin_code_name, ci.issue_round, ci.status, ci.created_at, ci.expires_at,
                       COALESCE(ci.void_reason, ci.issue_reason),
                       (SELECT o.order_no FROM order_coupon_use u JOIN orders o ON o.order_id = u.order_id WHERE u.coupon_issue_id = ci.coupon_issue_id
                         ORDER BY u.created_at DESC LIMIT 1)
                  FROM coupon_issue ci JOIN coupon_policy cp ON cp.coupon_policy_id = ci.coupon_policy_id
                  LEFT JOIN customer_privacy cp2 ON cp2.customer_id = ci.member_id
                  JOIN common_code ch ON ch.code_id = ci.issue_channel_type
                 WHERE cp.coupon_policy_code = ? ORDER BY ci.coupon_issue_id DESC LIMIT 500""").param(code)
                .query((rs, i) -> new IssueRow(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5), code(rs.getString(6)),
                        ts(rs.getTimestamp(7)), ts(rs.getTimestamp(8)), rs.getString(9), rs.getString(10)))
                .list();
    }

    /** 잘못 준 쿠폰 회수 (사용 가능일 때만, 사유 필수) */
    @Transactional
    public void revoke(ActiveAdmin admin, long couponIssueId, String reason) {
        require(admin, COUPON_ISSUE);
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) throw new BusinessRuleException("회수 사유를 적어 주세요");
        int n = jdbc.sql("""
                UPDATE coupon_issue SET status = 'COUPON_ISSUE_STATUS.REVOKED', void_reason = ?, updated_by = ?
                 WHERE coupon_issue_id = ? AND status = 'COUPON_ISSUE_STATUS.AVAILABLE'""").params(cut(why, 300), actor(admin), couponIssueId).update();
        if (n == 0) throw new BusinessRuleException("사용 가능한 쿠폰만 회수할 수 있어요 (주문에 쓴 쿠폰은 주문을 취소해야 돌아와요)");
    }

    // ================================================================ 적립금

    public record EarningRow(long id, String type, long amount, long remaining, String status, LocalDateTime confirmedAt, LocalDateTime expiresAt,
                             String reason, String orderNo) {
    }

    public record LedgerRow(LocalDateTime at, long memberId, String memberName, String type, long change, long balanceAfter, String reason,
                            String orderNo, String by) {
    }

    public record MemberPoints(long memberId, String memberName, String memberStatus, long balance, long pending, List<EarningRow> earnings,
                               List<LedgerRow> ledger) {
    }

    @Transactional(readOnly = true)
    public MemberPoints memberPoints(ActiveAdmin admin, long memberId) {
        require(admin, VIEW);
        Map<String, Object> m = jdbc.sql("""
                SELECT m.status, p.name_masked, b.balance_point, b.pending_point FROM member m LEFT JOIN customer_privacy p ON p.customer_id = m.member_id
                  LEFT JOIN member_point_balance b ON b.member_id = m.member_id WHERE m.member_id = ?""").param(memberId).query().listOfRows().stream()
                .findFirst().orElseThrow(() -> new BusinessRuleException("회원 번호 " + memberId + "를 찾을 수 없어요"));
        List<EarningRow> earnings = jdbc.sql("""
                SELECT e.point_earning_id, t.admin_code_name, e.earn_amount, e.remaining_amount, s.admin_code_name, e.confirmed_at, e.expires_at,
                       e.earn_reason, o.order_no
                  FROM point_earning e JOIN common_code t ON t.code_id = e.earn_type JOIN common_code s ON s.code_id = e.status
                  LEFT JOIN orders o ON o.order_id = e.order_id WHERE e.member_id = ? ORDER BY e.point_earning_id DESC LIMIT 200""").param(memberId)
                .query((rs, i) -> new EarningRow(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4), rs.getString(5), ts(rs.getTimestamp(6)),
                        ts(rs.getTimestamp(7)), rs.getString(8), rs.getString(9)))
                .list();
        return new MemberPoints(memberId, (String) m.get("name_masked"), code((String) m.get("status")), BenefitService.num(m, "balance_point"),
                BenefitService.num(m, "pending_point"), earnings, ledger(memberId, 200));
    }

    /** 적립금 내역: 회원 지정이 없으면 전체 최근 200건 */
    @Transactional(readOnly = true)
    public List<LedgerRow> ledger(ActiveAdmin admin, Long memberId) {
        require(admin, VIEW);
        return ledger(memberId, 200);
    }

    private List<LedgerRow> ledger(Long memberId, int limit) {
        return jdbc.sql("""
                SELECT l.created_at, l.member_id, p.name_masked, t.admin_code_name, l.change_point, l.balance_after, l.tx_reason, o.order_no, l.created_by
                  FROM point_ledger l JOIN common_code t ON t.code_id = l.tx_type LEFT JOIN customer_privacy p ON p.customer_id = l.member_id
                  LEFT JOIN orders o ON o.order_id = l.order_id
                 WHERE (? IS NULL OR l.member_id = ?) ORDER BY l.point_ledger_id DESC LIMIT ?""").params(memberId, memberId, limit)
                .query((rs, i) -> new LedgerRow(ts(rs.getTimestamp(1)), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getLong(5), rs.getLong(6),
                        rs.getString(7), rs.getString(8), actorName(rs.getString(9))))
                .list();
    }

    // ================================================================ 회원 적립금 관리 (카페24 "회원 적립금 관리" 참고)

    /** 조회 기간 통계: 가용 = 원장(확정된 돈)의 증가·차감·합계, 미가용 = 적립 예정(구매 확정·리뷰 게시 전) 증가 */
    public record PointSummary(long availableIn, long availableOut, long availableNet, long pendingIn, long pendingCount) {
    }

    public record PendingRow(LocalDateTime at, long memberId, String memberName, String type, long amount, String reason, String orderNo,
                             String status) {
    }

    public record PointSearch(PointSummary summary, String tab, List<LedgerRow> ledger, List<PendingRow> pending, long total, int page, int totalPages) {
    }

    private static final int POINT_PAGE = 20;

    /**
     * @param tab AVAILABLE(가용 적립금 내역 = 원장) / PENDING(미가용 = 적립 예정)
     * @param type 원장 거래 구분(POINT_TX_TYPE 끝부분) 또는 적립 구분(POINT_EARN_TYPE 끝부분). 비우면 전체
     */
    @Transactional(readOnly = true)
    public PointSearch pointSearch(ActiveAdmin admin, LocalDate from, LocalDate to, Long memberId, String tab, String type, int page) {
        require(admin, VIEW);
        LocalDate t = to == null ? LocalDate.now() : to;
        LocalDate f = from == null ? t.minusDays(6) : from;
        if (f.isAfter(t)) throw new BusinessRuleException("시작일이 끝일보다 뒤예요");
        if (f.plusDays(366).isBefore(t)) throw new BusinessRuleException("기간은 1년까지 볼 수 있어요");
        if (type != null && !type.isBlank() && !type.matches("[A-Z_]{1,40}")) throw new BusinessRuleException("구분 값이 이상해요");
        String ty = type == null || type.isBlank() ? null : type;
        var sm = jdbc.sql("""
                SELECT IFNULL(SUM(CASE WHEN change_point > 0 THEN change_point END), 0) AS i, IFNULL(SUM(CASE WHEN change_point < 0 THEN -change_point END), 0) AS o
                  FROM point_ledger WHERE created_at >= ? AND created_at < ? + INTERVAL 1 DAY AND (? IS NULL OR member_id = ?)""")
                .params(f, t, memberId, memberId).query().singleRow();
        var pm = jdbc.sql("""
                SELECT IFNULL(SUM(earn_amount), 0) AS a, COUNT(*) AS c FROM point_earning
                 WHERE status = 'POINT_EARNING_STATUS.PENDING' AND created_at >= ? AND created_at < ? + INTERVAL 1 DAY AND (? IS NULL OR member_id = ?)""")
                .params(f, t, memberId, memberId).query().singleRow();
        long in = BenefitService.num(sm, "i"), out = BenefitService.num(sm, "o");
        PointSummary summary = new PointSummary(in, out, in - out, BenefitService.num(pm, "a"), BenefitService.num(pm, "c"));
        int p = Math.max(1, page);
        boolean pending = "PENDING".equals(tab);
        if (!pending) {
            String where = " WHERE l.created_at >= ? AND l.created_at < ? + INTERVAL 1 DAY AND (? IS NULL OR l.member_id = ?) AND (? IS NULL OR l.tx_type = CONCAT('POINT_TX_TYPE.', ?))";
            List<Object> params = new ArrayList<>(java.util.Arrays.asList(f, t, memberId, memberId, ty, ty));
            long total = jdbc.sql("SELECT COUNT(*) FROM point_ledger l" + where).params(params).query(Long.class).single();
            params.add(POINT_PAGE);
            params.add((p - 1) * POINT_PAGE);
            List<LedgerRow> rows = jdbc.sql("""
                    SELECT l.created_at, l.member_id, pv.name_masked, c.admin_code_name, l.change_point, l.balance_after, l.tx_reason, o.order_no, l.created_by
                      FROM point_ledger l JOIN common_code c ON c.code_id = l.tx_type LEFT JOIN customer_privacy pv ON pv.customer_id = l.member_id
                      LEFT JOIN orders o ON o.order_id = l.order_id""" + where + " ORDER BY l.point_ledger_id DESC LIMIT ? OFFSET ?")
                    .params(params)
                    .query((rs, i) -> new LedgerRow(ts(rs.getTimestamp(1)), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getLong(5), rs.getLong(6),
                            rs.getString(7), rs.getString(8), actorName(rs.getString(9))))
                    .list();
            return new PointSearch(summary, "AVAILABLE", rows, List.of(), total, p, (int) Math.max(1, (total + POINT_PAGE - 1) / POINT_PAGE));
        }
        String where = " WHERE e.status = 'POINT_EARNING_STATUS.PENDING' AND e.created_at >= ? AND e.created_at < ? + INTERVAL 1 DAY"
                + " AND (? IS NULL OR e.member_id = ?) AND (? IS NULL OR e.earn_type = CONCAT('POINT_EARN_TYPE.', ?))";
        List<Object> params = new ArrayList<>(java.util.Arrays.asList(f, t, memberId, memberId, ty, ty));
        long total = jdbc.sql("SELECT COUNT(*) FROM point_earning e" + where).params(params).query(Long.class).single();
        params.add(POINT_PAGE);
        params.add((p - 1) * POINT_PAGE);
        List<PendingRow> rows = jdbc.sql("""
                SELECT e.created_at, e.member_id, pv.name_masked, c.admin_code_name, e.earn_amount, e.earn_reason, o.order_no, s.admin_code_name
                  FROM point_earning e JOIN common_code c ON c.code_id = e.earn_type JOIN common_code s ON s.code_id = e.status
                  LEFT JOIN customer_privacy pv ON pv.customer_id = e.member_id LEFT JOIN orders o ON o.order_id = e.order_id""" + where
                        + " ORDER BY e.point_earning_id DESC LIMIT ? OFFSET ?")
                .params(params)
                .query((rs, i) -> new PendingRow(ts(rs.getTimestamp(1)), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getLong(5),
                        rs.getString(6), rs.getString(7), rs.getString(8)))
                .list();
        return new PointSearch(summary, "PENDING", List.of(), rows, total, p, (int) Math.max(1, (total + POINT_PAGE - 1) / POINT_PAGE));
    }

    /** 관리자 지급: 바로 확정, 유효기간 6개월(기타 적립). 구분 = 관리자·보상·이벤트, 사유 필수 (BN-74) */
    @Transactional
    public void grant(ActiveAdmin admin, long memberId, long amount, String type, String reason) {
        require(admin, POINT_EDIT);
        long limit = admin.limit(POINT_EDIT).longValue();   // 1회 지급 한도 = 역할 권한의 한도 값 (처음 50,000P, 2026-12-06 사용자 결정, AD-68)
        if (amount < 1 || amount > limit) throw new BusinessRuleException(String.format("지급은 1~%,dP예요 (내 역할의 1회 지급 한도)", limit));
        if (!Set.of("ADMIN", "COMPENSATION", "EVENT").contains(type)) throw new BusinessRuleException("지급 구분을 골라 주세요");
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) throw new BusinessRuleException("지급 사유를 적어 주세요");
        String st = jdbc.sql("SELECT status FROM member WHERE member_id = ?").param(memberId).query(String.class).optional().orElse(null);
        if (!"MEMBER_STATUS.ACTIVE".equals(st)) throw new BusinessRuleException("정상 회원에게만 지급할 수 있어요");
        String by = actor(admin);
        jdbc.sql("""
                INSERT INTO point_earning (member_id, earn_type, earn_amount, earn_reason, confirmed_at, expires_at, status, created_by, updated_by)
                VALUES (?, ?, ?, ?, NOW(3), TIMESTAMP(DATE(NOW() + INTERVAL 6 MONTH), '23:59:59'), 'POINT_EARNING_STATUS.CONFIRMED', ?, ?)""")
                .params(memberId, "POINT_EARN_TYPE." + type, amount, cut(why, 300), by, by).update();
        long earning = benefits.lastId();
        jdbc.sql("""
                INSERT INTO point_ledger (member_id, tx_type, change_point, point_earning_id, tx_reason, created_by, updated_by)
                VALUES (?, 'POINT_TX_TYPE.EARN_CONFIRM', ?, ?, ?, ?, ?)""").params(memberId, amount, earning, cut(why, 300), by, by).update();
    }

    /** 관리자 차감: 만료 가까운 적립 건부터, 적립 건마다 원장 1줄 (사유 필수) */
    @Transactional
    public void deduct(ActiveAdmin admin, long memberId, long amount, String reason) {
        require(admin, POINT_EDIT);
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) throw new BusinessRuleException("차감 사유를 적어 주세요");
        if (amount < 1) throw new BusinessRuleException("차감할 포인트를 넣어 주세요");
        String by = actor(admin);
        List<Map<String, Object>> earnings = jdbc.sql("""
                SELECT point_earning_id, remaining_amount FROM point_earning
                 WHERE member_id = ? AND status = 'POINT_EARNING_STATUS.CONFIRMED' AND remaining_amount > 0
                 ORDER BY expires_at, point_earning_id FOR UPDATE""").param(memberId).query().listOfRows();
        long have = earnings.stream().mapToLong(e -> BenefitService.num(e, "remaining_amount")).sum();
        if (have < amount) throw new BusinessRuleException(String.format("차감할 수 있는 적립금은 %,dP예요", have));
        long left = amount;
        for (var e : earnings) {
            if (left == 0) break;
            long take = Math.min(left, BenefitService.num(e, "remaining_amount"));
            try {
                jdbc.sql("""
                        INSERT INTO point_ledger (member_id, tx_type, change_point, point_earning_id, tx_reason, created_by, updated_by)
                        VALUES (?, 'POINT_TX_TYPE.ADMIN_DEDUCT', ?, ?, ?, ?, ?)""").params(memberId, -take, e.get("point_earning_id"), cut(why, 300), by, by).update();
            } catch (DataAccessException ex) {
                throw new BusinessRuleException("차감하지 못했어요 (주문에 잡아 둔 적립금이 있을 수 있어요)");
            }
            jdbc.sql("UPDATE point_earning SET status = 'POINT_EARNING_STATUS.USED_UP', updated_by = ? WHERE point_earning_id = ? AND remaining_amount = 0")
                    .params(by, e.get("point_earning_id")).update();
            left -= take;
        }
    }

    // ================================================================ 도우미

    private String actor(ActiveAdmin admin) {
        session.set(DbSession.ADMIN_ID, admin.adminId());
        return "ADMIN:" + admin.adminId();
    }

    private String actorName(String by) {
        if (by == null) return null;
        if (by.startsWith("ADMIN:")) {
            return jdbc.sql("SELECT admin_name FROM admin WHERE admin_id = ?").param(Long.parseLong(by.substring(6))).query(String.class).optional().orElse(by);
        }
        return by.startsWith("CUSTOMER") ? "고객" : "시스템";
    }

    static void require(ActiveAdmin admin, String roles) {
        if (admin == null || !admin.can(roles)) {
            throw new BusinessRuleException(VIEW.equals(roles) ? "혜택 관리는 최고 관리자·마케팅·고객센터·재무 역할만 볼 수 있어요"
                    : POINT_EDIT.equals(roles) ? "적립금 지급·차감은 최고 관리자·고객센터 역할만 할 수 있어요"
                    : COUPON_EDIT.equals(roles) ? "쿠폰 정책은 최고 관리자·마케팅 역할만 바꿀 수 있어요" : "쿠폰 발급은 최고 관리자·마케팅·고객센터 역할만 할 수 있어요");
        }
    }

    static String code(String id) {
        return id == null ? null : id.substring(id.indexOf('.') + 1);
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static LocalDateTime ts(java.sql.Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }
}
