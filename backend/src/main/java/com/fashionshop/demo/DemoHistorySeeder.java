package com.fashionshop.demo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.admin.AdminCustomerService;
import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.agent.AgentService;
import com.fashionshop.benefit.AdminBenefitService;
import com.fashionshop.benefit.AdminBenefitService.PolicyForm;
import com.fashionshop.benefit.AdminBenefitService.TargetForm;
import com.fashionshop.benefit.AdminPromotionService;
import com.fashionshop.benefit.AdminPromotionService.ActionRequest;
import com.fashionshop.benefit.AdminPromotionService.ProductsRequest;
import com.fashionshop.benefit.AdminPromotionService.PromotionForm;
import com.fashionshop.benefit.BenefitJobs;
import com.fashionshop.benefit.BenefitService;
import com.fashionshop.benefit.BenefitService.CouponOption;
import com.fashionshop.cart.CartService;
import com.fashionshop.common.SeedGate;
import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.common.db.DbClock;
import com.fashionshop.customer.CustomerAccountService.AddressForm;
import com.fashionshop.customer.CustomerSessionService;
import com.fashionshop.inventory.AdminInventoryService;
import com.fashionshop.order.AdminOrderQueryService;
import com.fashionshop.order.AdminOrderService;
import com.fashionshop.order.AdminReturnService;
import com.fashionshop.order.AdminShippingService;
import com.fashionshop.order.ClaimService;
import com.fashionshop.order.ClaimService.ClaimRequest;
import com.fashionshop.order.ClaimService.RequestItem;
import com.fashionshop.order.GuestOrderService;
import com.fashionshop.order.GuestOrderService.GuestCreateRequest;
import com.fashionshop.order.OrderService;
import com.fashionshop.order.OrderService.CreateRequest;
import com.fashionshop.payment.PaymentService;
import com.fashionshop.purchase.PartnerService;
import com.fashionshop.purchase.PurchaseOrderService;
import com.fashionshop.review.ReviewService;
import com.fashionshop.review.ReviewService.ReviewForm;

/**
 * 데모 "1년 운영 기록": 2026-01-01부터 오늘까지 쇼핑몰을 운영한 것처럼 주문을 날짜별로 만들어요 (주문이 하나도 없을 때만, 데모 프로필).
 * DB 시계({@link DbClock})를 그 시각으로 돌려 놓고 진짜 서비스를 그대로 불러서, 주문·결제·출고·배송·구매 확정·리뷰·취소·반품·교환·환불·
 * 적립금·쿠폰·재고 기록이 모두 그날 날짜로 실제 규칙대로 남아요.
 * 모든 일은 시각 순서대로 한 줄로 처리해요(적립금 잔액·재고 원장이 순서대로 쌓이게). 오늘 이후의 일은 만들지 않아요 → 최근 주문은 배송 중 등으로 남아요.
 * 만드는 동안에는 정기 작업을 멈추고({@link SeedGate}), 자동 구매 확정·적립금/쿠폰 만료는 매일 새벽 일로 직접 돌려요.
 * 운영 일도 같이 만들어요: 할인 행사(계절별 8개), 쿠폰(매달 회원 쿠폰·불량 보상), 담아 두기만 한 장바구니, 평일 관리자 접속,
 * 고객 상담 메모·개인정보 열람 기록, 사진 리뷰, 월말 재고 실사·불량 조정(다른 관리자 승인). AI 에이전트는 이용 약관이 오늘 시작이라 오늘 출시로 만들어요.
 * 한계: 지금 탈퇴·정지 상태인 회원은 주문하지 않아요(고객 기록을 먼저 다 만든 뒤에 주문을 만들어서). 주소는 지금 있는 배송지를 써요.
 * <p>
 * 빈 날 채우기({@link #catchUp}): 기록을 만든 뒤 날짜가 지나면 마지막 주문 뒤부터 지금까지만 같은 규칙으로 이어서 만들어요(지우지 않음).
 * 서버를 켤 때 마지막 활동(주문·로그인)이 정한 시간(기본 3시간, shop.demo.history-catch-up-minutes) 넘게 지났으면 돌아요. 행사·쿠폰 정책·거래처는 이미 있는 것을 쓰고, 새 가입 회원은 만들지 않아요.
 */
@Component
@Profile("demo")
public class DemoHistorySeeder {

