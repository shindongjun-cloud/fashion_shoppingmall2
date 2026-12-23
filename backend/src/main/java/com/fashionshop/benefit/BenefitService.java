package com.fashionshop.benefit;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.common.error.BusinessRuleException;

/**
 * 혜택(적립금·쿠폰)의 주문 연결 부분. 주문·결제·환불 코드가 불러요.
 * DB 트리거가 하는 일: 구매 확정 → 적립 확정(T3), 취소·반품 → 적립 예정 취소(T3), 결제 완료 → 쿠폰 사용 완료(T1),
 * 결제 전 취소·만료 → 쿠폰 복원(T1), 포인트 원장 → 잔고·적립 건 남은 금액(T18), 쿠폰 사용 → 회원 쿠폰 상태(T19).
 * 여기서는 그 앞뒤(적립 예정 만들기, 주문서에서 쓰기·나누기, 결제 전 취소·환불 때 되돌리기)를 해요.
 */
@Service
public class BenefitService {

    /** 설정값 (축소 설계 07-benefit "설정값으로 옮긴 것") */
    public static final BigDecimal EARN_RATE = new BigDecimal("1.00");   // 구매 적립률 %
    public static final long POINT_MIN_HOLD = 1_000;                     // 1,000P 이상 있어야 사용
    public static final long POINT_UNIT = 10;                            // 10P 단위
    public static final long MIN_PAY = 100;                              // 포인트 상한 = 상품 − 쿠폰 − 100원 (BN-101)
    /** 주문당 사용 비율 상한 % (공통 코드 POINT_SETTING.USE_MAX_RATE, V43). 코드가 없거나 값이 이상하면 처음 값 30% */
    public static final int POINT_RATE_DEFAULT = 30;

    private final JdbcClient jdbc;

    public BenefitService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ================================================================ 주문서: 쓸 수 있는 쿠폰·적립금

    /** 주문할 물건 1개 (1개 = 1줄, 주문 상품과 같은 단위). price = 판매가, onSale = 할인 행사가 적용된 물건 */
    public record Unit(String productCode, long price, boolean onSale) {
        public Unit(String productCode, long price) {
            this(productCode, price, false);
        }
    }

    public record CouponOption(long couponIssueId, String name, String condition, long discount, LocalDateTime expiresAt, boolean usable,
                               String reason) {
    }

    /** coupons = 주문 쿠폰, shippingCoupons = 배송비 쿠폰 (주문마다 종류별 1장, BN-50) */
    /** pointMax = 쿠폰 없이 계산한 상한, pointRate = 주문당 사용 비율 상한 %(화면이 쿠폰을 고르면 다시 계산해요) */
    public record CheckoutBenefits(List<CouponOption> coupons, List<CouponOption> shippingCoupons, long pointBalance, long pointMax, int pointRate,
                                   String pointNote) {
    }

    /** 주문당 사용 비율 상한 % (1~100). 관리자가 기준 정보에서 바꿔요 */
    public int pointRate() {
        Integer v = jdbc.sql("SELECT MAX(CAST(setting_value AS SIGNED)) FROM common_code WHERE code_id = 'POINT_SETTING.USE_MAX_RATE'")
                .query(Integer.class).optional().orElse(null);
        return v == null || v < 1 || v > 100 ? POINT_RATE_DEFAULT : v;
    }

    /** 이 주문에서 쓸 수 있는 적립금 상한 (보유 제외). base = 상품 − 쿠폰. min(base − 100원, base × 비율), 10P 단위로 내림 (BN-101) */
    public static long pointCap(long base, int rate) {
        long byRate = base * rate / 100;
        return Math.max(0, Math.min(base - MIN_PAY, byRate) / POINT_UNIT * POINT_UNIT);
    }

    static final String ORDER_KIND = "COUPON_KIND_TYPE.ORDER";
    static final String SHIPPING_KIND = "COUPON_KIND_TYPE.SHIPPING";

    /** baseShippingFee = 기본 배송비(무료배송 기준 적용 뒤, 제주·도서산간 추가비 제외). 배송비 쿠폰은 이 금액까지만 깎아요 */
    @Transactional(readOnly = true)
    public CheckoutBenefits forCheckout(long memberId, List<Unit> units, long baseShippingFee) {
        long items = units.stream().mapToLong(Unit::price).sum();
        List<CouponOption> coupons = new ArrayList<>();
        List<CouponOption> shipping = new ArrayList<>();
        for (Map<String, Object> c : availableCoupons(memberId, true)) {
            Eval e = evaluate(memberId, c, units, baseShippingFee);
            (SHIPPING_KIND.equals(c.get("coupon_kind_type")) ? shipping : coupons).add(new CouponOption(num(c, "coupon_issue_id"),
                    (String) c.get("coupon_name"), condition(c), e.discount, ts(c.get("expires_at")), e.reason == null, e.reason));
        }
        java.util.Comparator<CouponOption> best = (a, b) -> Boolean.compare(b.usable(), a.usable()) != 0 ? Boolean.compare(b.usable(), a.usable())
                : Long.compare(b.discount(), a.discount());
        coupons.sort(best);
        shipping.sort(best);
        // 결제하지 않은 이전 주문이 잡고 있는 적립금은 새 주문을 만들 때 돌아와요 (OrderService.create 0단계)
        long balance = pointBalance(memberId) + jdbc.sql("""
                SELECT IFNULL(SUM(a.allocated_amount - a.restored_amount), 0) FROM point_usage_allocation a
                  JOIN point_ledger l ON l.point_ledger_id = a.point_ledger_id JOIN orders o ON o.order_id = l.order_id
                 WHERE o.customer_id = ? AND l.tx_type = 'POINT_TX_TYPE.USE' AND """ + " " + REPLACEABLE).param(memberId).query(Long.class).single();
        int rate = pointRate();
        long max = pointCap(items, rate);
        String note = balance < POINT_MIN_HOLD ? "적립금은 " + String.format("%,d", POINT_MIN_HOLD) + "P 이상 있을 때부터 쓸 수 있어요" : null;
        return new CheckoutBenefits(coupons, shipping, balance, Math.min(max, balance / POINT_UNIT * POINT_UNIT), rate, note);
    }

