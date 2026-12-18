package com.fashionshop.demo;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.cart.CartService;
import com.fashionshop.order.AdminOrderService;
import com.fashionshop.order.AdminShippingService;
import com.fashionshop.order.OrderService;
import com.fashionshop.order.OrderService.CreateRequest;
import com.fashionshop.payment.PaymentService;
import com.fashionshop.review.ReviewService;
import com.fashionshop.review.ReviewService.ReviewForm;

/**
 * 데모 리뷰: 실제 쇼핑몰처럼 상품마다 리뷰 2~7개 (리뷰가 하나도 없을 때만, 데모 프로필).
 * 리뷰는 "산 사람만"(구매 인증, RV)이라 진짜 흐름을 그대로 거쳐요:
 *   데모 고객 장바구니 → 주문 → 카드 결제(데모 토스 창구가 승인) → 출고 지시 → 피킹·포장 → 송장 → 집하 → 배송 완료 → 구매 확정 → 리뷰 → 일부는 관리자 답변.
 * 그래서 주문·결제·출고·재고·적립금 기록이 모두 실제 규칙대로 남아요.
 * 단, 주문·배송 기록의 시각은 만든 날(오늘)이에요. 리뷰 작성일·답변일만 최근 4개월 안으로 흩어 놔요(상품 화면에 날짜가 보여서).
 */
@Component
@Profile("demo")
public class DemoReviewSeeder {

