package com.fashionshop.demo;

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

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.benefit.BenefitJobs;
import com.fashionshop.benefit.BenefitService.CouponOption;
import com.fashionshop.cart.CartService;
import com.fashionshop.common.SeedGate;
import com.fashionshop.common.db.DbClock;
import com.fashionshop.customer.CustomerAccountService.AddressForm;
import com.fashionshop.customer.CustomerSessionService;
import com.fashionshop.inventory.AdminInventoryService;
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
import com.fashionshop.review.ReviewService;
import com.fashionshop.review.ReviewService.ReviewForm;

/**
 * 데모 "1년 운영 기록": 2026-01-01부터 오늘까지 쇼핑몰을 운영한 것처럼 주문을 날짜별로 만들어요 (주문이 하나도 없을 때만, 데모 프로필).
 * DB 시계({@link DbClock})를 그 시각으로 돌려 놓고 진짜 서비스를 그대로 불러서, 주문·결제·출고·배송·구매 확정·리뷰·취소·반품·교환·환불·
 * 적립금·쿠폰·재고 기록이 모두 그날 날짜로 실제 규칙대로 남아요.
 * 모든 일은 시각 순서대로 한 줄로 처리해요(적립금 잔액·재고 원장이 순서대로 쌓이게). 오늘 이후의 일은 만들지 않아요 → 최근 주문은 배송 중 등으로 남아요.
 * 만드는 동안에는 정기 작업을 멈추고({@link SeedGate}), 자동 구매 확정·적립금/쿠폰 만료는 매일 새벽 일로 직접 돌려요.
 * 한계: 지금 탈퇴·정지 상태인 회원은 주문하지 않아요(고객 기록을 먼저 다 만든 뒤에 주문을 만들어서). 주소는 지금 있는 배송지를 써요.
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

    public DemoHistorySeeder(JdbcClient jdbc, TransactionTemplate tx, DbClock clock, CartService cart, OrderService orders, PaymentService payments,
                             AdminOrderService adminOrders, AdminShippingService shipping, ReviewService reviews, ClaimService claims,
                             AdminReturnService returns, GuestOrderService guests, CustomerSessionService sessions, AdminInventoryService inventory,
                             BenefitJobs benefitJobs) {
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
    }

    // ------------------------------------------------------------------ 일정표

    /** 할 일 1개: 시각 순서, 같은 시각이면 넣은 순서 */
    private record Ev(LocalDateTime at, long seq, String kind, Runnable action) {
    }

    private final PriorityQueue<Ev> queue = new PriorityQueue<>(Comparator.comparing(Ev::at).thenComparingLong(Ev::seq));
    private long seq;
    private LocalDateTime end;

    private void at(LocalDateTime when, String kind, Runnable action) {
        if (when.isAfter(end)) return;   // 오늘 이후의 일은 만들지 않아요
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

    /** 돌려준 값 = 만든 주문 수 (주문이 이미 있으면 0) */
    public int seed(long adminId) {
        if (jdbc.sql("SELECT COUNT(*) FROM orders").query(Long.class).single() > 0) return 0;
        long started = System.currentTimeMillis();
        r = new Random(20260101L);
        admin = new ActiveAdmin(adminId, 0, "SUPER", true, false, true, true);
        end = LocalDateTime.now().minusMinutes(10);
        load();
        planDays();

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
        log.info("[데모 운영 기록] 회원 {}명, 판매 SKU {}개로 {} ~ {} 기록을 만들어요 (몇 분 걸려요)", members.size(), skus.size(), START, end.toLocalDate());
    }

    /** 날마다: 주문 수(가입 회원 수 × 확률 × 계절·요일), 로그인, 새벽 정기 작업, 월요일 입고 */
    private void planDays() {
        for (LocalDate d = START; !d.isAfter(end.toLocalDate()); d = d.plusDays(1)) {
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
                    if (m != null) sessions.loginAfterSignup(m.id(), m.ip());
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
            if (day.getDayOfWeek() == DayOfWeek.MONDAY) at(day.atTime(9, 30), "입고", this::restock);
        }
    }

    // ------------------------------------------------------------------ 주문

    private void placeMember(LocalDateTime t) {
        Member m = pickMember(t);
        if (m == null) throw new IllegalStateException("주문할 회원이 아직 없어요");
        placeMember(t, m);
    }

    private void placeMember(LocalDateTime t, Member m) {
        jdbc.sql("DELETE FROM cart_item WHERE member_id = ?").param(m.id()).update();   // 지난 장바구니가 섞이지 않게
        clock.travelTo(t.minusMinutes(5 + r.nextInt(20)));
        sessions.loginAfterSignup(m.id(), m.ip());
        clock.travelTo(t);
        for (Sku k : pickSkus(t)) cart.add(m.id(), k.skuCode(), 1);
        var c = orders.checkout(m.id());
        if (!c.problems().isEmpty()) throw new IllegalStateException(String.join(", ", c.problems()));
        var addr = c.addresses().stream().filter(a -> a.shipping().available()).findFirst()
                .orElseThrow(() -> new IllegalStateException("배송할 수 있는 주소가 없어요"));
        // 가입 쿠폰이 있으면 대부분 써요. 적립금은 가끔 (100원 단위, 결제 금액이 1,000원은 남게)
        CouponOption coupon = c.benefits().coupons().stream().filter(CouponOption::usable).findFirst()
                .filter(x -> r.nextDouble() < 0.8).orElse(null);
        long discount = coupon == null ? 0 : coupon.discount();
        long point = 0;
        if (c.benefits().pointMax() >= 1000 && r.nextDouble() < 0.35) {
            point = Math.min(c.benefits().pointMax(), c.itemsTotal() - discount - 1000) / 100 * 100;
            if (point < 100) point = 0;
        }
        long amount = c.itemsTotal() - discount - point + addr.shipping().total();
        var created = orders.create(m.id(), new CreateRequest(UUID.randomUUID().toString(), addr.addressSeq(), c.purchaseTerms().termsId(), true, amount,
                coupon == null ? null : coupon.couponIssueId(), point, null), m.ip(), null);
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
        f.shipmentNo = jdbc.sql("SELECT s.shipment_no FROM shipment s JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY s.shipment_id LIMIT 1")
                .param(f.orderNo).query(String.class).single();
        LocalDateTime packed = t.plusMinutes(30 + r.nextInt(90));
        at(packed, "포장", () -> {
            for (String code : shipmentSkuCodes(f.shipmentNo)) shipping.scan(admin, f.shipmentNo, code);
            shipping.pack(admin, f.shipmentNo, "S", JPEG);
            shipping.registerTracking(admin, f.shipmentNo, String.valueOf(tracking++));
            LocalDateTime pick = packed.toLocalDate().atTime(17, 30);
            at(pick, "집하", () -> {
                pickUp(f.shipmentNo);
                at(deliveryTime(pick), "배송 완료", () -> {
                    deliver(f.shipmentNo);
                    afterDelivered(f);
                });
            });
        });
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
        long id = reviews.write(f.customerId, new ReviewForm(f.orderNo, productCode, rating, feel, text), List.of());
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
    }

    /** 월요일 아침: 남은 재고가 3개 이하인 SKU를 10개씩 입고 (물류센터별로 한 번에) */
    private void restock() {
        Map<Long, List<AdminInventoryService.ReceiptLine>> byLocation = new HashMap<>();
        for (var row : jdbc.sql("""
                SELECT b.stock_location_id, b.sku_id FROM stock_balance b JOIN sku k ON k.sku_id = b.sku_id
                 WHERE b.grade_type = 'STOCK_GRADE.NORMAL' AND k.status = 'SALE_STATUS.ON_SALE'
                 GROUP BY b.stock_location_id, b.sku_id HAVING SUM(b.on_hand_quantity - b.reserved_quantity) <= 3""").query().listOfRows()) {
            byLocation.computeIfAbsent(((Number) row.get("stock_location_id")).longValue(), k -> new ArrayList<>())
                    .add(new AdminInventoryService.ReceiptLine(((Number) row.get("sku_id")).longValue(), 10, 0));
        }
        for (var e : byLocation.entrySet()) inventory.receive(admin, e.getKey(), e.getValue(), "정기 입고 (주간 재주문)");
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