    /** 새 주문을 만들면 "새 주문으로 대체"로 닫히는 결제 대기 주문 (o = orders) */
    static final String REPLACEABLE = """
            o.status = 'ORDER_STATUS.PENDING' AND NOT EXISTS (SELECT 1 FROM payment p WHERE p.order_id = o.order_id
               AND (p.status = 'PAYMENT_STATUS.UNKNOWN' OR (p.status = 'PAYMENT_STATUS.IN_PROGRESS' AND p.pg_payment_key IS NOT NULL)))""";

    /** withReplaceable: 대체될 결제 대기 주문이 잡아 둔 쿠폰도 (주문서 화면용) */
    private List<Map<String, Object>> availableCoupons(long memberId, boolean withReplaceable) {
        String held = withReplaceable ? " OR (ci.status = 'COUPON_ISSUE_STATUS.RESERVED' AND EXISTS (SELECT 1 FROM order_coupon_use u"
                + " JOIN orders o ON o.order_id = u.order_id WHERE u.coupon_issue_id = ci.coupon_issue_id AND u.status = 'COUPON_USE_STATUS.RESERVED' AND "
                + REPLACEABLE + "))" : "";
        return jdbc.sql("""
                SELECT ci.coupon_issue_id, ci.expires_at, cp.coupon_policy_id, cp.coupon_name, cp.coupon_kind_type, cp.discount_type, cp.discount_value,
                       cp.max_discount_amount, cp.min_order_amount, cp.is_first_purchase_only, cp.target_scope_type, cp.is_sale_item_allowed
                  FROM coupon_issue ci JOIN coupon_policy cp ON cp.coupon_policy_id = ci.coupon_policy_id
                 WHERE ci.member_id = ? AND (ci.status = 'COUPON_ISSUE_STATUS.AVAILABLE'%s) AND ci.valid_from <= NOW(3) AND ci.expires_at > NOW(3)
                 ORDER BY ci.expires_at""".formatted(held)).param(memberId).query().listOfRows();
    }

    static String condition(Map<String, Object> c) {
        String d = switch ((String) c.get("discount_type")) {
            case "COUPON_DISCOUNT_TYPE.RATE" -> c.get("discount_value") + "% (최대 " + String.format("%,d", num(c, "max_discount_amount")) + "원)";
            case "COUPON_DISCOUNT_TYPE.AMOUNT" -> (SHIPPING_KIND.equals(c.get("coupon_kind_type")) ? "배송비 " : "") + String.format("%,d원", num(c, "discount_value"));
            default -> "배송비 무료";
        };
        long min = num(c, "min_order_amount");
        return d + (min > 0 ? " · " + String.format("%,d", min) + "원 이상" : "") + (Boolean.TRUE.equals(bool(c.get("is_first_purchase_only"))) ? " · 첫 구매" : "")
                + (Boolean.FALSE.equals(bool(c.get("is_sale_item_allowed"))) && !SHIPPING_KIND.equals(c.get("coupon_kind_type")) ? " · 할인 행사 상품 제외" : "");
    }

    private record Eval(long eligible, long discount, boolean[] mask, String reason) {
    }

    /**
     * 쿠폰 1장을 이 물건들에 쓰면: 대상 금액·할인·대상 줄. 못 쓰면 reason.
     * 배송비 쿠폰: 대상 상품 금액으로 최소 주문 조건을 보고, 할인 = 기본 배송비(무료) 또는 min(정액, 기본 배송비)
     */
    private Eval evaluate(long memberId, Map<String, Object> c, List<Unit> units, long baseShippingFee) {
        boolean[] mask = new boolean[units.size()];
        boolean ship = SHIPPING_KIND.equals(c.get("coupon_kind_type"));
        if (ship && baseShippingFee <= 0) return new Eval(0, 0, mask, "이미 무료배송이에요");
        Map<String, Boolean> byProduct = new HashMap<>();
        long eligible = 0;
        // 할인 상품 사용 가능 여부: 아니오면 할인 행사 상품은 대상에서 빠져요 (축소 설계 07-benefit 쿠폰 정책)
        boolean saleAllowed = Boolean.TRUE.equals(bool(c.get("is_sale_item_allowed")));
        boolean saleSkipped = false;
        for (int i = 0; i < units.size(); i++) {
            Unit u = units.get(i);
            boolean ok = byProduct.computeIfAbsent(u.productCode(), p -> targets(num(c, "coupon_policy_id"), (String) c.get("target_scope_type"), p));
            if (ok && u.onSale() && !saleAllowed) {
                ok = false;
                saleSkipped = true;
            }
            mask[i] = ok;
            if (ok) eligible += u.price();
        }
        if (eligible == 0) return new Eval(0, 0, mask, saleSkipped ? "할인 행사 상품에는 쓸 수 없는 쿠폰이에요" : "쿠폰을 쓸 수 있는 상품이 없어요");
        long min = num(c, "min_order_amount");
        if (eligible < min) return new Eval(eligible, 0, mask, String.format("대상 상품 %,d원 이상일 때 쓸 수 있어요", min));
        if (Boolean.TRUE.equals(bool(c.get("is_first_purchase_only")))) {
            long paid = jdbc.sql("SELECT COUNT(*) FROM orders WHERE customer_id = ? AND paid_at IS NOT NULL").param(memberId).query(Long.class).single();
            if (paid > 0) return new Eval(eligible, 0, mask, "첫 구매에만 쓸 수 있어요");
        }
        if (ship) {
            long d = "COUPON_DISCOUNT_TYPE.FREE_SHIPPING".equals(c.get("discount_type")) ? baseShippingFee : Math.min(num(c, "discount_value"), baseShippingFee);
            return new Eval(baseShippingFee, d, mask, null);
        }
        long discount = "COUPON_DISCOUNT_TYPE.RATE".equals(c.get("discount_type"))
                ? Math.min(eligible * num(c, "discount_value") / 100 / 10 * 10, num(c, "max_discount_amount"))
                : Math.min(num(c, "discount_value"), eligible);
        long items = units.stream().mapToLong(Unit::price).sum();
        discount = Math.min(discount, items - MIN_PAY);
        if (discount <= 0) return new Eval(eligible, 0, mask, "할인할 금액이 없어요");
        return new Eval(eligible, discount, mask, null);
    }