    private static final Logger log = LoggerFactory.getLogger(DemoReviewSeeder.class);
    /** 포장 사진 자리: 가장 작은 JPEG */
    private static final byte[] JPEG = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10, 'J', 'F', 'I', 'F', 0, (byte) 0xFF, (byte) 0xD9 };
    private static final int BATCH = 25;

    private final JdbcClient jdbc;
    private final CartService cart;
    private final OrderService orders;
    private final PaymentService payments;
    private final AdminOrderService adminOrders;
    private final AdminShippingService shipping;
    private final ReviewService reviews;

    public DemoReviewSeeder(JdbcClient jdbc, CartService cart, OrderService orders, PaymentService payments, AdminOrderService adminOrders,
                            AdminShippingService shipping, ReviewService reviews) {
        this.jdbc = jdbc;
        this.cart = cart;
        this.orders = orders;
        this.payments = payments;
        this.adminOrders = adminOrders;
        this.shipping = shipping;
        this.reviews = reviews;
    }

    /** 리뷰 1개가 될 주문 1건 */
    private record Plan(long memberId, String productCode, String topCode, String skuCode, String sizeName) {
    }

    private record Placed(Plan plan, String orderNo) {
    }

    /** 돌려준 값 = 만든 리뷰 수 */
    public int seed(long adminId) {
        if (jdbc.sql("SELECT COUNT(*) FROM review").query(Long.class).single() > 0) return 0;
        Random r = new Random(20261217L);
        ActiveAdmin admin = new ActiveAdmin(adminId, 0, "SUPER", true, false, true, true);

        // 주문할 수 있는 데모 회원: 활동 중 · 배송지 있음 · 장바구니 비어 있음 · 결제 대기 주문 없음
        List<Long> members = jdbc.sql("""
                SELECT m.member_id FROM member m
                 WHERE m.status = 'MEMBER_STATUS.ACTIVE'
                   AND EXISTS (SELECT 1 FROM member_address a WHERE a.member_id = m.member_id)
                   AND NOT EXISTS (SELECT 1 FROM cart_item c WHERE c.member_id = m.member_id)
                   AND NOT EXISTS (SELECT 1 FROM orders o WHERE o.customer_id = m.member_id AND o.status = 'ORDER_STATUS.PENDING')
                 ORDER BY m.member_id""").query(Long.class).list();
        if (members.isEmpty()) return 0;

        // 상품마다 리뷰 2~7개, 사이즈는 재고가 넉넉한(3개 이상) SKU 중에서
        List<Map<String, Object>> products = jdbc.sql("""
                SELECT p.product_id, p.product_code, COALESCE(tc.category_code, c.category_code) AS top_code
                  FROM product p JOIN category c ON c.category_id = p.category_id LEFT JOIN category tc ON tc.category_id = c.parent_category_id
                 WHERE p.status = 'PRODUCT_STATUS.ON_SALE' ORDER BY p.product_id""").query().listOfRows();
        List<Plan> plans = new ArrayList<>();
        for (Map<String, Object> p : products) {
            List<Map<String, Object>> skus = jdbc.sql("""
                    SELECT k.sku_code, z.size_name FROM sku k JOIN size z ON z.size_id = k.size_id
                      JOIN stock_balance b ON b.sku_id = k.sku_id AND b.grade_type = 'STOCK_GRADE.NORMAL'
                     WHERE k.product_id = ? AND k.status = 'SALE_STATUS.ON_SALE'
                     GROUP BY k.sku_id, k.sku_code, z.size_name HAVING SUM(b.on_hand_quantity - b.reserved_quantity) >= 3
                     ORDER BY k.sku_id""").param(p.get("product_id")).query().listOfRows();
            if (skus.isEmpty()) continue;
            int n = 2 + r.nextInt(6);
            for (int i = 0; i < n; i++) {
                Map<String, Object> k = skus.get(r.nextInt(skus.size()));
                plans.add(new Plan(members.get(r.nextInt(members.size())), (String) p.get("product_code"), (String) p.get("top_code"),
                        (String) k.get("sku_code"), (String) k.get("size_name")));
            }
        }

        java.util.Map<String, java.util.Set<String>> usedByProduct = new java.util.HashMap<>();
        int made = 0;
        int failed = 0;
        long trackBase = 700_000_000_000L + (System.currentTimeMillis() / 1000) % 90_000_000L * 1000;
        DemoTossGateway.seeding.set(true);
        try {
            for (int from = 0; from < plans.size(); from += BATCH) {
                List<Placed> batch = new ArrayList<>();
                for (Plan pl : plans.subList(from, Math.min(plans.size(), from + BATCH))) {
                    try {
                        batch.add(new Placed(pl, orderAndPay(pl)));
                    } catch (RuntimeException e) {
                        failed++;
                        log.warn("[데모 리뷰] 주문을 못 만들었어요 ({}): {}", pl.productCode(), e.getMessage());
                        jdbc.sql("DELETE FROM cart_item WHERE member_id = ?").param(pl.memberId()).update();   // 다음 주문에 섞이지 않게
                    }
                }
                if (batch.isEmpty()) continue;
                List<String> nos = batch.stream().map(Placed::orderNo).toList();
                adminOrders.instruct(admin, nos);
                List<String> shipments = new ArrayList<>();
                for (Placed b : batch) {
                    String s = jdbc.sql("SELECT s.shipment_no FROM shipment s JOIN orders o USING (order_id) WHERE o.order_no = ? ORDER BY s.shipment_id LIMIT 1")
                            .param(b.orderNo()).query(String.class).optional().orElse(null);
                    if (s == null) continue;
                    try {
                        shipping.scan(admin, s, b.plan().skuCode());
                        shipping.pack(admin, s, "S", JPEG);
                        shipping.registerTracking(admin, s, String.valueOf(trackBase + (long) from * 2 + shipments.size()));
                        shipments.add(s);
                    } catch (RuntimeException e) {
                        log.warn("[데모 리뷰] 출고를 못 했어요 ({}): {}", b.orderNo(), e.getMessage());
                    }
                }
                if (shipments.isEmpty()) continue;
                shipping.pickUp(admin, shipments);
                List<String> deliveries = jdbc.sql("""
                        SELECT d.delivery_no FROM delivery d JOIN orders o USING (order_id)
                         WHERE o.order_no IN (%s)""".formatted(String.join(",", nos.stream().map(x -> "?").toList())))
                        .params(new ArrayList<Object>(nos)).query(String.class).list();
                shipping.deliver(admin, deliveries, "DOOR", "문 앞 배송");
                for (Placed b : batch) {
                    try {
                        orders.confirm(b.plan().memberId(), b.orderNo());
                        int rating = DemoReviewTexts.rating(r);
                        String feel = DemoReviewTexts.sizeFeel(r);
                        String text = DemoReviewTexts.content(r, b.plan().topCode(), rating, feel, b.plan().sizeName(),
                                usedByProduct.computeIfAbsent(b.plan().productCode(), k -> new java.util.HashSet<>()));
                        long id = reviews.write(b.plan().memberId(), new ReviewForm(b.orderNo(), b.plan().productCode(), rating, feel, text), List.of());
                        boolean reply = rating <= 3 || r.nextInt(100) < 25;
                        if (reply) reviews.reply(admin, id, DemoReviewTexts.reply(r, rating));
                        // 작성일을 최근 4개월 안으로 흩어요 (답변은 작성 다음 날쯤)
                        LocalDateTime at = LocalDateTime.now().minusDays(2 + r.nextInt(120)).withHour(8 + r.nextInt(15)).withMinute(r.nextInt(60));
                        jdbc.sql("UPDATE review SET created_at = ?, replied_at = IF(reply_content IS NULL, NULL, ?), updated_by = 'SYSTEM:DEMO' WHERE review_id = ?")
                                .params(at, at.plusHours(10 + r.nextInt(30)), id).update();
                        made++;
                    } catch (RuntimeException e) {
                        failed++;
                        log.warn("[데모 리뷰] 리뷰를 못 남겼어요 ({}): {}", b.orderNo(), e.getMessage());
                    }
                }
                log.info("[데모 리뷰] {} / {}개 만들었어요", made, plans.size());
            }
        } finally {
            DemoTossGateway.seeding.remove();
        }
        if (failed > 0) log.warn("[데모 리뷰] 실패 {}건 (위 경고 참고)", failed);
        return made;
    }

    /**
     * 이미 만든 데모 리뷰의 문장만 지금 문장 규칙으로 다시 써요 (별점·사이즈 체감·날짜·주문은 그대로).
     * 고객이 직접 고친 리뷰(수정 일시 있음)와 데모가 아닌 리뷰는 건드리지 않아요. 켤 때 --shop.demo.reviews-rewrite=true 로 한 번만.
     */
    public int rewriteTexts() {
        Random r = new Random(20261218L);
        java.util.Map<Long, java.util.Set<String>> used = new java.util.HashMap<>();
        int n = 0;
        for (Map<String, Object> v : jdbc.sql("""
                SELECT rv.review_id, rv.product_id, rv.rating, rv.size_feel_type, z.size_name, COALESCE(tc.category_code, c.category_code) AS top_code
                  FROM review rv JOIN sku k ON k.sku_id = rv.sku_id JOIN size z ON z.size_id = k.size_id
                  JOIN product p ON p.product_id = rv.product_id JOIN category c ON c.category_id = p.category_id
                  LEFT JOIN category tc ON tc.category_id = c.parent_category_id
                 WHERE rv.created_by LIKE 'CUSTOMER:%' AND rv.updated_by = 'SYSTEM:DEMO' AND rv.review_edited_at IS NULL
                   AND rv.status = 'REVIEW_STATUS.POSTED' ORDER BY rv.review_id""").query().listOfRows()) {
            long productId = ((Number) v.get("product_id")).longValue();
            String feel = ((String) v.get("size_feel_type")).substring("SIZE_FEEL_TYPE.".length());
            String text = DemoReviewTexts.content(r, (String) v.get("top_code"), ((Number) v.get("rating")).intValue(), feel,
                    (String) v.get("size_name"), used.computeIfAbsent(productId, k -> new java.util.HashSet<>()));
            n += jdbc.sql("UPDATE review SET review_content = ? WHERE review_id = ?").params(text, v.get("review_id")).update();
        }
        return n;
    }

    /** 장바구니 → 주문 → 카드 결제(승인). 돌려준 값 = 주문번호 */
    private String orderAndPay(Plan pl) {
        cart.add(pl.memberId(), pl.skuCode(), 1);
        var c = orders.checkout(pl.memberId());
        if (!c.problems().isEmpty()) throw new IllegalStateException(String.join(", ", c.problems()));
        var addr = c.addresses().stream().filter(a -> a.shipping().available()).findFirst()
                .orElseThrow(() -> new IllegalStateException("배송할 수 있는 주소가 없어요"));
        long amount = c.itemsTotal() + addr.shipping().total();
        var created = orders.create(pl.memberId(), new CreateRequest(UUID.randomUUID().toString(), addr.addressSeq(), c.purchaseTerms().termsId(),
                true, amount, null, 0L, null, null), null, null);
        var started = payments.start(pl.memberId(), created.orderNo(), "CARD", true, null, null);
        var out = payments.confirm(pl.memberId(), DemoTossGateway.KEY_PREFIX + UUID.randomUUID(), started.pgOrderNo(), started.amount());
        if (out.result() != PaymentService.Result.PAID) throw new IllegalStateException("결제 실패: " + out.message());
        return created.orderNo();
    }
}