    private static final Logger log = LoggerFactory.getLogger(DemoHistorySeeder.class);
    private static final LocalDate START = LocalDate.of(2026, 1, 1);
    private static final String JOB_BY = "SYSTEM:JOB";
    /** 포장·불량 사진 자리: 가장 작은 JPEG */
    private static final byte[] JPEG = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10, 'J', 'F', 'I', 'F', 0, (byte) 0xFF, (byte) 0xD9 };
    /** 회원 1명이 하루에 주문할 확률 (평균 약 33일에 한 번) */
    private static final double DAILY_RATE = 0.03;
    /** 월별 가중치: 1~2월 겨울 세일, 여름 비수기, 11월 블랙프라이데이·12월 연말 */
    private static final double[] MONTH = {1.15, 0.95, 1.0, 1.0, 0.95, 0.85, 0.8, 0.85, 1.0, 1.1, 1.35, 1.25};
    /** 시간대 가중치 (0~23시): 점심·저녁·밤에 많이 */
    private static final int[] HOUR = {4, 2, 1, 1, 1, 1, 1, 2, 4, 5, 6, 7, 9, 9, 7, 7, 7, 8, 9, 11, 13, 14, 13, 8};
    private static final String[] CANCEL_REASONS = { "다른 사이즈로 다시 주문할게요", "배송이 오래 걸릴 것 같아요", "같은 상품을 더 싸게 찾았어요",
            "실수로 주문했어요", "색상을 바꾸고 싶어요" };
    private static final String[] SURNAMES = { "김", "이", "박", "최", "정", "강", "조", "윤", "장", "임" };
    private static final String[] GIVEN = { "민준", "서연", "도윤", "지우", "하준", "서윤", "시우", "하은", "지호", "수아", "준서", "지민" };

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final DbClock clock;
    private final CartService cart;
    private final OrderService orders;
    private final PaymentService payments;
    private final AdminOrderService adminOrders;
    private final AdminShippingService shipping;
    private final ReviewService reviews;
    private final ClaimService claims;
    private final AdminReturnService returns;
    private final GuestOrderService guests;
    private final CustomerSessionService sessions;
    private final AdminInventoryService inventory;
    private final BenefitJobs benefitJobs;
    private final AdminPromotionService promos;
    private final AdminBenefitService coupons;
    private final AdminOrderQueryService orderQuery;
    private final AdminCustomerService customers;
    private final AgentService agents;
    private final CryptoService crypto;
    private final PartnerService partnerService;
    private final PurchaseOrderService purchases;
    /** 데모 거래처 이름 → 거래처ID (1월 2일에 등록) */
    private final Map<String, Long> partnerIds = new HashMap<>();

    public DemoHistorySeeder(JdbcClient jdbc, TransactionTemplate tx, DbClock clock, CartService cart, OrderService orders, PaymentService payments,
                             AdminOrderService adminOrders, AdminShippingService shipping, ReviewService reviews, ClaimService claims,
                             AdminReturnService returns, GuestOrderService guests, CustomerSessionService sessions, AdminInventoryService inventory,
                             BenefitJobs benefitJobs, AdminPromotionService promos, AdminBenefitService coupons, AdminOrderQueryService orderQuery,
                             AdminCustomerService customers, AgentService agents, CryptoService crypto, PartnerService partnerService,
                             PurchaseOrderService purchases) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.clock = clock;
        this.cart = cart;
        this.orders = orders;
        this.payments = payments;
        this.adminOrders = adminOrders;
        this.shipping = shipping;
        this.reviews = reviews;
        this.claims = claims;
        this.returns = returns;
        this.guests = guests;
        this.sessions = sessions;
        this.inventory = inventory;
        this.benefitJobs = benefitJobs;
        this.promos = promos;
        this.coupons = coupons;
        this.orderQuery = orderQuery;
        this.customers = customers;
        this.agents = agents;
        this.crypto = crypto;
        this.partnerService = partnerService;
        this.purchases = purchases;
    }

    // ------------------------------------------------------------------ 일정표

    /** 할 일 1개: 시각 순서, 같은 시각이면 넣은 순서 */
    private record Ev(LocalDateTime at, long seq, String kind, Runnable action) {
    }

    private final PriorityQueue<Ev> queue = new PriorityQueue<>(Comparator.comparing(Ev::at).thenComparingLong(Ev::seq));
    private long seq;
    private LocalDateTime begin;
    private LocalDateTime end;

    private void at(LocalDateTime when, String kind, Runnable action) {
        if (when.isAfter(end)) return;   // 오늘 이후의 일은 만들지 않아요
        if (when.isBefore(begin)) return;   // 빈 날 채우기: 이미 기록이 있는 시각은 건너뛰어요
        queue.add(new Ev(when, seq++, kind, action));
    }

    private record Member(long id, LocalDateTime joinedAt, double weight, String ip) {
    }

    private record Sku(long skuId, String skuCode, long productId, String topCode, LocalDateTime saleStart) {
    }

    /** 주문 1건의 흐름 */
    private static final class Flow {
        final long customerId;
        final boolean guest;
        final double fate;
        String orderNo;
        String shipmentNo;
        String claimNo;
        String exchangeSkuCode;
        String exchangeShipmentNo;

        Flow(long customerId, boolean guest, double fate) {
            this.customerId = customerId;
            this.guest = guest;
            this.fate = fate;
        }
    }

    private Random r;
    private ActiveAdmin admin;
    private List<Member> members;
    private List<Sku> skus;
    private Map<Long, Double> productWeight;
    private final Map<String, Set<String>> usedTexts = new HashMap<>();
    private final Map<String, Integer> counts = new HashMap<>();
    private final Map<String, Integer> failures = new HashMap<>();
    private long tracking = 600_000_000_000L;
    /** 둘째 관리자: 재고 조정 승인 (만든 사람과 다른 관리자) */
    private ActiveAdmin admin2;
    private String regularCoupon;
    private String compensationCoupon;
    /** 관리자 사무실 IP (허용 IP 세션이어야 개인정보를 볼 수 있어요, AD-48) */
    private static final String OFFICE_IP = "121.134.10.25";
    /** 상품 사진 폴더 (리뷰 사진으로 씀). 백엔드는 backend/ 에서 실행해요 */
    private static final Path PUBLIC = Path.of("..", "frontend", "public");

    /** 돌려준 값 = 만든 주문 수 (주문이 이미 있으면 0) */
    public int seed(long adminId) {
        if (jdbc.sql("SELECT COUNT(*) FROM orders").query(Long.class).single() > 0) return 0;
        return run(adminId, null);
    }

    /**
     * 빈 날 채우기: 주문이 있고 마지막 활동(주문·로그인)이 minGapMinutes분 넘게 지났으면, 그 뒤부터 지금까지만 만들어요
     * (서버를 자주 껐다 켜도 매번 돌지 않게). 돌려준 값 = 만든 주문 수 (채울 게 없으면 0)
     */
    public int catchUp(long adminId, long minGapMinutes) {
        if (jdbc.sql("SELECT COUNT(*) FROM orders").query(Long.class).single() == 0) return 0;
        // 마지막 활동 = 주문·로그인 중 가장 늦은 것 (주문이 없던 밤 시간을 다음번에 또 채우지 않게. 진짜 로그인도 활동으로 쳐요)
        LocalDateTime last = jdbc.sql("SELECT CAST(GREATEST(COALESCE((SELECT MAX(created_at) FROM orders), '2000-01-01'), COALESCE((SELECT MAX(created_at) FROM session), '2000-01-01')) AS DATETIME(3))")
                .query(LocalDateTime.class).single();
        LocalDateTime marked = readMark();   // 지난번 채우기가 끝난 시각 (주문·로그인이 없던 구간을 또 채우지 않게)
        if (marked != null && marked.isAfter(last)) last = marked;
        if (last.plusMinutes(minGapMinutes).isAfter(LocalDateTime.now())) return 0;
        return run(adminId, last.plusMinutes(1));
    }

    /** from = null이면 1월 1일부터(새 DB), 아니면 그 시각부터 지금까지(빈 날 채우기) */
    private int run(long adminId, LocalDateTime from) {
        boolean gap = from != null;
        long started = System.currentTimeMillis();
        begin = gap ? from : START.atStartOfDay();
        r = new Random(gap ? from.toString().hashCode() : 20260101L);   // 같은 날 여러 번 채워도 다른 순서가 나오게
        admin = new ActiveAdmin(adminId, 0, "SUPER", true, false, true, true);
        end = LocalDateTime.now().minusMinutes(10);
        load();
        long a2 = jdbc.sql("SELECT admin_id FROM admin WHERE admin_type = 'ADMIN_TYPE.STAFF' AND admin_id <> ? ORDER BY admin_id LIMIT 1")
                .param(adminId).query(Long.class).optional().orElse(adminId);
        admin2 = new ActiveAdmin(a2, 0, "SUPER", true, false, true, true);
        planDays();
        if (gap) {
            loadExisting();   // 행사·쿠폰 정책·거래처는 이미 있어요
            resumeOpenOrders();   // 지난번 기록 끝에 결제·출고 지시·포장에서 멈춘 주문을 이어서
        } else planOperations();

        SeedGate.set(true);
        DemoTossGateway.seeding.set(true);
        int done = 0;
        try {
            while (!queue.isEmpty()) {
                Ev e = queue.poll();
                try {
                    tx.executeWithoutResult(s -> {
                        clock.travelTo(e.at());
                        e.action().run();
                    });
                    counts.merge(e.kind(), 1, Integer::sum);
                } catch (RuntimeException ex) {
                    failures.merge(e.kind(), 1, Integer::sum);
                    if (failures.get(e.kind()) <= 5) log.warn("[데모 운영 기록] {} {} 실패: {}", e.at(), e.kind(), ex.getMessage());
                }
                if (++done % 2000 == 0) log.info("[데모 운영 기록] {}까지 진행 ({}건 처리)", e.at().toLocalDate(), done);
            }
        } finally {
            DemoTossGateway.seeding.remove();
            SeedGate.set(false);
        }
        writeMark(end);
        if (gap) {
            log.info("[데모 운영 기록] 빈 날 채우기 끝 ({} ~ {}, {}초). 성공 {}", begin, end, (System.currentTimeMillis() - started) / 1000, counts);
            if (!failures.isEmpty()) log.warn("[데모 운영 기록] 실패 {} (재고 부족·조건 안 맞음은 그 일만 건너뛰어요)", failures);
            return counts.getOrDefault("주문", 0) + counts.getOrDefault("첫 구매", 0) + counts.getOrDefault("비회원 주문", 0);
        }
        try {
            draftToday();
        } catch (RuntimeException ex) {
            failures.merge("작성 중 발주", 1, Integer::sum);
            log.warn("[데모 운영 기록] 오늘 작성 중 발주 만들기 실패: {}", ex.getMessage());
        }
        try {
            launchAgentToday();
        } catch (RuntimeException ex) {
            failures.merge("AI 에이전트", 1, Integer::sum);
            log.warn("[데모 운영 기록] AI 에이전트 만들기 실패: {}", ex.getMessage());
        }
        log.info("[데모 운영 기록] 끝 ({}초). 성공 {}", (System.currentTimeMillis() - started) / 1000, counts);
        if (!failures.isEmpty()) log.warn("[데모 운영 기록] 실패 {} (위 경고 참고, 재고 부족·조건 안 맞음은 그 일만 건너뛰어요)", failures);
        return counts.getOrDefault("주문", 0) + counts.getOrDefault("첫 구매", 0) + counts.getOrDefault("비회원 주문", 0);
    }

    private void load() {
        // 지금 활동 중인 회원만 (탈퇴·정지 회원은 주문하지 않아요). 많이 사는 사람·가끔 사는 사람이 섞이게 가중치
        members = new ArrayList<>();
        for (var m : jdbc.sql("""
                SELECT m.member_id, m.created_at FROM member m
                 WHERE m.status = 'MEMBER_STATUS.ACTIVE' AND EXISTS (SELECT 1 FROM member_address a WHERE a.member_id = m.member_id)
                 ORDER BY m.created_at, m.member_id""").query().listOfRows()) {
            double w = Math.min(1.0, Math.exp(r.nextGaussian() * 0.8) / 3.0);
            String ip = "211.23" + r.nextInt(10) + "." + r.nextInt(256) + ".***";
            members.add(new Member(((Number) m.get("member_id")).longValue(), (LocalDateTime) m.get("created_at"), w, ip));
        }
        skus = jdbc.sql("""
                SELECT k.sku_id, k.sku_code, p.product_id, COALESCE(tc.category_code, c.category_code), p.sale_start_at
                  FROM sku k JOIN product p ON p.product_id = k.product_id JOIN category c ON c.category_id = p.category_id
                  LEFT JOIN category tc ON tc.category_id = c.parent_category_id
                 WHERE k.status = 'SALE_STATUS.ON_SALE' AND p.status = 'PRODUCT_STATUS.ON_SALE' AND p.sale_start_at IS NOT NULL
                   AND EXISTS (SELECT 1 FROM stock_balance b WHERE b.sku_id = k.sku_id AND b.grade_type = 'STOCK_GRADE.NORMAL' AND b.on_hand_quantity > 0)   -- 처음부터 품절인 사이즈는 빼요
                 ORDER BY k.sku_id""")
                .query((rs, i) -> new Sku(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getObject(5, LocalDateTime.class))).list();
        // 상품 인기도: 잘 팔리는 상품과 덜 팔리는 상품
        productWeight = new HashMap<>();
        for (Sku k : skus) productWeight.computeIfAbsent(k.productId(), id -> Math.exp(r.nextGaussian() * 0.7));
        log.info("[데모 운영 기록] 회원 {}명, 판매 SKU {}개로 {} ~ {} 기록을 만들어요 (몇 분 걸려요)", members.size(), skus.size(), begin, end);
    }

    /**
     * 어디까지 채웠는지 표시: 파일(Git 제외, 빌드 폴더)에 "끝난 시각 + 그때 마지막 주문번호"를 적어요.
     * DB를 새로 만들거나 백업으로 되돌려서 그 주문번호가 없거나 마지막 주문이 아니게 되면 무시해요(그때는 마지막 주문·로그인 기준).
     */
    private static final Path MARK = Path.of("build", "demo-history-mark.txt");

    private LocalDateTime readMark() {
        try {
            if (!Files.exists(MARK)) return null;
            String[] parts = Files.readString(MARK).trim().split("\\|");
            if (parts.length != 2) return null;
            String lastNo = jdbc.sql("SELECT order_no FROM orders ORDER BY order_id DESC LIMIT 1").query(String.class).optional().orElse("");
            return lastNo.equals(parts[1]) ? LocalDateTime.parse(parts[0]) : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private void writeMark(LocalDateTime at) {
        try {
            String lastNo = jdbc.sql("SELECT order_no FROM orders ORDER BY order_id DESC LIMIT 1").query(String.class).optional().orElse("");
            Files.createDirectories(MARK.getParent());
            Files.writeString(MARK, at + "|" + lastNo);
        } catch (IOException | RuntimeException e) {
            log.warn("[데모 운영 기록] 채운 시각을 적지 못했어요 (다음에 조금 겹쳐 채울 수 있어요): {}", e.getMessage());
        }
    }

    /** 빈 날 채우기: 이미 만든 거래처·쿠폰 정책을 이어서 쓰고, 송장번호는 지금 있는 것 다음부터 */
    private void loadExisting() {
        for (DemoPartners.Partner p : DemoPartners.ALL) {
            jdbc.sql("SELECT partner_id FROM partner WHERE business_no = ?").param(p.businessNo()).query(Long.class).optional()
                    .ifPresent(id -> partnerIds.put(p.name(), id));
        }
        String policy = """
                SELECT coupon_policy_code FROM coupon_policy WHERE coupon_purpose_type = ? AND status = 'COUPON_POLICY_STATUS.ISSUING'
                 ORDER BY coupon_policy_id LIMIT 1""";
        compensationCoupon = jdbc.sql(policy).param("COUPON_PURPOSE_TYPE.COMPENSATION").query(String.class).optional().orElse(null);
        regularCoupon = jdbc.sql(policy).param("COUPON_PURPOSE_TYPE.REGULAR").query(String.class).optional().orElse(null);
        long maxTracking = jdbc.sql("""
                SELECT COALESCE(MAX(CAST(t.tracking_no AS UNSIGNED)), 0) FROM (SELECT tracking_no FROM delivery UNION ALL SELECT tracking_no FROM return_shipment) t
                 WHERE t.tracking_no REGEXP '^[0-9]+$'""").query(Long.class).single();
        tracking = Math.max(tracking, maxTracking + 1);
    }

    /** 날마다: 주문 수(가입 회원 수 × 확률 × 계절·요일), 로그인, 새벽 정기 작업, 월요일 입고 */
    private void planDays() {
        for (LocalDate d = begin.toLocalDate(); !d.isAfter(end.toLocalDate()); d = d.plusDays(1)) {
            LocalDate day = d;
            LocalDateTime dayEnd = day.atTime(23, 59);
            long joined = members.stream().filter(m -> m.joinedAt().isBefore(dayEnd)).count();
            double dow = switch (day.getDayOfWeek()) {
                case MONDAY -> 1.1;
                case SATURDAY -> 0.85;
                case SUNDAY -> 1.15;
                default -> 1.0;
            };
            double lambda = joined * DAILY_RATE * MONTH[day.getMonthValue() - 1] * dow;
            int n = poisson(lambda);
            for (int i = 0; i < n; i++) {
                LocalDateTime t = day.atTime(hour(), r.nextInt(60), r.nextInt(60));
                if (r.nextDouble() < 0.03) at(t, "비회원 주문", () -> placeGuest(t));
                else at(t, "주문", () -> placeMember(t));
            }
            // 주문 없이 둘러보는 로그인
            int logins = poisson(joined * 0.02);
            for (int i = 0; i < logins; i++) {
                LocalDateTime t = day.atTime(hour(), r.nextInt(60), r.nextInt(60));
                at(t, "로그인", () -> {
                    Member m = pickMember(t);
                    if (m == null) return;
                    sessions.loginAfterSignup(m.id(), m.ip());
                    if (r.nextDouble() < 0.35) {   // 사지는 않고 담아 두기만
                        LocalDateTime ct = t.plusMinutes(3 + r.nextInt(15));
                        at(ct, "장바구니 담기", () -> browseCart(m, ct));
                    }
                });
            }
            // 신규 회원 첫 구매: 그날 가입한 회원의 절반쯤이 2주 안에 가입 쿠폰으로 첫 주문
            for (Member m : members) {
                if (!m.joinedAt().toLocalDate().equals(day) || r.nextDouble() >= 0.5) continue;
                LocalDateTime t = m.joinedAt().plusHours(1 + r.nextInt(14 * 24)).withMinute(r.nextInt(60));
                at(t, "첫 구매", () -> placeMember(t, m));
            }
            // 새벽 3시: 자동 구매 확정(배송 완료 7일) + 적립금·쿠폰 만료
            at(day.atTime(3, 0), "새벽 정기 작업", this::nightly);
            // 주간 재주문: 목요일 오후 발주서(재고 3개 이하) → 거래처 확인 → 다음 주 월요일 오전 입고
            if (day.getDayOfWeek() == DayOfWeek.THURSDAY) at(day.atTime(15, r.nextInt(30)), "발주", this::placePurchaseOrders);
            if (day.getDayOfWeek() == DayOfWeek.MONDAY) at(day.atTime(10, r.nextInt(40)), "발주 입고", this::receivePurchaseOrders);
            boolean weekday = day.getDayOfWeek().getValue() <= 5;
            if (weekday) {
                // 평일 관리자 접속: 오전·오후 두 번 (세션은 최대 8시간, AD-25). 개인정보 열람은 이 세션에서
                at(day.atTime(8, 40 + r.nextInt(15)), "관리자 접속", this::adminLogin);
                at(day.atTime(12, r.nextInt(10)), "관리자 로그아웃", this::adminLogout);
                at(day.atTime(13, r.nextInt(10)), "관리자 접속", this::adminLogin);
                at(day.atTime(18, 30 + r.nextInt(20)), "관리자 로그아웃", this::adminLogout);
            }
            // 매달 1일 10시: 이달의 회원 쿠폰 (최근 60일 구매 회원)
            if (day.getDayOfMonth() == 1 && day.getMonthValue() >= 2) at(day.atTime(10, 0), "정기 쿠폰 발급", this::issueRegularCoupons);
            // 그달 마지막 평일 17시: 재고 실사·불량 조정
            LocalDate next = day.plusDays(1);
            while (next.getDayOfWeek().getValue() > 5) next = next.plusDays(1);
            if (weekday && next.getMonthValue() != day.getMonthValue()) at(day.atTime(17, 0), "재고 조정", this::monthEndAdjust);
        }
    }

    // ------------------------------------------------------------------ 주문

    private void placeMember(LocalDateTime t) {
        Member m = pickMember(t);
        if (m == null) throw new IllegalStateException("주문할 회원이 아직 없어요");
        placeMember(t, m);
    }

    private void placeMember(LocalDateTime t, Member m) {
        clock.travelTo(t.minusMinutes(5 + r.nextInt(20)));
        sessions.loginAfterSignup(m.id(), m.ip());
        clock.travelTo(t);
        cart.selectAll(m.id(), false);   // 전에 담아 둔 상품은 남겨 두고 이번에 살 것만 선택 (결제하면 산 상품만 장바구니에서 빠져요)
        for (Sku k : pickSkus(t)) cart.add(m.id(), k.skuCode(), 1);
        var c = orders.checkout(m.id());
        if (!c.problems().isEmpty()) throw new IllegalStateException(String.join(", ", c.problems()));
        var addr = c.addresses().stream().filter(a -> a.shipping().available()).findFirst()
                .orElseThrow(() -> new IllegalStateException("배송할 수 있는 주소가 없어요"));
        // 가입 쿠폰이 있으면 대부분 써요. 적립금은 가끔 (100원 단위, 결제 금액이 1,000원은 남게)
        CouponOption coupon = c.benefits().coupons().stream().filter(CouponOption::usable).max(Comparator.comparingLong(CouponOption::discount))
                .filter(x -> r.nextDouble() < 0.8).orElse(null);
        long discount = coupon == null ? 0 : coupon.discount();
        long point = 0;
        if (c.benefits().pointMax() >= 1000 && r.nextDouble() < 0.35) {
            // 쿠폰을 뺀 금액의 비율 상한(V43)도 넘지 않게
            long cap = BenefitService.pointCap(c.itemsTotal() - discount, c.benefits().pointRate());
            point = Math.min(Math.min(c.benefits().pointMax(), cap), c.itemsTotal() - discount - 1000) / 100 * 100;
            if (point < 100) point = 0;
        }
        long amount = c.itemsTotal() - discount - point + addr.shipping().total();
        var created = orders.create(m.id(), new CreateRequest(UUID.randomUUID().toString(), addr.addressSeq(), c.purchaseTerms().termsId(), true, amount,
                coupon == null ? null : coupon.couponIssueId(), point, null, null), m.ip(), null);
        Flow f = new Flow(m.id(), false, r.nextDouble());
        f.orderNo = created.orderNo();
        pay(f, t);
    }

    private void placeGuest(LocalDateTime t) {
        List<CartService.Item> items = pickSkus(t).stream().map(k -> new CartService.Item(k.skuCode(), 1, true)).toList();
        String name = SURNAMES[r.nextInt(SURNAMES.length)] + GIVEN[r.nextInt(GIVEN.length)];
        String phone = "010-" + (2000 + r.nextInt(7999)) + "-" + (1000 + r.nextInt(8999));
        AddressForm a = DemoAddresses.address(r, name, phone, 0);
        var c = guests.checkout(items, a.zipCode());
        if (!c.problems().isEmpty()) throw new IllegalStateException(String.join(", ", c.problems()));
        String pw = "Gd" + UUID.randomUUID().toString().replace("-", "").substring(0, 12) + "!7";   // 조회 비밀번호(아무도 쓰지 않아요)
        var created = guests.create(new GuestCreateRequest(UUID.randomUUID().toString(), items, name, phone,
                "guest" + (seq % 100000) + "@example.com", pw, pw, a.recipientName(), a.recipientPhone(), a.zipCode(), a.roadAddress(),
                a.detailAddress(), a.deliveryRequest(), c.purchaseTerms().termsId(), true, c.privacyTerms().termsId(), true, true,
                c.itemsTotal() + c.shipping().total()), "118.235." + r.nextInt(256) + ".***", null);
        long guestId = jdbc.sql("SELECT customer_id FROM orders WHERE order_no = ?").param(created.order().orderNo()).query(Long.class).single();
        Flow f = new Flow(guestId, true, Math.max(0.2, r.nextDouble()));   // 비회원은 취소·반품 없이 받기만
        f.orderNo = created.order().orderNo();
        pay(f, t);
    }

    /** 1~2분 뒤 카드 결제 → 취소할 주문은 출고 전에 취소, 나머지는 출고 지시 */
    private void pay(Flow f, LocalDateTime t) {
        clock.travelTo(t.plusSeconds(40 + r.nextInt(80)));
        var started = payments.start(f.customerId, f.orderNo, "CARD", true, null, null);
        var out = payments.confirm(f.customerId, DemoTossGateway.KEY_PREFIX + UUID.randomUUID(), started.pgOrderNo(), started.amount());
        if (out.result() != PaymentService.Result.PAID) throw new IllegalStateException("결제 실패: " + out.message());
        LocalDateTime instruct = instructTime(t);
        if (f.fate < 0.03) {
            // 결제 뒤 출고 전 취소 (2개 이상이면 절반은 1개만)
            long minutes = Math.max(5, java.time.Duration.between(t, instruct).toMinutes() - 10);
            LocalDateTime when = t.plusMinutes(5 + r.nextLong(Math.max(1, Math.min(minutes, 360))));
            at(when, "결제 취소", () -> {
                List<Integer> seqs = itemSeqs(f.orderNo);
                boolean partial = seqs.size() > 1 && r.nextBoolean();
                claims.cancel(f.customerId, f.orderNo, new ClaimService.CancelForm(partial ? List.of(seqs.getFirst()) : seqs,
                        CANCEL_REASONS[r.nextInt(CANCEL_REASONS.length)]));
                if (partial) at(instruct, "출고 지시", () -> instruct(f, instruct));
            });
            return;
        }
        at(instruct, "출고 지시", () -> instruct(f, instruct));
    }

    /** 평일 14시 전 결제는 그날 14:30, 아니면 다음 평일 10:30에 출고 지시 */
    private static LocalDateTime instructTime(LocalDateTime paid) {
        LocalDate d = paid.toLocalDate();
        boolean weekday = d.getDayOfWeek().getValue() <= 5;
        if (weekday && paid.toLocalTime().isBefore(LocalTime.of(14, 0))) return d.atTime(14, 30);
        do {
            d = d.plusDays(1);
        } while (d.getDayOfWeek().getValue() > 5);
        return d.atTime(10, 30);
    }

    // ------------------------------------------------------------------ 출고·배송

    private void instruct(Flow f, LocalDateTime t) {
        var res = adminOrders.instruct(admin, List.of(f.orderNo));
        if (!res.failed().isEmpty()) throw new IllegalStateException("출고 지시 실패: " + res.failed());
        if (!f.guest && r.nextDouble() < 0.02) {
            consult(f, t.plusHours(1), "DELIVERY_ISSUE", r.nextBoolean() ? "PHONE" : "CHAT",
                    "고객 문의: 언제 받을 수 있는지 → 오늘 출고 예정, 송장 등록되면 문자로 안내된다고 답변", "DELIVERY_ISSUE");
        }
        f.shipmentNo = jdbc.sql("SELECT s.shipment_no FROM shipment s JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY s.shipment_id LIMIT 1")
                .param(f.orderNo).query(String.class).single();
        schedulePack(f, t.plusMinutes(30 + r.nextInt(90)));
    }

    /** 포장(상품 확인·사진·송장) → 그날 17:30 집하 → 배송 완료 → 받은 뒤 일 */
    private void schedulePack(Flow f, LocalDateTime packed) {
        at(packed, "포장", () -> {
            for (String code : shipmentSkuCodes(f.shipmentNo)) shipping.scan(admin, f.shipmentNo, code);
            shipping.pack(admin, f.shipmentNo, "S", JPEG);
            shipping.registerTracking(admin, f.shipmentNo, String.valueOf(tracking++));
            schedulePickUp(f, packed.toLocalDate().atTime(17, 30));
        });
    }

    private void schedulePickUp(Flow f, LocalDateTime pick) {
        at(pick, "집하", () -> {
            pickUp(f.shipmentNo);
            at(deliveryTime(pick), "배송 완료", () -> {
                deliver(f.shipmentNo);
                afterDelivered(f);
            });
        });
    }

    /**
     * 빈 날 채우기: 지난번 기록이 끝난 시각에 진행 중이던 일반 주문을 이어서 처리해요.
     * 결제만 됨 → 출고 지시 시각에 출고 지시, 출고 지시만 됨 → 포장, 포장·송장까지 됨 → 집하.
     * 집하 뒤(배송 중)는 가짜 택배사(CarrierSync)가 실제 시간에 진행하고, 구매 확정은 새벽 정기 작업이 해요.
     */
    private void resumeOpenOrders() {
        int resumed = 0;
        for (var o : jdbc.sql("""
                SELECT o.order_no, o.customer_id, o.orderer_type, o.paid_at FROM orders o
                 WHERE o.paid_at IS NOT NULL
                   AND EXISTS (SELECT 1 FROM order_item oi WHERE oi.order_id = o.order_id AND oi.status = 'ORDER_ITEM_STATUS.PAID')
                   AND NOT EXISTS (SELECT 1 FROM shipment s WHERE s.order_id = o.order_id AND s.status <> 'SHIPMENT_STATUS.CANCELED')
                 ORDER BY o.paid_at""").query().listOfRows()) {
            Flow f = flowOf(o);
            LocalDateTime when = later(instructTime((LocalDateTime) o.get("paid_at")));
            at(when, "출고 지시", () -> instruct(f, when));
            resumed++;
        }
        for (var o : jdbc.sql("""
                SELECT o.order_no, o.customer_id, o.orderer_type, s.shipment_no, s.status, s.packed_at, s.created_at FROM shipment s JOIN orders o ON o.order_id = s.order_id
                 WHERE s.shipment_type = 'DELIVERY_TYPE.NORMAL' AND s.status IN ('SHIPMENT_STATUS.INSTRUCTED', 'SHIPMENT_STATUS.PACKED', 'SHIPMENT_STATUS.REGISTERED')
                 ORDER BY s.shipment_id""").query().listOfRows()) {
            Flow f = flowOf(o);
            f.shipmentNo = (String) o.get("shipment_no");
            if ("SHIPMENT_STATUS.INSTRUCTED".equals(o.get("status"))) {
                schedulePack(f, later(((LocalDateTime) o.get("created_at")).plusMinutes(30 + r.nextInt(90))));
            } else {
                LocalDateTime packed = (LocalDateTime) (o.get("packed_at") != null ? o.get("packed_at") : o.get("created_at"));
                LocalDateTime pick = packed.toLocalDate().atTime(17, 30);
                schedulePickUp(f, pick.isBefore(begin) ? begin.toLocalDate().plusDays(begin.toLocalTime().isBefore(LocalTime.of(17, 30)) ? 0 : 1).atTime(17, 30) : pick);
            }
            resumed++;
        }
        if (resumed > 0) log.info("[데모 운영 기록] 진행 중이던 주문 {}건을 이어서 처리해요", resumed);
    }

    private Flow flowOf(Map<String, Object> o) {
        boolean guest = "CUSTOMER_TYPE.GUEST".equals(o.get("orderer_type"));
        Flow f = new Flow(((Number) o.get("customer_id")).longValue(), guest, guest ? Math.max(0.2, r.nextDouble()) : Math.max(0.03, r.nextDouble()));
        f.orderNo = (String) o.get("order_no");
        return f;
    }

    /** 빈 날 채우기: 이미 지난 시각이면 채우기 시작 직후로 */
    private LocalDateTime later(LocalDateTime t) {
        return t.isBefore(begin) ? begin.plusMinutes(1 + r.nextInt(20)) : t;
    }

    private void pickUp(String shipmentNo) {
        var res = shipping.pickUp(admin, List.of(shipmentNo));
        if (!res.failed().isEmpty()) throw new IllegalStateException("집하 실패: " + res.failed());
    }

    private void deliver(String shipmentNo) {
        String no = jdbc.sql("SELECT d.delivery_no FROM delivery d JOIN shipment s USING (shipment_id) WHERE s.shipment_no = ? ORDER BY d.delivery_id DESC LIMIT 1")
                .param(shipmentNo).query(String.class).single();
        var res = shipping.deliver(admin, List.of(no), "DOOR", "문 앞 배송");
        if (!res.failed().isEmpty()) throw new IllegalStateException("배송 완료 실패: " + res.failed());
    }

    /** 집하 다음 날(70%) 또는 이틀 뒤, 일요일은 건너뛰고 11~20시 */
    private LocalDateTime deliveryTime(LocalDateTime pick) {
        LocalDate d = pick.toLocalDate().plusDays(r.nextDouble() < 0.7 ? 1 : 2);
        if (d.getDayOfWeek() == DayOfWeek.SUNDAY) d = d.plusDays(1);
        return d.atTime(11 + r.nextInt(9), r.nextInt(60));
    }

    // ------------------------------------------------------------------ 받은 뒤: 구매 확정·리뷰·반품·교환

    private void afterDelivered(Flow f) {
        LocalDateTime now = dbNow();
        if (!f.guest && f.fate < 0.06) {
            at(now.plusDays(1 + r.nextInt(4)).withHour(9 + r.nextInt(13)), "반품 신청", () -> requestReturn(f, false));
            return;
        }
        if (!f.guest && f.fate < 0.08) {
            at(now.plusDays(1 + r.nextInt(3)).withHour(9 + r.nextInt(13)), "교환 신청", () -> requestReturn(f, true));
            return;
        }
        if (f.guest) return;   // 비회원은 7일 뒤 자동 확정
        boolean self = r.nextDouble() < 0.6;   // 60%는 직접 구매 확정, 나머지는 7일 뒤 자동 확정
        LocalDateTime confirmAt = self ? now.plusDays(1 + r.nextInt(6)).withHour(8 + r.nextInt(15)).withMinute(r.nextInt(60)) : now.plusDays(7).plusHours(20);
        if (self) at(confirmAt, "구매 확정", () -> orders.confirm(f.customerId, f.orderNo));
        if (r.nextDouble() < 0.45) {
            LocalDateTime reviewAt = confirmAt.plusHours(1 + r.nextInt(72));
            at(reviewAt, "리뷰", () -> review(f));
        }
    }

    private void review(Flow f) {
        Map<String, Object> it = jdbc.sql("""
                SELECT p.product_code, COALESCE(tc.category_code, c.category_code) AS top_code, z.size_name
                  FROM order_item oi JOIN orders o ON o.order_id = oi.order_id JOIN product p ON p.product_id = oi.product_id
                  JOIN category c ON c.category_id = p.category_id LEFT JOIN category tc ON tc.category_id = c.parent_category_id
                  JOIN sku k ON k.sku_id = oi.sku_id JOIN size z ON z.size_id = k.size_id
                 WHERE o.order_no = ? AND oi.status = 'ORDER_ITEM_STATUS.CONFIRMED' ORDER BY oi.order_item_seq LIMIT 1""")
                .param(f.orderNo).query().singleRow();
        String productCode = (String) it.get("product_code");
        int rating = DemoReviewTexts.rating(r);
        String feel = DemoReviewTexts.sizeFeel(r);
        String text = DemoReviewTexts.content(r, (String) it.get("top_code"), rating, feel, (String) it.get("size_name"),
                usedTexts.computeIfAbsent(productCode, k -> new HashSet<>()));
        List<byte[]> photos = r.nextDouble() < 0.25 ? photo(f.orderNo) : List.of();   // 4명 중 1명은 사진 리뷰
        long id = reviews.write(f.customerId, new ReviewForm(f.orderNo, productCode, rating, feel, text), photos);
        if (rating <= 3 || r.nextInt(100) < 30) {
            LocalDateTime replyAt = dbNow().plusHours(4 + r.nextInt(30));
            at(replyAt, "리뷰 답변", () -> reviews.reply(admin, id, DemoReviewTexts.reply(r, rating)));
        }
    }

    /** 반품(고객 사유 대부분, 일부 불량) 또는 사이즈 교환 → 회수 → 도착 → 검수·승인·처리(환불 또는 교환품 출고) */
    private void requestReturn(Flow f, boolean exchange) {
        // 배송 완료된 첫 상품 (일부 취소한 주문은 1번이 취소됐을 수 있어요)
        int itemSeq = jdbc.sql("""
                SELECT oi.order_item_seq FROM order_item oi JOIN orders o ON o.order_id = oi.order_id
                 WHERE o.order_no = ? AND oi.status = 'ORDER_ITEM_STATUS.DELIVERED' ORDER BY oi.order_item_seq LIMIT 1""")
                .param(f.orderNo).query(Integer.class).single();
        Long exSku = null;
        if (exchange) {
            var ex = jdbc.sql("""
                    SELECT k2.sku_id, k2.sku_code FROM order_item oi JOIN orders o ON o.order_id = oi.order_id JOIN sku k ON k.sku_id = oi.sku_id
                      JOIN sku k2 ON k2.product_color_id = k.product_color_id AND k2.sku_id <> k.sku_id AND k2.status = 'SALE_STATUS.ON_SALE'
                      JOIN stock_balance b ON b.sku_id = k2.sku_id AND b.grade_type = 'STOCK_GRADE.NORMAL'
                     WHERE o.order_no = ? AND oi.order_item_seq = ?
                     GROUP BY k2.sku_id, k2.sku_code HAVING SUM(b.on_hand_quantity - b.reserved_quantity) > 0 ORDER BY k2.sku_id LIMIT 1""")
                    .params(f.orderNo, itemSeq).query().listOfRows();
            if (ex.isEmpty()) exchange = false;   // 바꿀 사이즈가 없으면 반품으로
            else {
                exSku = ((Number) ex.getFirst().get("sku_id")).longValue();
                f.exchangeSkuCode = (String) ex.getFirst().get("sku_code");
            }
        }
        String reason;
        boolean defect = false;
        if (exchange) reason = "SIZE_MISFIT";
        else {
            double p = r.nextDouble();
            reason = p < 0.4 ? "SIZE_MISFIT" : p < 0.7 ? "CHANGE_MIND" : p < 0.88 ? "COLOR_DIFF" : "DEFECT";
            defect = reason.equals("DEFECT");
        }
        String detail = defect ? "받아 보니 봉제선이 풀려 있어요" : exchange ? "한 치수 다른 사이즈로 바꾸고 싶어요" : null;
        var req = new ClaimRequest(exchange ? "EXCHANGE" : "RETURN", List.of(new RequestItem(itemSeq, exSku)), reason, detail, null, "DOOR");
        var done = claims.request(f.customerId, f.orderNo, req, defect ? List.of(JPEG) : List.of(), defect ? List.of("defect.jpg") : List.of());
        f.claimNo = done.claimNo();
        if (defect) {
            consult(f, dbNow().plusHours(1), "COMPLAINT", "PHONE", "불량 반품 접수 확인 전화: 봉제선 풀림 사진 확인, 회수 후 검수해서 환불하고 보상 쿠폰 드리기로 안내", "REFUND");
        } else if (r.nextDouble() < 0.3) {
            consult(f, dbNow().plusHours(2), "INQUIRY", r.nextBoolean() ? "CHAT" : "QNA",
                    exchange ? "교환 문의: 바꿀 사이즈 재고 확인 → 회수 후 바로 보내드린다고 안내" : "반품 문의: 회수 일정·환불 시점(도착 후 3영업일 안) 안내", "INQUIRY");
        }
        boolean isDefect = defect;
        boolean isExchange = exchange;
        LocalDateTime d0 = dbNow().toLocalDate().plusDays(1).atTime(10, 0);
        at(d0, "회수 접수", () -> returns.registerPickup(admin, f.claimNo, String.valueOf(tracking++)));
        at(d0.plusDays(1).withHour(15), "회수", () -> returns.pickedUp(admin, f.claimNo));
        LocalDateTime arrive = d0.plusDays(3).withHour(11);
        at(arrive, "반품 도착", () -> returns.arrive(admin, f.claimNo));
        at(arrive.withHour(16), isExchange ? "교환 처리" : "반품 환불", () -> {
            if (isDefect) returns.inspect(admin, f.claimNo, 1, "SELLER_DEFECT", "봉제선 풀림 확인", JPEG, "inspect.jpg");
            else returns.inspect(admin, f.claimNo, 1, "RESELLABLE", null, null, null);
            returns.judge(admin, f.claimNo, 1, "APPROVE", null, null);
            var res = returns.process(admin, f.claimNo);
            if (isExchange) {
                if (res.exchangeShipmentNo() == null) throw new IllegalStateException("교환품 출고가 안 생겼어요: " + res.message());
                f.exchangeShipmentNo = res.exchangeShipmentNo();
                LocalDateTime pack = arrive.withHour(16).plusMinutes(30);
                at(pack, "교환품 포장", () -> {
                    shipping.scan(admin, f.exchangeShipmentNo, f.exchangeSkuCode);
                    shipping.pack(admin, f.exchangeShipmentNo, "S", JPEG);
                    shipping.registerTracking(admin, f.exchangeShipmentNo, String.valueOf(tracking++));
                });
                LocalDateTime pick = arrive.withHour(17).plusMinutes(30);
                at(pick, "교환품 집하", () -> pickUp(f.exchangeShipmentNo));
                at(deliveryTime(pick), "교환품 배송 완료", () -> deliver(f.exchangeShipmentNo));
            } else if (res.refundNo() == null) {
                throw new IllegalStateException("환불이 안 생겼어요: " + res.message());
            }
            if (isDefect && compensationCoupon != null) coupons.issue(admin, compensationCoupon, List.of(f.customerId), "불량 반품 보상 (" + f.claimNo + ")");
        });
    }

    // ------------------------------------------------------------------ 매일 하는 일

    /** 새벽 정기 작업과 같은 일: 배송 완료 7일 지난 주문 자동 확정 + 적립금·쿠폰 만료 (알림 메일은 보내지 않아요) */
    private void nightly() {
        List<Long> due = jdbc.sql("""
                SELECT DISTINCT oi.order_id FROM order_item oi
                 WHERE oi.status IN ('ORDER_ITEM_STATUS.DELIVERED', 'ORDER_ITEM_STATUS.EXCHANGED') AND oi.auto_confirm_at <= NOW(3)""")
                .query(Long.class).list();
        for (long id : due) orders.autoConfirm(id, JOB_BY);
        benefitJobs.runOnce();
        cart.purgeExpired();
    }

    /** 월요일 아침: 남은 재고가 3개 이하인 SKU를 10개씩 입고 (물류센터별로 한 번에) */
    /** 1월 2일: 거래처 3곳 등록 (발주 상대 공장·공급사) */
    private void registerPartners() {
        for (DemoPartners.Partner p : DemoPartners.ALL) {
            long id = jdbc.sql("SELECT partner_id FROM partner WHERE business_no = ?").param(p.businessNo()).query(Long.class).optional()
                    .orElseGet(() -> partnerService.create(admin, new PartnerService.PartnerForm(p.name(), p.businessNo(), p.phone(), p.email())));
            partnerIds.put(p.name(), id);
        }
    }

    /**
     * 목요일: 판매 가능 3개 이하이고 이미 들어올 발주가 없는 SKU → 대분류별 거래처에 발주서 (추천 수량·단가 = 정가 40%).
     * 입고 예정 = 다음 주 월요일. 1~3시간 뒤 거래처가 확인하면 확정
     */
    private void placePurchaseOrders() {
        if (partnerIds.isEmpty()) return;
        LocalDate today = jdbc.sql("SELECT CURDATE()").query(LocalDate.class).single();
        LocalDate monday = today.plusDays(8 - today.getDayOfWeek().getValue());
        Map<String, List<Long>> byPartner = new java.util.LinkedHashMap<>();
        Map<Long, Long> locationBySku = new HashMap<>();
        for (var row : jdbc.sql("""
                SELECT b.sku_id, MIN(b.stock_location_id) AS loc, COALESCE(tc.category_code, c.category_code) AS top
                  FROM stock_balance b JOIN stock_location l ON l.stock_location_id = b.stock_location_id AND l.is_sellable = 1
                  JOIN sku k ON k.sku_id = b.sku_id JOIN product p ON p.product_id = k.product_id
                  JOIN category c ON c.category_id = p.category_id LEFT JOIN category tc ON tc.category_id = c.parent_category_id
                 WHERE b.grade_type = 'STOCK_GRADE.NORMAL' AND k.status = 'SALE_STATUS.ON_SALE'
                   AND NOT EXISTS (SELECT 1 FROM purchase_order_item poi JOIN purchase_order po ON po.purchase_order_id = poi.purchase_order_id
                                    WHERE poi.sku_id = k.sku_id AND po.status IN ('PURCHASE_ORDER_STATUS.DRAFT', 'PURCHASE_ORDER_STATUS.CONFIRMED',
                                                                                  'PURCHASE_ORDER_STATUS.PARTIAL_RECEIVED'))
                 GROUP BY b.sku_id, top HAVING SUM(b.on_hand_quantity - b.reserved_quantity) <= 3""").query().listOfRows()) {
            long sku = ((Number) row.get("sku_id")).longValue();
            locationBySku.put(sku, ((Number) row.get("loc")).longValue());
            byPartner.computeIfAbsent(DemoPartners.forTop((String) row.get("top")).name(), k -> new ArrayList<>()).add(sku);
        }
        for (var e : byPartner.entrySet()) {
            List<PurchaseOrderService.ItemForm> items = new ArrayList<>();
            for (var sg : purchases.suggest(admin, e.getValue())) {
                long price = sg.suggestedUnitPrice() > 0 ? sg.suggestedUnitPrice() : 20_000;
                items.add(new PurchaseOrderService.ItemForm(sg.skuId(), Math.min(sg.suggestedQty(), 40), price, monday));
            }
            if (items.isEmpty()) continue;
            String no = purchases.create(admin, new PurchaseOrderService.OrderForm(partnerIds.get(e.getKey()), locationBySku.get(e.getValue().get(0)),
                    "주간 재주문 (판매 가능 3개 이하)", items));
            LocalDateTime now = jdbc.sql("SELECT NOW()").query(LocalDateTime.class).single();
            at(now.plusMinutes(60 + r.nextInt(120)), "발주 확정", () -> purchases.confirm(admin, no));
        }
    }

    /**
     * 월요일: 들어올 날이 된 발주 입고 (물류 담당 = 관리자2). 대부분 전량, 가끔 1개 불량,
     * 가끔 공장 지연으로 절반만 → 남은 날짜를 다음 주로 미루고(사유), 그다음 주에 나머지를 받거나 잔량 마감
     */
    private void receivePurchaseOrders() {
        LocalDate today = jdbc.sql("SELECT CURDATE()").query(LocalDate.class).single();
        int invoice = 0;
        for (String no : jdbc.sql("""
                SELECT o.purchase_order_no FROM purchase_order o
                 WHERE o.status IN ('PURCHASE_ORDER_STATUS.CONFIRMED', 'PURCHASE_ORDER_STATUS.PARTIAL_RECEIVED')
                   AND EXISTS (SELECT 1 FROM purchase_order_item i WHERE i.purchase_order_id = o.purchase_order_id AND i.expected_receipt_date <= ?
                                  AND i.status IN ('PURCHASE_ORDER_ITEM_STATUS.WAITING', 'PURCHASE_ORDER_ITEM_STATUS.PARTIAL_RECEIVED'))
                 ORDER BY o.purchase_order_no""").param(today).query(String.class).list()) {
            var d = purchases.detail(admin, no);
            var open = d.items().stream().filter(i -> "WAITING".equals(i.status()) || "PARTIAL_RECEIVED".equals(i.status())).toList();
            String inv = "TS-" + today.toString().replace("-", "") + "-" + (++invoice);
            double x = r.nextDouble();
            if ("PARTIAL_RECEIVED".equals(d.status()) && x < 0.3) {
                purchases.close(admin, no, "잔량 생산 중단 (원단 단종). 남은 수량은 받지 않기로 거래처와 합의");
                continue;
            }
            boolean half = "CONFIRMED".equals(d.status()) && x < 0.08;
            List<PurchaseOrderService.ReceiveLine> lines = new ArrayList<>();
            boolean defectDone = false;
            for (var i : open) {
                int remain = i.orderQty() - i.receivedQty();
                int qty = half ? Math.max(1, remain / 2) : remain;
                int defect = !defectDone && !half && qty >= 2 && x >= 0.08 && x < 0.2 ? 1 : 0;
                if (defect > 0) defectDone = true;
                lines.add(new PurchaseOrderService.ReceiveLine(i.seq(), qty - defect, defect));
            }
            purchases.receive(admin2, no, inv, defectDone ? "검수 중 오염 1개 발견 → 불량 보관" : null, lines);
            if (half) {
                for (var i : open) {
                    purchases.changeExpectedDate(admin, no, i.seq(), today.plusDays(7), "공장 생산 지연 (나머지는 다음 주 입고)");
                }
            }
        }
    }

    /** 오늘: 다음 시즌 추가 생산을 검토하는 작성 중 발주서 1장 (지난 30일 많이 팔린 니트·아우터 3개) */
    private void draftToday() {
        tx.executeWithoutResult(s -> {
            DemoPartners.Partner knit = DemoPartners.ALL.get(0);
            Long pid = partnerIds.get(knit.name());
            if (pid == null) return;
            List<Long> top = jdbc.sql("""
                    SELECT oi.sku_id FROM order_item oi JOIN orders o ON o.order_id = oi.order_id JOIN sku k ON k.sku_id = oi.sku_id
                      JOIN product p ON p.product_id = k.product_id JOIN category c ON c.category_id = p.category_id
                      LEFT JOIN category tc ON tc.category_id = c.parent_category_id
                     WHERE o.paid_at >= NOW() - INTERVAL 30 DAY AND COALESCE(tc.category_code, c.category_code) IN ('KNIT', 'OUTER')
                     GROUP BY oi.sku_id ORDER BY COUNT(*) DESC LIMIT 3""").query(Long.class).list();
            if (top.isEmpty()) return;
            long loc = jdbc.sql("SELECT stock_location_id FROM stock_location WHERE is_sellable = 1 ORDER BY stock_location_id LIMIT 1").query(Long.class).single();
            LocalDate due = jdbc.sql("SELECT CURDATE()").query(LocalDate.class).single().plusDays(21);
            List<PurchaseOrderService.ItemForm> items = new ArrayList<>();
            for (var sg : purchases.suggest(admin, top)) items.add(new PurchaseOrderService.ItemForm(sg.skuId(), 30, sg.suggestedUnitPrice(), due));
            purchases.create(admin, new PurchaseOrderService.OrderForm(pid, loc, "겨울 인기 상품 추가 생산 검토 중 (수량 확정 전)", items));
        });
    }

    // ------------------------------------------------------------------ 운영 일: 행사·쿠폰·관리자·재고·에이전트

    /** 1년 동안의 할인 행사와 쿠폰 정책 (만드는 날 = 시작 며칠 전) */
    private void planOperations() {
        at(LocalDateTime.of(2026, 1, 2, 10, 0), "거래처 등록", this::registerPartners);
        promotion(LocalDateTime.of(2026, 1, 5, 10, 0), "OPEN-KNIT-2026", "오픈 기념 니트 15%", "쇼핑몰 오픈 기념 니트 전 상품 15% 할인", "ALL", 15, "KNIT",
                LocalDateTime.of(2026, 1, 7, 0, 0), LocalDateTime.of(2026, 2, 1, 0, 0));
        promotion(LocalDateTime.of(2026, 2, 26, 14, 0), "SPRING-SHIRT-2026", "봄 셔츠 10%", "봄맞이 셔츠 10% 할인", "ALL", 10, "SHIRT",
                LocalDateTime.of(2026, 3, 2, 0, 0), LocalDateTime.of(2026, 3, 23, 0, 0));
        promotion(LocalDateTime.of(2026, 4, 28, 11, 0), "FAMILY-BOTTOM-2026", "가정의 달 회원 팬츠 15%", "가정의 달, 회원만 팬츠 15% 할인", "MEMBER", 15, "BOTTOM",
                LocalDateTime.of(2026, 5, 1, 0, 0), LocalDateTime.of(2026, 5, 11, 0, 0));
        promotion(LocalDateTime.of(2026, 7, 10, 15, 0), "SUMMER-OFF-2026", "여름 시즌오프 상의 20%", "여름 시즌오프, 상의 20% 할인", "ALL", 20, "TOP",
                LocalDateTime.of(2026, 7, 15, 0, 0), LocalDateTime.of(2026, 8, 16, 0, 0));
        promotion(LocalDateTime.of(2026, 9, 10, 10, 30), "FALL-ACC-2026", "가을 잡화 10%", "가을 잡화 10% 할인", "ALL", 10, "ACC",
                LocalDateTime.of(2026, 9, 15, 0, 0), LocalDateTime.of(2026, 10, 1, 0, 0));
        promotion(LocalDateTime.of(2026, 11, 16, 10, 0), "BLACK-FRIDAY-2026", "블랙프라이데이 아우터 25%", "블랙프라이데이 아우터 25% 할인", "ALL", 25, "OUTER",
                LocalDateTime.of(2026, 11, 20, 0, 0), LocalDateTime.of(2026, 12, 1, 0, 0));
        promotion(LocalDateTime.of(2026, 12, 11, 16, 0), "WINTER-OUTER-2026", "겨울 아우터 20%", "겨울 아우터 최대 20% 할인", "ALL", 20, "OUTER",
                LocalDateTime.of(2026, 12, 15, 0, 0), LocalDateTime.of(2027, 1, 17, 0, 0));
        promotion(LocalDateTime.of(2026, 12, 11, 16, 10), "MEMBER-KNIT-2026", "회원 전용 니트 10%", "회원만 니트 10% 추가 할인", "MEMBER", 10, "KNIT",
                LocalDateTime.of(2026, 12, 15, 0, 0), LocalDateTime.of(2027, 1, 17, 0, 0));
        at(LocalDateTime.of(2026, 1, 2, 10, 0), "쿠폰 정책", () -> {
            compensationCoupon = coupons.createPolicy(admin, new PolicyForm("불량 보상 5,000원 쿠폰", "COMPENSATION", "AMOUNT", 5000, null, 0, false, 60,
                    null, null, List.of(), "상품 불량·오배송 보상 · 할인 상품에도 사용 · 60일", "ORDER", true));
            coupons.setPolicyStatus(admin, compensationCoupon, "START");
        });
        at(LocalDateTime.of(2026, 2, 1, 9, 0), "쿠폰 정책", () -> {
            regularCoupon = coupons.createPolicy(admin, new PolicyForm("이달의 회원 10% 쿠폰", "REGULAR", "RATE", 10, 10_000L, 70_000, false, 30,
                    null, null, List.of(new TargetForm(true, "CATEGORY", "ACC", true)), "7만 원 이상 · 최대 1만 원 · 액세서리 제외 · 30일", "ORDER", false));
            coupons.setPolicyStatus(admin, regularCoupon, "START");
        });
    }

    private void promotion(LocalDateTime made, String code, String name, String text, String target, int rate, String category,
                           LocalDateTime start, LocalDateTime finish) {
        at(made, "할인 행사", () -> {
            promos.create(admin, new PromotionForm(code, name, text, target, "RATE", rate, start, finish));
            promos.addProducts(admin, code, new ProductsRequest(null, category));
            promos.act(admin, code, new ActionRequest("CONFIRM", null, null));
        });
    }

    /** 매달 1일: 최근 60일 안에 산 회원에게 이달의 쿠폰 (월 1회, 이미 받았으면 건너뜀) */
    private void issueRegularCoupons() {
        if (regularCoupon == null) throw new IllegalStateException("정기 쿠폰 정책이 아직 없어요");
        List<Long> ids = jdbc.sql("""
                SELECT DISTINCT o.customer_id FROM orders o JOIN member m ON m.member_id = o.customer_id
                 WHERE o.orderer_type = 'CUSTOMER_TYPE.MEMBER' AND o.paid_at > NOW(3) - INTERVAL 60 DAY AND m.status = 'MEMBER_STATUS.ACTIVE'
                 ORDER BY o.customer_id""").query(Long.class).list();
        for (int i = 0; i < ids.size(); i += 500) coupons.issue(admin, regularCoupon, ids.subList(i, Math.min(ids.size(), i + 500)), "이달의 회원 쿠폰 (최근 60일 구매 회원)");
    }

    /** 평일 아침 관리자 로그인 (사무실 IP, 2단계 인증 완료). 비밀번호 로그인 화면은 거치지 않고 세션만 남겨요 */
    private void adminLogin() {
        String by = "ADMIN:" + admin.adminId();
        jdbc.sql("""
                INSERT INTO admin_session (admin_id, session_token_hash, device_name, ip_hash, ip_masked, is_allowed_ip,
                                           mfa_verified_at, last_activity_at, expires_at, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, 1, NOW(3), NOW(3), NOW(3) + INTERVAL 8 HOUR, ?, ?)""")
                .params(admin.adminId(), crypto.hash("demo-session:" + UUID.randomUUID()), "Chrome / Windows (사무실 PC)", crypto.hash("ip:" + OFFICE_IP),
                        "121.134.10.***", by, by).update();
        long sid = jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
        admin = new ActiveAdmin(admin.adminId(), sid, admin.roleCode(), admin.superAdmin(), false, true, true);
    }

    private void adminLogout() {
        jdbc.sql("""
                UPDATE admin_session SET status = 'ADMIN_SESSION_STATUS.LOGGED_OUT', ended_at = NOW(3), last_activity_at = NOW(3), updated_by = ?
                 WHERE admin_session_id = ? AND status = 'ADMIN_SESSION_STATUS.ACTIVE'""").params("ADMIN:" + admin.adminId(), admin.sessionId()).update();
    }

    /** 고객 상담: 근무 시간에 메모를 남기고(필요하면 연락처 확인 = 개인정보 열람 기록), 1~2시간 뒤 처리 완료 */
    private void consult(Flow f, LocalDateTime when, String memoType, String channel, String content, String privacyReason) {
        if (f.guest) return;
        LocalDateTime w = workTime(when.plusMinutes(r.nextInt(50)).withSecond(r.nextInt(60)));   // 상담 시각이 딱 맞아떨어지지 않게
        at(w, "상담 메모", () -> {
            orderQuery.addMemo(admin, f.orderNo, memoType, channel, content);
            if (privacyReason != null) customers.viewPrivacy(admin, f.customerId, privacyReason, null, null, OFFICE_IP);
        });
        at(w.plusMinutes(40 + r.nextInt(80)), "상담 처리", () -> {
            int seq = jdbc.sql("SELECT MAX(m.memo_seq) FROM order_admin_memo m JOIN orders o ON o.order_id = m.order_id WHERE o.order_no = ?")
                    .param(f.orderNo).query(Integer.class).single();
            orderQuery.doneMemo(admin, f.orderNo, seq);
        });
    }

    /** 평일 9:30~17:30, 점심(12~13시) 빼고로 옮겨요 (주말·밤이면 다음 평일 오전) */
    private LocalDateTime workTime(LocalDateTime t) {
        LocalDateTime x = t;
        if (!x.toLocalTime().isBefore(LocalTime.of(12, 0)) && x.toLocalTime().isBefore(LocalTime.of(13, 15))) x = x.toLocalDate().atTime(13, 15).plusMinutes(r.nextInt(60));
        if (x.toLocalTime().isAfter(LocalTime.of(17, 30))) x = x.toLocalDate().plusDays(1).atTime(9, 30).plusMinutes(r.nextInt(150));
        if (x.toLocalTime().isBefore(LocalTime.of(9, 30))) x = x.toLocalDate().atTime(9, 30).plusMinutes(r.nextInt(150));
        while (x.getDayOfWeek().getValue() > 5) x = x.toLocalDate().plusDays(1).atTime(9, 30).plusMinutes(r.nextInt(150));
        return x.withSecond(r.nextInt(60));
    }

    /** 담아 두기만: 1~2개 (품절이면 그 상품만 건너뜀) */
    private void browseCart(Member m, LocalDateTime t) {
        int added = 0;
        for (Sku k : pickSkus(t)) {
            try {
                cart.add(m.id(), k.skuCode(), 1);
                added++;
            } catch (RuntimeException ignored) {
                // 품절·판매 중지면 그 상품만 빼요
            }
        }
        if (added == 0) throw new IllegalStateException("담을 수 있는 상품이 없었어요");
    }

    /** 월말 재고 실사: 1개 모자람 + 검수 중 오염 1개 → 둘 다 다른 관리자가 승인해야 원장에 반영 (40분 뒤) */
    private void monthEndAdjust() {
        List<Map<String, Object>> rows = jdbc.sql("""
                SELECT b.sku_id, b.stock_location_id FROM stock_balance b JOIN sku k ON k.sku_id = b.sku_id
                 WHERE b.grade_type = 'STOCK_GRADE.NORMAL' AND k.status = 'SALE_STATUS.ON_SALE' AND b.on_hand_quantity - b.reserved_quantity >= 5
                 ORDER BY RAND(?) LIMIT 2""").param(r.nextInt(1_000_000)).query().listOfRows();
        if (rows.size() < 2) throw new IllegalStateException("조정할 재고가 없어요");
        String a = inventory.adjust(admin, "STOCKTAKE_DIFF", num(rows.get(0), "sku_id"), num(rows.get(0), "stock_location_id"), null, "NORMAL", null, -1,
                "월말 재고 실사: 전산 수량보다 1개 적음 (분실 추정)");
        String b = inventory.adjust(admin, "DAMAGED", num(rows.get(1), "sku_id"), num(rows.get(1), "stock_location_id"), null, "NORMAL", null, 1,
                "검수 중 오염 발견 (원단 얼룩), 판매 불가");
        at(dbNow().plusMinutes(40), "재고 조정 승인", () -> {
            inventory.approve(admin2, a);
            inventory.approve(admin2, b);
        });
    }

    private static long num(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }

    /** 리뷰 사진 자리: 그 상품의 상세 사진 1장 (없으면 사진 없이) */
    private List<byte[]> photo(String orderNo) {
        String url = jdbc.sql("""
                SELECT oi.image_url FROM order_item oi JOIN orders o ON o.order_id = oi.order_id
                 WHERE o.order_no = ? AND oi.status = 'ORDER_ITEM_STATUS.CONFIRMED' ORDER BY oi.order_item_seq LIMIT 1""")
                .param(orderNo).query(String.class).optional().orElse(null);
        if (url == null || !url.startsWith("/")) return List.of();
        Path dir = PUBLIC.resolve(url.substring(1)).getParent();
        try (var files = Files.list(dir)) {
            List<Path> list = files.filter(p -> p.toString().endsWith(".webp")).sorted().toList();
            if (list.isEmpty()) return List.of();
            return List.of(Files.readAllBytes(list.get(list.size() - 1)));
        } catch (IOException e) {
            return List.of();
        }
    }

    /**
     * AI 에이전트: 이용 약관이 오늘 시작이라(V34) 오늘 출시한 것으로 만들어요.
     * 등록 → 승인 → 키 발급 → 회원 12명 연결(장바구니 담기 단계) → 에이전트가 1~2개 담기 → 1명은 철회. 약관 시작 뒤부터 지금 사이 시각으로
     */
    private void launchAgentToday() {
        if (jdbc.sql("SELECT COUNT(*) FROM agent_client").query(Long.class).single() > 0) return;
        LocalDateTime termsAt = jdbc.sql("""
                SELECT MAX(start_at) FROM terms WHERE terms_type = 'TERMS_TYPE.AGENT' AND status = 'TERMS_STATUS.FINAL'""")
                .query(LocalDateTime.class).optional().orElse(null);
        LocalDateTime now = LocalDateTime.now();
        if (termsAt == null || !termsAt.plusMinutes(3).isBefore(now)) throw new IllegalStateException("에이전트 약관이 아직 시작 전이에요");
        long span = java.time.Duration.between(termsAt.plusMinutes(1), now.minusMinutes(1)).getSeconds();
        String[] key = new String[2];
        tx.executeWithoutResult(s -> {
            clock.travelTo(termsAt.plusMinutes(1));
            key[0] = agents.register(admin, new AgentService.NewClient("스타일메이트 AI", "(주)스타일메이트", "partner@stylemate.example",
                    "https://stylemate.example/callback", "EDIT_CART", "PARTNER"));
            agents.approve(admin, key[0]);
            key[1] = agents.issueKey(admin, key[0]).apiKey();
        });
        List<Member> active = members.stream().filter(m -> jdbc.sql("SELECT status FROM member WHERE member_id = ?").param(m.id()).query(String.class).single()
                .equals("MEMBER_STATUS.ACTIVE")).toList();
        int connected = 0;
        for (int i = 0; i < 12 && !active.isEmpty(); i++) {
            Member m = active.get(r.nextInt(active.size()));
            LocalDateTime t = termsAt.plusMinutes(1).plusSeconds(span * (i + 1) / 14);
            try {
                tx.executeWithoutResult(s -> {
                    clock.travelTo(t);
                    // 실제 순서 그대로: 연결 화면(동의 표) → 동의(1회용 연결 코드) → 에이전트가 API 키로 코드를 갱신 토큰으로 교환
                    String ticket = agents.consentScreen(m.id(), key[0], "EDIT_CART", null).consentTicket();
                    String redirect = agents.connect(m.id(), key[0], ticket, null, 90, 10, "demo").redirectTo();
                    var caller = agents.caller(key[1], "52.78.10.20");
                    String refresh = agents.exchangeCode(caller, redirect.replaceAll(".*[?&]code=([^&]+).*", "$1"));
                    String at = (String) agents.token(caller, refresh).get("accessToken");
                    var grant = agents.grant(caller, "Bearer " + at);
                    for (Sku k : pickSkus(t)) {
                        var res = agents.add(caller, grant, k.skuCode(), 1);   // 품절 등으로 거절되면 그 상품만 빠져요 (거절도 기록에 남아요)
                        if (!res.ok()) log.info("[데모 운영 기록] 에이전트 담기 거절: {}", res.message());
                    }
                });
                connected++;
                counts.merge("AI 에이전트 연결", 1, Integer::sum);
            } catch (RuntimeException ex) {
                failures.merge("AI 에이전트 연결", 1, Integer::sum);
                log.warn("[데모 운영 기록] 에이전트 연결 실패: {}", ex.getMessage());
            }
        }
        if (connected > 0) {
            var g = jdbc.sql("""
                    SELECT member_id, agent_grant_id FROM member_agent_grant WHERE status = 'AGENT_GRANT_STATUS.ACTIVE' ORDER BY agent_grant_id LIMIT 1""")
                    .query().singleRow();
            tx.executeWithoutResult(s -> {
                clock.travelTo(now.minusSeconds(30));
                agents.revokeMine(num(g, "member_id"), num(g, "agent_grant_id"));   // 써 보고 철회한 회원 1명
            });
        }
        log.info("[데모 운영 기록] AI 에이전트 '스타일메이트 AI' 오늘 출시: 회원 {}명 연결", connected);
    }

    // ------------------------------------------------------------------ 고르기

    /** 그 시각까지 가입한 회원 중 가중치대로 1명 */
    private Member pickMember(LocalDateTime t) {
        int n = 0;
        while (n < members.size() && members.get(n).joinedAt().isBefore(t.minusHours(1))) n++;
        if (n == 0) return null;
        for (int tries = 0; tries < 200; tries++) {
            Member m = members.get(r.nextInt(n));
            if (r.nextDouble() < m.weight()) return m;
        }
        return members.get(r.nextInt(n));
    }

    /** 1개 70%, 2개 25%, 3개 5%. 판매 시작한 상품만, 인기도·계절(아우터는 겨울에 많이) 반영 */
    private List<Sku> pickSkus(LocalDateTime t) {
        List<Sku> onSale = skus.stream().filter(k -> !k.saleStart().isAfter(t)).toList();
        if (onSale.isEmpty()) throw new IllegalStateException("아직 판매 시작한 상품이 없어요");
        int month = t.getMonthValue();
        double outer = month <= 2 || month >= 11 ? 2.2 : month >= 6 && month <= 8 ? 0.25 : 1.0;
        double p = r.nextDouble();
        int count = p < 0.7 ? 1 : p < 0.95 ? 2 : 3;
        List<Sku> picked = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (int tries = 0; picked.size() < count && tries < 500; tries++) {
            Sku k = onSale.get(r.nextInt(onSale.size()));
            double w = productWeight.get(k.productId()) * ("OUTER".equals(k.topCode()) ? outer : 1.0) / 3.0;
            if (r.nextDouble() < w && seen.add(k.skuId())) picked.add(k);
        }
        if (picked.isEmpty()) picked.add(onSale.get(r.nextInt(onSale.size())));
        return picked;
    }

    private List<Integer> itemSeqs(String orderNo) {
        return jdbc.sql("""
                SELECT oi.order_item_seq FROM order_item oi JOIN orders o ON o.order_id = oi.order_id
                 WHERE o.order_no = ? AND oi.status = 'ORDER_ITEM_STATUS.PAID' ORDER BY oi.order_item_seq""").param(orderNo).query(Integer.class).list();
    }

    private List<String> shipmentSkuCodes(String shipmentNo) {
        return jdbc.sql("""
                SELECT k.sku_code FROM shipment_item si JOIN shipment s ON s.shipment_id = si.shipment_id
                  JOIN order_item oi ON oi.order_id = si.order_id AND oi.order_item_seq = si.order_item_seq JOIN sku k ON k.sku_id = oi.sku_id
                 WHERE s.shipment_no = ? ORDER BY si.shipment_item_seq""").param(shipmentNo).query(String.class).list();
    }

    private LocalDateTime dbNow() {
        return jdbc.sql("SELECT NOW(3)").query(LocalDateTime.class).single();
    }

    private int hour() {
        int total = 0;
        for (int w : HOUR) total += w;
        int h = r.nextInt(total), i = 0;
        while (h >= HOUR[i]) h -= HOUR[i++];
        return i;
    }

    private int poisson(double lambda) {
        if (lambda <= 0) return 0;
        double l = Math.exp(-lambda), p = 1;
        int k = 0;
        do {
            k++;
            p *= r.nextDouble();
        } while (p > l);
        return k - 1;
    }
}