    /** 상품이 쿠폰 대상인지: 전체면 제외 목록만, 지정이면 포함 목록에 걸리고 제외에 안 걸려야 (카테고리는 하위 포함 옵션) */
    private boolean targets(long policyId, String scope, String productCode) {
        Map<String, Object> p = jdbc.sql("SELECT product_id, category_id, season_year, season_term FROM product WHERE product_code = ?")
                .param(productCode).query().singleRow();
        List<Map<String, Object>> rows = jdbc.sql("SELECT * FROM coupon_policy_target WHERE coupon_policy_id = ?").param(policyId).query().listOfRows();
        boolean included = "COUPON_SCOPE_TYPE.ALL".equals(scope);
        for (var t : rows) {
            boolean hit = switch ((String) t.get("target_scope_type")) {
                case "COUPON_TARGET_TYPE.PRODUCT" -> num(t, "product_id") == num(p, "product_id");
                case "COUPON_TARGET_TYPE.SEASON" -> num(t, "season_year") == num(p, "season_year") && String.valueOf(t.get("season_term")).equals(String.valueOf(p.get("season_term")));
                default -> categoryHit(num(t, "category_id"), Boolean.TRUE.equals(bool(t.get("is_include_children"))), num(p, "category_id"));
            };
            if (!hit) continue;
            if ("INCLUDE_TYPE.EXCLUDE".equals(t.get("include_type"))) return false;
            included = true;
        }
        return included;
    }

    private boolean categoryHit(long target, boolean children, long category) {
        if (target == category) return true;
        if (!children) return false;
        Long cur = category;
        for (int depth = 0; depth < 5 && cur != null; depth++) {
            cur = jdbc.sql("SELECT parent_category_id FROM category WHERE category_id = ?").param(cur).query(Long.class).optional().orElse(null);
            if (cur != null && cur == target) return true;
        }
        return false;
    }

    public long pointBalance(long memberId) {
        return jdbc.sql("SELECT IFNULL(MAX(balance_point - reserved_point), 0) FROM member_point_balance WHERE member_id = ?")
                .param(memberId).query(Long.class).single();
    }

    // ================================================================ 주문 만들기: 쿠폰·적립금 나누기

    /** 주문 1건의 혜택 계획: 물건(줄)마다 쿠폰 몫·포인트 몫. 주문 상품은 넣은 뒤 금액을 못 바꿔서(T3) 넣기 전에 계산해요 */
    public record Plan(Long couponIssueId, String couponKind, long couponEligible, long couponDiscount, long pointUse, long[] couponAlloc,
                       long[] pointAlloc, Long shippingCouponIssueId, long shippingEligible, long shippingDiscount) {
        public static Plan none(int n) {
            return new Plan(null, null, 0, 0, 0, new long[n], new long[n], null, 0, 0);
        }
    }

    @Transactional(readOnly = true)
    public Plan plan(long memberId, List<Unit> units, Long couponIssueId, Long shippingCouponIssueId, long pointUse, long baseShippingFee) {
        int n = units.size();
        long[] couponAlloc = new long[n];
        long[] pointAlloc = new long[n];
        long discount = 0;
        long eligible = 0;
        String kind = null;
        if (couponIssueId != null) {
            Map<String, Object> c = availableCoupons(memberId, false).stream().filter(r -> num(r, "coupon_issue_id") == couponIssueId).findFirst()
                    .orElseThrow(() -> new BusinessRuleException("그 쿠폰은 지금 쓸 수 없어요 (만료·사용됨). 새로고침해 주세요"));
            if (!ORDER_KIND.equals(c.get("coupon_kind_type"))) throw new BusinessRuleException("주문 쿠폰 자리에 배송비 쿠폰을 골랐어요. 새로고침해 주세요");
            Eval e = evaluate(memberId, c, units, baseShippingFee);
            if (e.reason != null) throw new BusinessRuleException("쿠폰을 쓸 수 없어요: " + e.reason);
            discount = e.discount;
            eligible = e.eligible;
            kind = (String) c.get("coupon_kind_type");
            spread(discount, units.stream().mapToLong(Unit::price).toArray(), e.mask, couponAlloc);
        }
        if (pointUse < 0) throw new BusinessRuleException("적립금 사용 금액이 올바르지 않아요");
        if (pointUse > 0) {
            if (pointUse % POINT_UNIT != 0) throw new BusinessRuleException("적립금은 " + POINT_UNIT + "P 단위로 쓸 수 있어요");
            long balance = pointBalance(memberId);
            if (balance < POINT_MIN_HOLD) throw new BusinessRuleException("적립금은 " + String.format("%,d", POINT_MIN_HOLD) + "P 이상 있을 때부터 쓸 수 있어요");
            if (pointUse > balance) throw new BusinessRuleException(String.format("쓸 수 있는 적립금은 %,dP예요", balance));
            long[] base = new long[n];
            for (int i = 0; i < n; i++) base[i] = units.get(i).price() - couponAlloc[i];
            long baseTotal = java.util.Arrays.stream(base).sum();
            if (pointUse > baseTotal - MIN_PAY) throw new BusinessRuleException(String.format("적립금은 상품 금액에서 쿠폰을 빼고 %,d원을 남긴 만큼까지 쓸 수 있어요", MIN_PAY));
            int rate = pointRate();
            long cap = pointCap(baseTotal, rate);
            if (pointUse > cap) throw new BusinessRuleException(String.format("적립금은 한 주문에 상품 금액(쿠폰 뺀 뒤)의 %d%%인 %,dP까지 쓸 수 있어요", rate, cap));
            boolean[] all = new boolean[n];
            java.util.Arrays.fill(all, true);
            spread(pointUse, base, all, pointAlloc);
        }
        long shipEligible = 0;
        long shipDiscount = 0;
        if (shippingCouponIssueId != null) {
            Map<String, Object> c = availableCoupons(memberId, false).stream().filter(r -> num(r, "coupon_issue_id") == shippingCouponIssueId).findFirst()
                    .orElseThrow(() -> new BusinessRuleException("그 배송비 쿠폰은 지금 쓸 수 없어요 (만료·사용됨). 새로고침해 주세요"));
            if (!SHIPPING_KIND.equals(c.get("coupon_kind_type"))) throw new BusinessRuleException("배송비 쿠폰 자리에 주문 쿠폰을 골랐어요. 새로고침해 주세요");
            Eval e = evaluate(memberId, c, units, baseShippingFee);
            if (e.reason != null) throw new BusinessRuleException("배송비 쿠폰을 쓸 수 없어요: " + e.reason);
            shipEligible = e.eligible;
            shipDiscount = e.discount;
        }
        return new Plan(couponIssueId, kind, eligible, discount, pointUse, couponAlloc, pointAlloc, shippingCouponIssueId, shipEligible, shipDiscount);
    }

    /** 금액을 대상 줄에 비율로 나눠요. 1원 단위 나머지는 남은 여유가 큰 줄부터 1원씩 */
    static void spread(long amount, long[] base, boolean[] mask, long[] out) {
        long total = 0;
        for (int i = 0; i < base.length; i++) if (mask[i]) total += base[i];
        if (total <= 0 || amount <= 0) return;
        long given = 0;
        for (int i = 0; i < base.length; i++) {
            if (!mask[i]) continue;
            out[i] = amount * base[i] / total;
            given += out[i];
        }
        while (given < amount) {
            int best = -1;
            for (int i = 0; i < base.length; i++) if (mask[i] && base[i] - out[i] > 0 && (best < 0 || base[i] - out[i] > base[best] - out[best])) best = i;
            if (best < 0) break;
            out[best]++;
            given++;
        }
    }

    /** 주문을 넣은 뒤: 쿠폰 사용 예정(T19가 회원 쿠폰을 "사용 예정"으로) + 포인트 사용 원장 1건 + 적립 건 배분(만료 가까운 순, BN-86) */
    public void record(long orderId, long memberId, Plan plan, String by) {
        if (plan.couponIssueId() != null && plan.couponDiscount() > 0) {
            jdbc.sql("""
                    INSERT INTO order_coupon_use (order_id, coupon_use_seq, coupon_issue_id, coupon_kind_type, eligible_amount, discount_amount, created_by, updated_by)
                    VALUES (?, 0, ?, ?, ?, ?, ?, ?)""")
                    .params(orderId, plan.couponIssueId(), plan.couponKind(), plan.couponEligible(), plan.couponDiscount(), by, by).update();
        }
        if (plan.shippingCouponIssueId() != null && plan.shippingDiscount() > 0) {
            jdbc.sql("""
                    INSERT INTO order_coupon_use (order_id, coupon_use_seq, coupon_issue_id, coupon_kind_type, eligible_amount, discount_amount, created_by, updated_by)
                    VALUES (?, 0, ?, 'COUPON_KIND_TYPE.SHIPPING', ?, ?, ?, ?)""")
                    .params(orderId, plan.shippingCouponIssueId(), plan.shippingEligible(), plan.shippingDiscount(), by, by).update();
        }
        if (plan.pointUse() > 0) {
            List<Map<String, Object>> earnings = jdbc.sql("""
                    SELECT point_earning_id, remaining_amount FROM point_earning
                     WHERE member_id = ? AND status = 'POINT_EARNING_STATUS.CONFIRMED' AND remaining_amount > 0 AND expires_at > NOW(3)
                     ORDER BY expires_at, point_earning_id FOR UPDATE""").param(memberId).query().listOfRows();
            long have = earnings.stream().mapToLong(e -> num(e, "remaining_amount")).sum();
            if (have < plan.pointUse()) throw new BusinessRuleException(String.format("쓸 수 있는 적립금이 %,dP예요. 새로고침해 주세요", have));
            jdbc.sql("""
                    INSERT INTO point_ledger (member_id, tx_type, change_point, order_id, tx_reason, created_by, updated_by)
                    VALUES (?, 'POINT_TX_TYPE.USE', ?, ?, '주문 사용', ?, ?)""").params(memberId, -plan.pointUse(), orderId, by, by).update();
            long ledgerId = lastId();
            long left = plan.pointUse();
            for (var e : earnings) {
                if (left == 0) break;
                long take = Math.min(left, num(e, "remaining_amount"));
                jdbc.sql("""
                        INSERT INTO point_usage_allocation (point_ledger_id, point_earning_id, allocated_amount, created_by, updated_by)
                        VALUES (?, ?, ?, ?, ?)""").params(ledgerId, e.get("point_earning_id"), take, by, by).update();
                left -= take;
            }
        }
    }

    /** 결제 완료: 물건마다 구매 적립 예정 (실결제 × 1%, 1P 미만 버림). 구매 확정 때 T3이 확정해요 */
    public void createPurchaseEarnings(long orderId, String by) {
        jdbc.sql("""
                INSERT IGNORE INTO point_earning (member_id, earn_type, earn_amount, order_id, order_item_seq, base_amount, applied_rate, status, created_by, updated_by)
                SELECT o.customer_id, 'POINT_EARN_TYPE.PURCHASE', FLOOR(oi.payment_amount * ? / 100), oi.order_id, oi.order_item_seq, oi.payment_amount, ?,
                       'POINT_EARNING_STATUS.PENDING', ?, ?
                  FROM order_item oi JOIN orders o ON o.order_id = oi.order_id
                 WHERE oi.order_id = ? AND o.orderer_type = 'CUSTOMER_TYPE.MEMBER' AND FLOOR(oi.payment_amount * ? / 100) >= 1""")
                .params(EARN_RATE, EARN_RATE, by, by, orderId, EARN_RATE).update();
    }

    /** 결제 만료 주문이 늦게 결제됐는데 그 사이 적립금을 돌려줬으면 완료하면 안 돼요 (돌려준 포인트를 또 쓸 수 있어서) → 보상 취소 */
    public boolean pointsReleased(long orderId) {
        return jdbc.sql("""
                SELECT COUNT(*) FROM point_ledger l JOIN point_usage_allocation a ON a.point_ledger_id = l.point_ledger_id
                 WHERE l.order_id = ? AND l.tx_type = 'POINT_TX_TYPE.USE' AND a.restored_amount > 0""").param(orderId).query(Long.class).single() > 0;
    }

    // ================================================================ 되돌리기

    /** 결제 전 취소·만료: 쓴 포인트 전부 환원 (쿠폰은 T1이 복원) */
    public void releaseUnpaid(long orderId, String by) {
        restorePoints(orderId, Long.MAX_VALUE, "결제 전 취소 환원", false, by);
    }

    /** 부분 반품 뒤 주문 쿠폰 조건이 깨지는 경우: 사용 순번, 남는 줄의 쿠폰 몫(차감액), 대상 상품이 하나도 안 남는지 */
    public record CouponUnmet(int couponUseSeq, long deduct, boolean noTargetLeft) {
    }

    /**
     * BN-61: leaving(이번 환불·취소로 나가는 줄)이 빠진 뒤에도 주문 쿠폰 조건(대상 상품 최소 금액)이 맞는지.
     * 깨지면 남는 줄의 쿠폰 몫을 돌려줘요. 남는 줄이 없으면(전체 반품) null — 그때는 그냥 복원해요
     */
    @Transactional(readOnly = true)
    public CouponUnmet couponUnmet(long orderId, java.util.Collection<Integer> leaving) {
        Map<String, Object> u = jdbc.sql("""
                SELECT u.coupon_use_seq, cp.coupon_policy_id, cp.target_scope_type, cp.min_order_amount, cp.is_sale_item_allowed
                  FROM order_coupon_use u JOIN coupon_issue ci ON ci.coupon_issue_id = u.coupon_issue_id
                  JOIN coupon_policy cp ON cp.coupon_policy_id = ci.coupon_policy_id
                 WHERE u.order_id = ? AND u.status = 'COUPON_USE_STATUS.USED' AND u.coupon_kind_type = 'COUPON_KIND_TYPE.ORDER'""")
                .param(orderId).query().listOfRows().stream().findFirst().orElse(null);
        if (u == null) return null;
        List<Map<String, Object>> kept = jdbc.sql("""
                SELECT order_item_seq, product_code, sale_price, coupon_allocated_amount, promotion_id FROM order_item
                 WHERE order_id = ? AND status NOT IN ('ORDER_ITEM_STATUS.CANCELED', 'ORDER_ITEM_STATUS.RETURNED')""")
                .param(orderId).query().listOfRows().stream()
                .filter(r -> !leaving.contains(((Number) r.get("order_item_seq")).intValue())).toList();
        if (kept.isEmpty()) return null;
        Map<String, Boolean> hit = new HashMap<>();
        long eligible = 0;
        long share = 0;
        for (var r : kept) {
            String code = (String) r.get("product_code");
            boolean saleOk = r.get("promotion_id") == null || Boolean.TRUE.equals(bool(u.get("is_sale_item_allowed")));
            if (saleOk && hit.computeIfAbsent(code, p -> targets(num(u, "coupon_policy_id"), (String) u.get("target_scope_type"), p))) eligible += num(r, "sale_price");
            share += num(r, "coupon_allocated_amount");
        }
        if (eligible > 0 && eligible >= num(u, "min_order_amount")) return null;
        return new CouponUnmet(((Number) u.get("coupon_use_seq")).intValue(), share, eligible == 0);
    }

    /** 이미 차감해 둔 쿠폰 몫 중 아직 돌려주지 않은 금액 (BN-60: 남은 줄까지 반품되면 돌려줘요) */
    public record ClawbackLeft(int couponUseSeq, long left) {
    }

    @Transactional(readOnly = true)
    public ClawbackLeft clawbackLeft(long orderId) {
        return jdbc.sql("""
                SELECT coupon_use_seq, clawback_amount - clawback_returned_amount FROM order_coupon_use
                 WHERE order_id = ? AND clawback_amount > clawback_returned_amount ORDER BY coupon_use_seq LIMIT 1""")
                .param(orderId).query((rs, i) -> new ClawbackLeft(rs.getInt(1), rs.getLong(2))).optional().orElse(null);
    }

    /**
     * 환불 완료(BN-113): 그 물건들의 포인트 몫 환원 + 쿠폰.
     * - 주문의 물건이 모두 취소·반품이면 쿠폰 복원 (이미 부분 반품으로 복원됐으면 그대로, BN-60)
     * - 이 환불에 쿠폰 차감이 있으면(고객 사유 부분 반품으로 조건 미달, BN-61) 차감액을 기록하고 쿠폰 복원
     * - 대상 상품이 하나도 안 남으면 사유와 상관없이 복원 (판매자 사유는 차감 없이 +7일)
     * - 이 환불에 차감 반환이 있으면 반환액 기록
     */
    public void onItemsRefunded(long orderId, long refundId, List<Integer> seqs, boolean sellerFault, String by) {
        if (seqs.isEmpty()) return;
        for (var r : jdbc.sql("""
                SELECT coupon_use_seq, refund_item_type, SUM(item_amount) AS amt FROM refund_item
                 WHERE refund_id = ? AND refund_item_type IN ('REFUND_ITEM_TYPE.COUPON_DEDUCT', 'REFUND_ITEM_TYPE.COUPON_DEDUCT_RETURN')
                 GROUP BY coupon_use_seq, refund_item_type""").param(refundId).query().listOfRows()) {
            boolean deduct = "REFUND_ITEM_TYPE.COUPON_DEDUCT".equals(r.get("refund_item_type"));
            jdbc.sql(deduct
                    ? """
                      UPDATE order_coupon_use SET clawback_amount = clawback_amount + ?, status = 'COUPON_USE_STATUS.RESTORED', restored_at = NOW(3),
                             restore_reason_type = 'COUPON_RESTORE_REASON_TYPE.PARTIAL_RETURN_UNMET', updated_by = ?
                       WHERE order_id = ? AND coupon_use_seq = ? AND status = 'COUPON_USE_STATUS.USED'"""
                    : "UPDATE order_coupon_use SET clawback_returned_amount = clawback_returned_amount + ?, updated_by = ? WHERE order_id = ? AND coupon_use_seq = ?")
                    .params(Math.abs(num(r, "amt")), by, orderId, r.get("coupon_use_seq")).update();
        }
        String in = String.join(",", seqs.stream().map(String::valueOf).toList());
        long points = jdbc.sql("SELECT IFNULL(SUM(point_allocated_amount), 0) FROM order_item WHERE order_id = ? AND order_item_seq IN (" + in + ")")
                .param(orderId).query(Long.class).single();
        if (points > 0) restorePoints(orderId, points, "상품 취소·반품 환원 (" + seqs.size() + "개)" + (sellerFault ? " · 판매자 사유 30일 연장" : ""), sellerFault, by);
        long open = jdbc.sql("""
                SELECT COUNT(*) FROM order_item WHERE order_id = ? AND status NOT IN ('ORDER_ITEM_STATUS.CANCELED', 'ORDER_ITEM_STATUS.RETURNED')""")
                .param(orderId).query(Long.class).single();
        if (open == 0) {
            jdbc.sql("""
                    UPDATE order_coupon_use SET status = 'COUPON_USE_STATUS.RESTORED', restored_at = NOW(3), restore_reason_type = ?, updated_by = ?
                     WHERE order_id = ? AND status = 'COUPON_USE_STATUS.USED'""")
                    .params(sellerFault ? "COUPON_RESTORE_REASON_TYPE.SELLER_FAULT" : "COUPON_RESTORE_REASON_TYPE.CUSTOMER_FULL_CANCEL", by, orderId).update();
        } else {
            CouponUnmet u = couponUnmet(orderId, List.of());
            if (u != null && u.noTargetLeft()) {
                jdbc.sql("""
                        UPDATE order_coupon_use SET status = 'COUPON_USE_STATUS.RESTORED', restored_at = NOW(3), restore_reason_type = ?, updated_by = ?
                         WHERE order_id = ? AND coupon_use_seq = ? AND status = 'COUPON_USE_STATUS.USED'""")
                        .params(sellerFault ? "COUPON_RESTORE_REASON_TYPE.SELLER_FAULT" : "COUPON_RESTORE_REASON_TYPE.PARTIAL_RETURN_UNMET", by, orderId,
                                u.couponUseSeq()).update();
            }
        }
    }

    /** 판매자 사유 환원 연장 일수 (설정값: 포인트 30일) */
    public static final int SELLER_FAULT_POINT_DAYS = 30;

    /**
     * 포인트 환원: 사용 배분의 역순(만료가 먼 적립 건부터)으로 되돌려요.
     * - 보통: 원래 적립 건에 되돌려요. 이미 만료·회수됐으면 환원 + 같은 금액 소멸 "짝"을 남겨 잔고는 그대로 (BN-76, BN-84)
     * - 판매자 사유(extend): 원래 적립 건 대신 "사용 환원" 적립 건을 새로 만들어 거기로 돌려줘요.
     *   만료 = max(원래 만료, 오늘) + 30일 (그날 23:59:59). 원래 건이 만료됐어도 소멸 짝 없이 살아 있는 포인트로 돌아와요
     */
    private void restorePoints(long orderId, long limit, String reason, boolean extend, String by) {
        List<Map<String, Object>> allocs = jdbc.sql("""
                SELECT a.point_ledger_id, a.point_earning_id, a.allocated_amount - a.restored_amount AS left_amount, l.member_id
                  FROM point_usage_allocation a JOIN point_ledger l ON l.point_ledger_id = a.point_ledger_id
                  JOIN point_earning e ON e.point_earning_id = a.point_earning_id
                 WHERE l.order_id = ? AND l.tx_type = 'POINT_TX_TYPE.USE' AND a.allocated_amount > a.restored_amount
                 ORDER BY e.expires_at DESC, e.point_earning_id DESC FOR UPDATE""").param(orderId).query().listOfRows();
        long left = limit;
        for (var a : allocs) {
            if (left <= 0) break;
            long amt = Math.min(left, num(a, "left_amount"));
            long member = num(a, "member_id");
            long earning = num(a, "point_earning_id");
            long useLedger = num(a, "point_ledger_id");
            long target = earning;
            if (extend) {
                // 1442 피하기: 원래 만료일을 먼저 읽고 INSERT … VALUES
                LocalDateTime origExp = jdbc.sql("SELECT expires_at FROM point_earning WHERE point_earning_id = ?").param(earning).query(LocalDateTime.class).single();
                LocalDateTime dbNow = jdbc.sql("SELECT NOW(3)").query(LocalDateTime.class).single();   // DB 시계 기준
                LocalDateTime base = origExp.isAfter(dbNow) ? origExp : dbNow;
                LocalDateTime exp = base.toLocalDate().plusDays(SELLER_FAULT_POINT_DAYS).atTime(23, 59, 59);
                jdbc.sql("""
                        INSERT INTO point_earning (member_id, earn_type, earn_amount, remaining_amount, source_ledger_id, earn_reason, confirmed_at, expires_at,
                                                   status, created_by, updated_by)
                        VALUES (?, 'POINT_EARN_TYPE.USAGE_RESTORE', ?, 0, ?, '판매자 사유 환원(30일 연장)', NOW(3), ?, 'POINT_EARNING_STATUS.CONFIRMED', ?, ?)""")
                        .params(member, amt, useLedger, exp, by, by).update();
                target = lastId();
            }
            jdbc.sql("""
                    INSERT INTO point_ledger (member_id, tx_type, change_point, order_id, point_earning_id, original_ledger_id, tx_reason, created_by, updated_by)
                    VALUES (?, 'POINT_TX_TYPE.USE_RESTORE', ?, ?, ?, ?, ?, ?, ?)""").params(member, amt, orderId, target, useLedger, reason, by, by).update();
            long restoreId = lastId();
            jdbc.sql("UPDATE point_usage_allocation SET restored_amount = restored_amount + ?, updated_by = ? WHERE point_ledger_id = ? AND point_earning_id = ?")
                    .params(amt, by, useLedger, earning).update();
            String st = jdbc.sql("SELECT status FROM point_earning WHERE point_earning_id = ?").param(target).query(String.class).single();
            if (!st.equals("POINT_EARNING_STATUS.CONFIRMED") && !st.equals("POINT_EARNING_STATUS.USED_UP")) {
                jdbc.sql("""
                        INSERT INTO point_ledger (member_id, tx_type, change_point, order_id, point_earning_id, original_ledger_id, tx_reason, created_by, updated_by)
                        VALUES (?, ?, ?, ?, ?, ?, '만료·회수된 적립 건 환원의 짝', ?, ?)""")
                        .params(member, st.equals("POINT_EARNING_STATUS.CLAWED_BACK") ? "POINT_TX_TYPE.CLAWBACK" : "POINT_TX_TYPE.EXPIRE", -amt, orderId,
                                earning, restoreId, by, by).update();
            }
            left -= amt;
        }
    }

    // ================================================================ 탈퇴

    /**
     * 탈퇴 완료: 적립 예정 취소, 남은 적립금 탈퇴 소멸(적립 건마다 원장 1줄, 만료 가까운 순), 쓸 수 있는 쿠폰 소멸, 잔고 "탈퇴 소멸".
     * 결제 대기 주문이 잡아 둔 적립금(사용 예정)은 건드리지 않아요 — 그 주문이 닫히며 돌아온 뒤에는 남아요(검증 필요: 탈퇴 보류 C-51이 아직 없어요)
     */
    public void voidOnWithdraw(long memberId, String by) {
        jdbc.sql("UPDATE point_earning SET status = 'POINT_EARNING_STATUS.CANCELED', updated_by = ? WHERE member_id = ? AND status = 'POINT_EARNING_STATUS.PENDING'")
                .params(by, memberId).update();
        long canVoid = jdbc.sql("SELECT IFNULL(MAX(balance_point - reserved_point), 0) FROM member_point_balance WHERE member_id = ? FOR UPDATE")
                .param(memberId).query(Long.class).single();
        List<Map<String, Object>> earnings = jdbc.sql("""
                SELECT point_earning_id, remaining_amount FROM point_earning
                 WHERE member_id = ? AND status = 'POINT_EARNING_STATUS.CONFIRMED' AND remaining_amount > 0
                 ORDER BY expires_at, point_earning_id FOR UPDATE""").param(memberId).query().listOfRows();
        for (var e : earnings) {
            long take = Math.min(num(e, "remaining_amount"), canVoid);
            if (take <= 0) break;
            jdbc.sql("""
                    INSERT INTO point_ledger (member_id, tx_type, change_point, point_earning_id, tx_reason, created_by, updated_by)
                    VALUES (?, 'POINT_TX_TYPE.WITHDRAW_VOID', ?, ?, '탈퇴 소멸', ?, ?)""").params(memberId, -take, e.get("point_earning_id"), by, by).update();
            canVoid -= take;
            if (take == num(e, "remaining_amount")) {
                jdbc.sql("UPDATE point_earning SET status = 'POINT_EARNING_STATUS.VOIDED_WITHDRAW', updated_by = ? WHERE point_earning_id = ?")
                        .params(by, e.get("point_earning_id")).update();
            }
        }
        jdbc.sql("""
                UPDATE coupon_issue SET status = 'COUPON_ISSUE_STATUS.VOIDED_WITHDRAW', void_reason = '회원 탈퇴', updated_by = ?
                 WHERE member_id = ? AND status = 'COUPON_ISSUE_STATUS.AVAILABLE'""").params(by, memberId).update();
        jdbc.sql("""
                UPDATE member_point_balance SET status = 'POINT_BALANCE_STATUS.WITHDRAWN', updated_by = ?
                 WHERE member_id = ? AND balance_point = 0 AND reserved_point = 0 AND pending_point = 0""").params(by, memberId).update();
    }

    // ================================================================ 가입 쿠폰

    /** 발급 중인 가입 쿠폰이 있으면 1장 (최근 탈퇴 후 재가입이면 주지 않아요, BN-41) */
    public void issueSignupCoupon(long memberId, boolean recentRejoin) {
        if (recentRejoin) return;
        var policy = jdbc.sql("""
                SELECT coupon_policy_id FROM coupon_policy WHERE coupon_purpose_type = 'COUPON_PURPOSE_TYPE.SIGNUP' AND status = 'COUPON_POLICY_STATUS.ISSUING'
                   AND (issue_start_at IS NULL OR issue_start_at <= NOW(3)) AND (issue_end_at IS NULL OR issue_end_at > NOW(3))""")
                .query(Long.class).optional();
        if (policy.isEmpty()) return;
        issue(policy.get(), memberId, "ONCE", "ISSUE_CHANNEL_TYPE.AUTO", null, "CUSTOMER:" + memberId);
    }

    /** 쿠폰 1장 발급 (유효기간: 발급일 + N일이면 그날 끝까지, 고정 기간이면 그 기간) */
    public long issue(long policyId, long memberId, String round, String channel, String reason, String by) {
        Map<String, Object> p = jdbc.sql("SELECT * FROM coupon_policy WHERE coupon_policy_id = ?").param(policyId).query().singleRow();
        boolean days = "VALIDITY_TYPE.DAYS_FROM_ISSUE".equals(p.get("validity_type"));
        String from = days ? "NOW(3)" : "?";
        String to = days ? "TIMESTAMP(DATE(NOW() + INTERVAL ? DAY), '23:59:59')" : "?";
        List<Object> params = new ArrayList<>(List.of(policyId, p.get("coupon_purpose_type"), memberId, round, channel));
        params.add(reason);
        if (!days) params.add(p.get("valid_from"));
        params.add(days ? p.get("valid_days") : p.get("valid_to"));
        params.add(days ? p.get("valid_days") : p.get("valid_to"));
        params.add(by);
        params.add(by);
        jdbc.sql("""
                INSERT INTO coupon_issue (coupon_policy_id, coupon_purpose_type, member_id, issue_round, issue_channel_type, issue_reason, valid_from,
                                          expires_at, original_expires_at, status_changed_at, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, %s, %s, %s, NOW(3), ?, ?)""".formatted(from, to, to)).params(params).update();
        return lastId();
    }

    // ================================================================ 고객: 내 적립금·쿠폰

    public record PointLine(LocalDateTime at, String type, long change, long balanceAfter, String reason, String orderNo) {
    }

    public record MyCoupon(long couponIssueId, String name, String condition, String status, LocalDateTime expiresAt) {
    }

    public record MyBenefits(long balance, long pending, long expiringSoon, List<PointLine> ledger, List<MyCoupon> coupons, int pointRate) {
    }

    @Transactional(readOnly = true)
    public MyBenefits mine(long memberId) {
        Map<String, Object> b = jdbc.sql("SELECT balance_point, pending_point FROM member_point_balance WHERE member_id = ?").param(memberId)
                .query().listOfRows().stream().findFirst().orElse(Map.of());
        long soon = jdbc.sql("""
                SELECT IFNULL(SUM(remaining_amount), 0) FROM point_earning WHERE member_id = ? AND status = 'POINT_EARNING_STATUS.CONFIRMED'
                   AND expires_at <= NOW(3) + INTERVAL 30 DAY""").param(memberId).query(Long.class).single();
        List<PointLine> ledger = jdbc.sql("""
                SELECT l.created_at, COALESCE(c.customer_code_name, c.admin_code_name), l.change_point, l.balance_after, l.tx_reason, o.order_no FROM point_ledger l
                  JOIN common_code c ON c.code_id = l.tx_type LEFT JOIN orders o ON o.order_id = l.order_id
                 WHERE l.member_id = ? ORDER BY l.point_ledger_id DESC LIMIT 50""").param(memberId)
                .query((rs, i) -> new PointLine(ts(rs.getTimestamp(1)), rs.getString(2), rs.getLong(3), rs.getLong(4), rs.getString(5), rs.getString(6)))
                .list();
        List<MyCoupon> coupons = new ArrayList<>();
        for (var r : jdbc.sql("""
                SELECT ci.coupon_issue_id, cp.coupon_name, cp.coupon_kind_type, cp.discount_type, cp.discount_value, cp.max_discount_amount, cp.min_order_amount,
                       cp.is_first_purchase_only, cp.is_sale_item_allowed, ci.status, ci.expires_at
                  FROM coupon_issue ci JOIN coupon_policy cp ON cp.coupon_policy_id = ci.coupon_policy_id
                 WHERE ci.member_id = ? AND (ci.status IN ('COUPON_ISSUE_STATUS.AVAILABLE', 'COUPON_ISSUE_STATUS.RESERVED') OR ci.status_changed_at > NOW(3) - INTERVAL 90 DAY)
                 ORDER BY ci.status = 'COUPON_ISSUE_STATUS.AVAILABLE' DESC, ci.expires_at""").param(memberId).query().listOfRows()) {
            String st = (String) r.get("status");
            coupons.add(new MyCoupon(num(r, "coupon_issue_id"), (String) r.get("coupon_name"), condition(r), st.substring(st.indexOf('.') + 1), ts(r.get("expires_at"))));
        }
        return new MyBenefits(b.isEmpty() ? 0 : num(b, "balance_point"), b.isEmpty() ? 0 : num(b, "pending_point"), soon, ledger, coupons, pointRate());
    }

    // ================================================================ 정기 작업: 소멸·만료

    /** 만료된 적립 건 소멸 + 기한 지난 쿠폰 만료. 돌려준 값 = 처리한 건 수 */
    public int expire(String by) {
        int n = 0;
        for (var e : jdbc.sql("""
                SELECT point_earning_id, member_id, remaining_amount FROM point_earning
                 WHERE status = 'POINT_EARNING_STATUS.CONFIRMED' AND expires_at < NOW(3) LIMIT 500""").query().listOfRows()) {
            long remain = num(e, "remaining_amount");
            if (remain > 0) {
                jdbc.sql("""
                        INSERT INTO point_ledger (member_id, tx_type, change_point, point_earning_id, tx_reason, created_by, updated_by)
                        VALUES (?, 'POINT_TX_TYPE.EXPIRE', ?, ?, '유효기간 만료 소멸', ?, ?)""").params(e.get("member_id"), -remain, e.get("point_earning_id"), by, by).update();
            }
            jdbc.sql("UPDATE point_earning SET status = 'POINT_EARNING_STATUS.EXPIRED', updated_by = ? WHERE point_earning_id = ?")
                    .params(by, e.get("point_earning_id")).update();
            n++;
        }
        n += jdbc.sql("UPDATE coupon_issue SET status = 'COUPON_ISSUE_STATUS.EXPIRED', updated_by = ? WHERE status = 'COUPON_ISSUE_STATUS.AVAILABLE' AND expires_at <= NOW(3)")
                .param(by).update();
        return n;
    }

    // ================================================================ 도우미

    long lastId() {
        return jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
    }

    static long num(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v == null ? 0 : ((Number) v).longValue();
    }

    static Boolean bool(Object v) {
        if (v == null) return null;
        if (v instanceof Boolean b) return b;
        return ((Number) v).intValue() != 0;
    }

    static LocalDateTime ts(Object v) {
        if (v == null) return null;
        if (v instanceof LocalDateTime t) return t;
        return ((java.sql.Timestamp) v).toLocalDateTime();
    }

    static Set<String> set(String... s) {
        return new HashSet<>(List.of(s));
    }
}
