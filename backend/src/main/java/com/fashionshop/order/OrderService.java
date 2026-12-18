package com.fashionshop.order;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.benefit.BenefitService;
import com.fashionshop.cart.CartService;
import com.fashionshop.product.catalog.ProductCatalogService;
import com.fashionshop.cart.CartService.CartLine;
import com.fashionshop.cart.CartService.LineState;
import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.customer.CustomerAccountService;
import com.fashionshop.payment.PaymentMessages;

/**
 * 주문 (docs/design/reduced/03-order.md). 지금은 회원 주문만 (비회원 주문은 다음 단계)
 *
 * 흐름: 장바구니에서 고른 줄 → 주문서(배송지·배송비·약관) → 주문 만들기(결제 대기 + 재고 예약 30분) → 결제(PaymentService)
 * - 주문 상태 = 돈(결제 대기 → 결제 완료 / 취소 / 만료), 주문 상품 상태 = 물건. 물건 1개 = 주문 상품 1줄
 * - 금액은 언제나 서버가 DB 가격으로 계산해요. 화면이 보낸 금액은 "고객이 본 금액과 같은지" 확인용으로만 써요
 * - 같은 주문 요청 키로 두 번 보내면(두 번 클릭) 주문이 하나만 생겨요 (O-07)
 * - 새 주문을 만들면, 결제하지 않고 남은 이전 결제 대기 주문은 "새 주문으로 대체"로 취소해서 재고 예약을 풀어요
 */
@Service
public class OrderService {

    public static final int PAYMENT_MINUTES = 30;       // O-32 결제 만료 = 생성 + 30분
    public static final int PAYMENT_MAX_MINUTES = 60;   // 결제를 시작하면 늘어나요(상한 생성 + 60분)
    static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final JdbcClient jdbc;
    private final CartService cart;
    private final CryptoService crypto;
    private final DbSession session;
    private final BenefitService benefits;
    private final String trackingUrl;
    private final SecureRandom random = new SecureRandom();

    public OrderService(JdbcClient jdbc, CartService cart, CryptoService crypto, DbSession session, BenefitService benefits,
                        @Value("${shop.shipping.tracking-url:}") String trackingUrl) {
        this.trackingUrl = trackingUrl;
        this.jdbc = jdbc;
        this.cart = cart;
        this.crypto = crypto;
        this.session = session;
        this.benefits = benefits;
    }

    // ================================================================ 배송비

    /** 배송비 계산 결과. zoneType: NONE·JEJU·REMOTE. available=false면 배송할 수 없는 지역 */
    public record ShippingQuote(String zoneType, String zoneName, long baseFee, long surchargeFee, boolean available,
                                LocalDateTime policyStartAt, long freeThreshold) {
        public long total() {
            return baseFee + surchargeFee;
        }
    }

    /** 지금 적용 중인 배송비 정책으로 계산. 무료배송 기준은 쿠폰 전 상품 합계, 제주·도서산간 추가비는 무료배송이어도 붙어요 */
    @Transactional(readOnly = true)
    public ShippingQuote quote(long itemsTotal, String zipCode) {
        var policy = jdbc.sql("""
                SELECT start_at, base_shipping_fee, free_shipping_threshold_amount, jeju_surcharge_fee, remote_surcharge_fee
                  FROM shipping_fee_policy WHERE status = 'VERSION_STATUS.ACTIVE' AND start_at <= NOW(3)
                 ORDER BY start_at DESC LIMIT 1""")
                .query((rs, i) -> new Object[] { rs.getTimestamp(1).toLocalDateTime(), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5) })
                .optional().orElseThrow(() -> new IllegalStateException("배송비 정책이 없어요 (V19 기초 데이터)"));
        LocalDateTime start = (LocalDateTime) policy[0];
        long base = itemsTotal >= (long) policy[2] ? 0 : (long) policy[1];
        var zone = jdbc.sql("""
                SELECT zone_type, zone_name FROM delivery_zone
                 WHERE policy_start_at = ? AND ? BETWEEN zip_code_from AND zip_code_to ORDER BY zone_seq LIMIT 1""")
                .params(start, zipCode)
                .query((rs, i) -> new String[] { rs.getString(1).substring("DELIVERY_ZONE_TYPE.".length()), rs.getString(2) })
                .optional().orElse(new String[] { "NONE", null });
        long surcharge = switch (zone[0]) {
            case "JEJU" -> (long) policy[3];
            case "REMOTE" -> (long) policy[4];
            default -> 0;
        };
        return new ShippingQuote(zone[0], zone[1], base, surcharge, !"UNAVAILABLE".equals(zone[0]), start, (long) policy[2]);
    }

    // ================================================================ 주문서

    public record AddressOption(int addressSeq, String alias, String recipientName, String recipientPhone, String zipCode,
                                String roadAddress, String detailAddress, String deliveryRequest, boolean isDefault,
                                ShippingQuote shipping) {
    }

    public record Terms(long termsId, String title, String content) {
    }

    /** 주문서 화면: 고른 줄(지금 가격·재고) + 배송지마다 배송비 + 구매 조건 약관. problems가 있으면 주문할 수 없어요 */
    public record Checkout(List<CartLine> lines, long itemsTotal, int itemCount, List<AddressOption> addresses,
                           Terms purchaseTerms, List<String> problems, String ordererName, String ordererPhone, String ordererEmail,
                           String pgCustomerKey, BenefitService.CheckoutBenefits benefits) {
    }

    /** 탈퇴 신청(보류·유예) 중에는 새 주문을 받지 않아요. 이미 있는 주문의 결제·배송·확정·교환·반품은 그대로 진행 (2026-12-06 사용자 결정) */
    static final String WITHDRAWING = "탈퇴 신청 중에는 새 주문을 할 수 없어요. 이미 한 주문은 그대로 진행돼요(내 정보에서 탈퇴를 철회하면 다시 주문할 수 있어요)";

    @Transactional
    public Checkout checkout(long memberId) {
        var view = cart.view(memberId);
        List<CartLine> chosen = view.lines().stream().filter(CartLine::selected).toList();
        List<String> problems = new ArrayList<>();
        if (chosen.isEmpty()) problems.add("주문할 상품을 장바구니에서 골라 주세요");
        String memberStatus = jdbc.sql("SELECT status FROM member WHERE member_id = ?").param(memberId).query(String.class).single();
        if ("MEMBER_STATUS.WITHDRAW_REQUESTED".equals(memberStatus)) problems.add(WITHDRAWING);
        for (CartLine l : chosen) {
            if (l.state() != LineState.OK) problems.add(l.productName() + " (" + l.colorName() + "/" + l.sizeName() + "): " + l.message());
        }
        long itemsTotal = chosen.stream().filter(l -> l.state() == LineState.OK).mapToLong(CartLine::lineTotal).sum();
        int count = chosen.stream().filter(l -> l.state() == LineState.OK).mapToInt(CartLine::quantity).sum();

        List<AddressOption> addresses = jdbc.sql("""
                SELECT address_seq, address_alias, recipient_name_encrypted, recipient_phone_encrypted, zip_code, road_address,
                       detail_address_encrypted, delivery_request_encrypted, is_default
                  FROM member_address WHERE member_id = ? ORDER BY is_default DESC, address_seq""")
                .param(memberId)
                .query((rs, i) -> new AddressOption(rs.getInt(1), rs.getString(2), crypto.decrypt(rs.getBytes(3)), crypto.decrypt(rs.getBytes(4)),
                        rs.getString(5), rs.getString(6), crypto.decrypt(rs.getBytes(7)),
                        rs.getBytes(8) == null ? null : crypto.decrypt(rs.getBytes(8)), rs.getBoolean(9), null))
                .list().stream()
                .map(a -> new AddressOption(a.addressSeq(), a.alias(), a.recipientName(), a.recipientPhone(), a.zipCode(), a.roadAddress(),
                        a.detailAddress(), a.deliveryRequest(), a.isDefault(), quote(itemsTotal, a.zipCode())))
                .toList();
        if (addresses.isEmpty()) problems.add("배송지를 먼저 추가해 주세요");

        // 주문자 = 로그인한 회원 (화면에 보여 주기만, 주문에는 암호문을 그대로 복사). 토스 위젯용 결제사 고객 키(무작위 UUID, C-81)
        var who = jdbc.sql("""
                SELECT p.name_encrypted, p.phone_encrypted, p.email_masked, m.pg_customer_key
                  FROM customer_privacy p JOIN member m ON m.member_id = p.customer_id WHERE p.customer_id = ?""")
                .param(memberId).query((rs, i) -> new String[] { crypto.decrypt(rs.getBytes(1)), crypto.decrypt(rs.getBytes(2)), rs.getString(3), rs.getString(4) })
                .single();
        return new Checkout(chosen, itemsTotal, count, addresses, purchaseTerms(), problems, who[0], who[1], who[2], who[3],
                benefits.forCheckout(memberId, units(chosen.stream().filter(l -> l.state() == LineState.OK).toList()), quote(itemsTotal, "00000").baseFee()));
    }

    /** 장바구니 줄 → 물건 1개씩 (주문 상품 줄과 같은 순서) */
    static List<BenefitService.Unit> units(List<CartLine> lines) {
        List<BenefitService.Unit> out = new ArrayList<>();
        for (CartLine l : lines) {
            boolean onSale = l.listPrice() != null && l.price() != null && l.price() < l.listPrice();
            for (int q = 0; q < l.quantity(); q++) out.add(new BenefitService.Unit(l.productCode(), l.price(), onSale));
        }
        return out;
    }

    Terms purchaseTerms() {
        return jdbc.sql("""
                SELECT terms_id, terms_title, terms_content FROM terms
                 WHERE terms_type = 'TERMS_TYPE.PURCHASE' AND status = 'TERMS_STATUS.FINAL' AND start_at <= NOW(3)
                 ORDER BY start_at DESC LIMIT 1""")
                .query((rs, i) -> new Terms(rs.getLong(1), rs.getString(2), rs.getString(3))).single();
    }

    // ================================================================ 주문 만들기

    public record CreateRequest(String requestKey, Integer addressSeq, Long purchaseTermsId, boolean purchaseAgreed, Long expectedAmount,
                                Long couponIssueId, Long pointUse, Long shippingCouponIssueId, String deliveryRequest) {
    }

    /** 배송 요청 사항 최대 글자 수 (택배 송장에 찍히는 칸이라 짧게) */
    public static final int DELIVERY_REQUEST_MAX = 100;
    public static final String DELIVERY_REQUEST_TOO_LONG = "배송 요청 사항은 " + DELIVERY_REQUEST_MAX + "자까지 적을 수 있어요";

    /** 주문을 만든 결과: 결제창에 넘길 값 */
    public record Created(String orderNo, long amount, String orderName, LocalDateTime paymentExpiresAt) {
    }

    @Transactional
    public Created create(long memberId, CreateRequest req, String ipMasked, String ipHash) {
        if (req.requestKey() == null || !req.requestKey().matches("[A-Za-z0-9-]{16,64}")) throw new BusinessRuleException("주문 요청 키가 올바르지 않아요. 새로고침해 주세요");
        // 회원 행을 잠가요: 두 탭에서 동시에 주문해도 차례로 처리돼요
        String status = jdbc.sql("SELECT status FROM member WHERE member_id = ? FOR UPDATE").param(memberId).query(String.class).single();
        if ("MEMBER_STATUS.WITHDRAW_REQUESTED".equals(status)) throw new BusinessRuleException(WITHDRAWING);
        if (!"MEMBER_STATUS.ACTIVE".equals(status)) throw new BusinessRuleException("지금 회원 상태로는 주문할 수 없어요");

        // 같은 요청 키 = 같은 주문 (두 번 클릭·새로고침)
        var same = jdbc.sql("SELECT customer_id, order_no FROM orders WHERE order_request_key = ?").param(req.requestKey())
                .query((rs, i) -> new Object[] { rs.getLong(1), rs.getString(2) }).optional();
        if (same.isPresent()) {
            if ((long) same.get()[0] != memberId) throw new BusinessRuleException("주문 요청 키가 올바르지 않아요. 새로고침해 주세요");
            return summary((String) same.get()[1]);
        }

        if (!req.purchaseAgreed()) throw new BusinessRuleException("구매 조건을 확인하고 동의해 주세요 (전자상거래법 8조)");
        Terms terms = purchaseTerms();
        if (req.purchaseTermsId() == null || req.purchaseTermsId() != terms.termsId()) {
            throw new BusinessRuleException("구매 조건 약관이 바뀌었어요. 새로고침해서 다시 확인해 주세요");
        }
        Checkout c = checkout(memberId);
        if (!c.problems().isEmpty()) throw new BusinessRuleException(c.problems());
        AddressOption picked = c.addresses().stream().filter(a -> req.addressSeq() != null && a.addressSeq() == req.addressSeq()).findFirst()
                .orElseThrow(() -> new BusinessRuleException("배송지를 골라 주세요"));
        // 배송 요청은 주문서에서 고른 값(빈 값 = 요청 없음). 보내지 않으면(null) 주소록에 저장된 요청을 써요
        AddressOption addr = picked;
        if (req.deliveryRequest() != null) {
            String dr = req.deliveryRequest().strip();
            if (dr.length() > DELIVERY_REQUEST_MAX) throw new BusinessRuleException(DELIVERY_REQUEST_TOO_LONG);
            addr = new AddressOption(picked.addressSeq(), picked.alias(), picked.recipientName(), picked.recipientPhone(), picked.zipCode(),
                    picked.roadAddress(), picked.detailAddress(), dr.isEmpty() ? null : dr, picked.isDefault(), picked.shipping());
        }
        if (!addr.shipping().available()) throw new BusinessRuleException("이 주소는 배송할 수 없는 지역이에요");

        ShippingQuote ship = addr.shipping();
        String by = "CUSTOMER:" + memberId;
        List<Long> replaced = new ArrayList<>();
        // 0) 이전 결제 대기 주문 정리 → "새 주문으로 대체" (재고 예약이 풀리고 쿠폰·적립금이 돌아와요).
        //    새 주문의 쿠폰·적립금을 계산하기 전에 해야 결제창을 닫고 다시 주문할 때 같은 쿠폰을 쓸 수 있어요. 실패하면 거래째 되돌아가요
        //    결제창만 열고 승인 요청을 안 보낸 결제(결제 키 없음)는 "새 시도로 대체"로 닫아요: 승인 요청을 보내야 돈이 빠지므로 안전해요.
        //    (나중에 그 창에서 결제를 끝내도 승인 단계에서 닫힌 결제라 거절돼요.) 승인 요청을 보낸 결제·확인 필요가 있는 주문은 건드리지 않아요
        List<Long> openWindows = jdbc.sql("""
                SELECT p.payment_id FROM payment p JOIN orders o ON o.order_id = p.order_id
                 WHERE o.customer_id = ? AND o.status = 'ORDER_STATUS.PENDING' AND o.order_id <> ?
                   AND p.status = 'PAYMENT_STATUS.IN_PROGRESS' AND p.pg_payment_key IS NULL FOR UPDATE""")
                .params(memberId, 0L).query(Long.class).list();
        for (long p : openWindows) {
            session.set(DbSession.PAYMENT_REASON_TYPE, "SUPERSEDED");
            session.set(DbSession.PAYMENT_ACTOR_TYPE, "CUSTOMER");
            jdbc.sql("UPDATE payment SET status = 'PAYMENT_STATUS.ABORTED', updated_by = ? WHERE payment_id = ? AND status = 'PAYMENT_STATUS.IN_PROGRESS'")
                    .params(by, p).update();
        }
        List<Long> old = jdbc.sql("""
                SELECT o.order_id FROM orders o
                 WHERE o.customer_id = ? AND o.status = 'ORDER_STATUS.PENDING' AND o.order_id <> ?
                   AND NOT EXISTS (SELECT 1 FROM payment p WHERE p.order_id = o.order_id
                                    AND p.status IN ('PAYMENT_STATUS.IN_PROGRESS', 'PAYMENT_STATUS.UNKNOWN'))""")
                .params(memberId, 0L).query(Long.class).list();
        for (long o : old) {
            closeUnpaid(o, "CANCELED", "REPLACED", "새 주문으로 대체", by, null);
            replaced.add(o);
        }

        // 쿠폰·적립금: 물건마다 몫을 먼저 나눠요 (주문 상품은 넣은 뒤 금액을 못 바꿔요, T3)
        List<BenefitService.Unit> units = units(c.lines());
        BenefitService.Plan plan = benefits.plan(memberId, units, req.couponIssueId(), req.shippingCouponIssueId(), req.pointUse() == null ? 0 : req.pointUse(),
                ship.baseFee());
        long finalAmount = c.itemsTotal() - plan.couponDiscount() - plan.pointUse() + ship.total() - plan.shippingDiscount();
        if (req.expectedAmount() == null || req.expectedAmount() != finalAmount) {
            // 화면을 연 사이 가격·배송비가 바뀌었어요. 고객이 본 금액과 다른 금액으로 결제창을 띄우면 안 돼요
            throw new BusinessRuleException("그 사이 결제 금액이 바뀌었어요 (" + won(req.expectedAmount()) + " → " + won(finalAmount) + "). 새로고침해서 확인해 주세요");
        }

        long orderId = place(new Placement(memberId, "CUSTOMER_TYPE.MEMBER", req.requestKey(), c.lines(), c.itemsTotal(), addr, ship, plan,
                finalAmount, terms, ipMasked, ipHash, by));
        String orderNo = jdbc.sql("SELECT order_no FROM orders WHERE order_id = ?").param(orderId).query(String.class).single();

        // 4-1) 쿠폰 사용 예정 + 적립금 사용 원장·배분
        benefits.record(orderId, memberId, plan, by);

        // 5) 대체한 이전 주문에 새 주문 번호를 남겨요
        for (long o : replaced) {
            jdbc.sql("UPDATE orders SET replaced_by_order_id = ?, updated_by = ? WHERE order_id = ?").params(orderId, by, o).update();
        }

        // 6) 재고 예약: 물건 1개 = 예약 1건, 결제 만료까지. 마지막 1개를 두 사람이 동시에 주문하면 T15가 한 명만 통과시켜요
        reserve(orderId, by);
        return summary(orderNo);
    }

    /** 주문 1건을 넣는 공통 부분 (회원·비회원): 주문 → 주문자 → 배송지 → 주문 상품. 쿠폰·적립금 기록과 재고 예약은 부르는 쪽이 해요 */
    record Placement(long customerId, String customerType, String requestKey, List<CartLine> lines, long itemsTotal, AddressOption addr,
                     ShippingQuote ship, BenefitService.Plan plan, long finalAmount, Terms terms, String ipMasked, String ipHash, String by) {
    }

    long place(Placement p) {
        AddressOption addr = p.addr();
        ShippingQuote ship = p.ship();
        BenefitService.Plan plan = p.plan();
        String by = p.by();
        LocalDateTime now = jdbc.sql("SELECT NOW(3)").query(LocalDateTime.class).single();
        long businessInfoId = jdbc.sql("""
                SELECT shop_business_info_id FROM shop_business_info WHERE status = 'VERSION_STATUS.ACTIVE' AND start_at <= ?
                 ORDER BY start_at DESC LIMIT 1""").param(now).query(Long.class).single();
        
        // 1) 주문 (주문번호는 날짜 + 무작위 8자리: 순서대로 매기면 남의 주문 수를 짐작할 수 있어서)
        long orderId;
        String orderNo = null;
        for (int attempt = 0; attempt < 5 && orderNo == null; attempt++) {
            String candidate = now.format(DAY) + "-" + String.format("%08d", random.nextInt(100_000_000));
            try {
                jdbc.sql("""
                        INSERT INTO orders (order_no, order_request_key, customer_id, orderer_type, order_ip_hash, order_ip_masked,
                               purchase_terms_id, purchase_agreed_at, shop_business_info_id, shipping_fee_policy_start_at,
                               payment_expires_at, items_total_amount, coupon_discount_amount, point_used_amount, base_shipping_fee, surcharge_shipping_fee,
                               shipping_discount_amount, final_payment_amount, created_at, created_by, updated_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ? + INTERVAL %d MINUTE, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"""
                        .formatted(PAYMENT_MINUTES))
                        .params(candidate, p.requestKey(), p.customerId(), p.customerType(), p.ipHash(), p.ipMasked(), p.terms().termsId(), now, businessInfoId,
                                ship.policyStartAt(), now, p.itemsTotal(), plan.couponDiscount(), plan.pointUse(), ship.baseFee(), ship.surchargeFee(),
                                plan.shippingDiscount(), p.finalAmount(), now, by, by)
                        .update();
                orderNo = candidate;
            } catch (DuplicateKeyException e) {
                if (e.getMessage() != null && e.getMessage().contains("uk_orders_2")) throw new BusinessRuleException("이미 처리한 주문 요청이에요. 새로고침해 주세요");
            }
        }
        if (orderNo == null) throw new IllegalStateException("주문번호를 만들지 못했어요");
        orderId = jdbc.sql("SELECT order_id FROM orders WHERE order_no = ?").param(orderNo).query(Long.class).single();

        // 2) 주문자 (고객 개인정보 암호문을 그대로 복사: 주문 당시 값의 스냅샷. 비회원은 방금 넣은 개인정보)
        jdbc.sql("""
                INSERT INTO order_orderer (order_id, orderer_name_encrypted, orderer_name_masked, orderer_phone_encrypted, orderer_phone_hash,
                       orderer_phone_masked, orderer_email_encrypted, orderer_email_masked, created_by, updated_by)
                SELECT ?, name_encrypted, name_masked, phone_encrypted, phone_hash, phone_masked, email_encrypted, email_masked, ?, ?
                  FROM customer_privacy WHERE customer_id = ?""")
                .params(orderId, by, by, p.customerId()).update();

        // 3) 배송지 스냅샷 (주소록을 나중에 고쳐도 이 주문은 그대로)
        String phoneDigits = addr.recipientPhone().replaceAll("[^0-9]", "");
        jdbc.sql("""
                INSERT INTO order_shipping_address (order_id, address_version, is_current, recipient_name_encrypted, recipient_name_masked,
                       recipient_phone_encrypted, recipient_phone_hash, recipient_phone_masked, zip_code, road_address,
                       detail_address_encrypted, delivery_request_encrypted, surcharge_zone_type, change_request_type,
                       changed_by_type, changed_by_id, created_by, updated_by)
                VALUES (?, 1, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ADDRESS_CHANGE_REQUEST_TYPE.ORDER_INPUT', 'ACTOR_TYPE.CUSTOMER', ?, ?, ?)""")
                .params(orderId, crypto.encrypt(addr.recipientName()), CustomerAccountService.maskName(addr.recipientName()),
                        crypto.encrypt(addr.recipientPhone()), crypto.hash(phoneDigits), CustomerAccountService.maskPhone(phoneDigits),
                        addr.zipCode(), addr.roadAddress(), crypto.encrypt(addr.detailAddress()),
                        addr.deliveryRequest() == null ? null : crypto.encrypt(addr.deliveryRequest()),
                        "SURCHARGE_ZONE_TYPE." + ("UNAVAILABLE".equals(ship.zoneType()) ? "NONE" : ship.zoneType()), p.customerId(), by, by)
                .update();

        // 4) 주문 상품: 물건 1개 = 1줄 (부분 취소·반품을 1개 단위로 하려고). 가격·이름·사진은 스냅샷
        //    판매가 = 정가 − 할인 행사 할인 (주문 생성 시각 기준, 축소 설계 03-order). 행사 ID·이름·할인 금액도 줄마다 남겨요
        boolean member = "CUSTOMER_TYPE.MEMBER".equals(p.customerType());
        int seq = 0;
        for (CartLine l : p.lines()) {
            for (int q = 0; q < l.quantity(); q++) {
                seq++;
                int n = jdbc.sql("""
                        INSERT INTO order_item (order_id, order_item_seq, sku_id, product_id, price_start_at, product_code, sku_code, product_name,
                               color_name, size_name, image_url, list_price, promotion_id, promotion_discount_amount, promotion_name, sale_price,
                               coupon_allocated_amount, point_allocated_amount, payment_amount, cart_added_by_type, created_by, updated_by)
                        SELECT ?, ?, k.sku_id, k.product_id, pp.start_at, p.product_code, k.sku_code, p.product_name, co.color_name, sz.size_name,
                               (SELECT m.media_url FROM product_media m WHERE m.product_color_id = k.product_color_id ORDER BY m.display_order LIMIT 1),
                               pp.list_price, promo.promotion_id, COALESCE(promo.discount, 0), promo.promotion_name, pp.list_price - COALESCE(promo.discount, 0),
                               ?, ?, pp.list_price - COALESCE(promo.discount, 0) - ? - ?,
                               IF(ci.first_added_by_type = 'ACTOR_TYPE.AGENT', 'CART_SOURCE_TYPE.AGENT', 'CART_SOURCE_TYPE.CUSTOMER'), ?, ?
                          FROM sku k
                          JOIN product p ON p.product_id = k.product_id
                          JOIN product_color pc ON pc.product_color_id = k.product_color_id
                          JOIN color co ON co.color_id = pc.color_id
                          JOIN size sz ON sz.size_id = k.size_id
                          JOIN product_price pp ON pp.product_id = k.product_id AND pp.status = 'PRICE_STATUS.CONFIRMED'
                               AND pp.start_at = (SELECT MAX(x.start_at) FROM product_price x
                                                   WHERE x.product_id = k.product_id AND x.status = 'PRICE_STATUS.CONFIRMED' AND x.start_at <= ?)
                          %s
                          LEFT JOIN cart_item ci ON ci.member_id = ? AND ci.sku_id = k.sku_id
                         WHERE k.sku_code = ?""".formatted(ProductCatalogService.promoJoin("pp.list_price", member)))
                        .params(orderId, seq, plan.couponAlloc()[seq - 1], plan.pointAlloc()[seq - 1], plan.couponAlloc()[seq - 1], plan.pointAlloc()[seq - 1],
                                by, by, now, p.customerId(), l.skuCode()).update();
                if (n != 1) throw new BusinessRuleException(l.productName() + ": 지금 가격을 찾지 못했어요. 새로고침해 주세요");
                long price = jdbc.sql("SELECT sale_price FROM order_item WHERE order_id = ? AND order_item_seq = ?").params(orderId, seq).query(Long.class).single();
                if (price != l.price()) throw new BusinessRuleException("그 사이 " + l.productName() + " 가격이 바뀌었어요(할인 행사 시작·끝 등). 새로고침해 주세요");
            }
        }
        return orderId;
    }

    void reserve(long orderId, String by) {
        var items = jdbc.sql("""
                SELECT oi.order_item_seq, oi.sku_id, oi.product_name, oi.size_name FROM order_item oi WHERE oi.order_id = ? ORDER BY oi.order_item_seq""")
                .param(orderId).query((rs, i) -> new Object[] { rs.getInt(1), rs.getLong(2), rs.getString(3), rs.getString(4) }).list();
        for (Object[] it : items) {
            long skuId = (long) it[1];
            Optional<Long> location = jdbc.sql("""
                    SELECT b.stock_location_id FROM stock_balance b
                      JOIN stock_location l ON l.stock_location_id = b.stock_location_id AND l.is_sellable = 1 AND l.status = 'USE_STATUS.ACTIVE'
                     WHERE b.sku_id = ? AND b.grade_type = 'STOCK_GRADE.NORMAL'
                     ORDER BY b.on_hand_quantity - b.reserved_quantity DESC, b.stock_location_id LIMIT 1""")
                    .param(skuId).query(Long.class).optional();
            String what = it[2] + " (" + it[3] + ")";
            if (location.isEmpty()) throw new BusinessRuleException(what + ": 재고가 부족해요. 장바구니에서 수량을 확인해 주세요");
            try {
                jdbc.sql("""
                        INSERT INTO stock_reservation (order_id, order_item_seq, reservation_purpose_type, sku_id, stock_location_id,
                               expires_at, status_changed_at, created_by, updated_by)
                        SELECT ?, ?, 'RESERVATION_PURPOSE_TYPE.ORDER', ?, ?, payment_expires_at, NOW(3), ?, ? FROM orders WHERE order_id = ?""")
                        .params(orderId, it[0], skuId, location.get(), by, by, orderId).update();
            } catch (DataAccessException e) {
                if (String.valueOf(e.getMessage()).contains("[T15]")) {
                    throw new BusinessRuleException(what + ": 재고가 부족해요. 장바구니에서 수량을 확인해 주세요");
                }
                throw e;
            }
        }
    }

    /**
     * 결제 전 주문 닫기 (취소·만료). 재고 예약·주문 상품은 T1이 따라 바꿔요.
     * 결제 전 주문의 주문자·배송지 개인정보는 + 1일 뒤 파기 예정 (O-57)
     */
    void closeUnpaid(long orderId, String toStatus, String reasonType, String reason, String by, Long replacedBy) {
        session.set(DbSession.ORDER_REASON_TYPE, reasonType);
        session.set(DbSession.ORDER_REASON, reason);
        int n = jdbc.sql("UPDATE orders SET status = ?, replaced_by_order_id = ?, updated_by = ? WHERE order_id = ? AND status = 'ORDER_STATUS.PENDING'")
                .params("ORDER_STATUS." + toStatus, replacedBy, by, orderId).update();
        if (n == 1) benefits.releaseUnpaid(orderId, by);   // 쓴 적립금 환원 (쿠폰은 T1이 복원)
        jdbc.sql("UPDATE order_orderer SET destroy_scheduled_at = NOW(3) + INTERVAL 1 DAY, updated_by = ? WHERE order_id = ?")
                .params(by, orderId).update();
        // 비회원: 결제 없이 끝난 주문뿐이라 비회원 개인정보도 + 1일 뒤 파기 (GuestOrderService.purge)
        if (n == 1) {
            jdbc.sql("""
                    UPDATE guest g JOIN orders o ON o.customer_id = g.guest_id
                       SET g.destroy_scheduled_at = NOW(3) + INTERVAL 1 DAY, g.updated_by = ?
                     WHERE o.order_id = ? AND g.status = 'GUEST_STATUS.ACTIVE'""").params(by, orderId).update();
        }
    }

    /**
     * 할인 행사를 "오입력"으로 조기 종료: 그 행사 가격으로 만든 결제 대기 주문을 취소해요 (축소 설계 07-benefit 조기 종료 사유).
     * 결제창만 열고 승인 요청을 안 보낸 결제(결제 키 없음)는 포기로 닫고 취소해요. 승인 요청을 보냈거나 결과 확인 중인 결제가 있는 주문은
     * 돈이 빠졌을 수 있어 건드리지 않고 건수만 돌려줘요(관리자가 결제 확인 화면에서 처리). 반환 = {취소 건수, 못 한 건수}
     */
    public int[] closeUnpaidForPromotion(long promotionId, String reason, String by) {
        List<Long> pending = jdbc.sql("""
                SELECT DISTINCT o.order_id FROM orders o JOIN order_item oi ON oi.order_id = o.order_id
                 WHERE oi.promotion_id = ? AND o.status = 'ORDER_STATUS.PENDING' ORDER BY o.order_id FOR UPDATE""")
                .param(promotionId).query(Long.class).list();
        int done = 0;
        int skipped = 0;
        for (long orderId : pending) {
            List<Long> windows = jdbc.sql("""
                    SELECT payment_id FROM payment WHERE order_id = ? AND status = 'PAYMENT_STATUS.IN_PROGRESS' AND pg_payment_key IS NULL FOR UPDATE""")
                    .param(orderId).query(Long.class).list();
            for (long pay : windows) {
                session.set(DbSession.PAYMENT_REASON_TYPE, "ABANDONED");
                session.set(DbSession.PAYMENT_REASON, reason);
                jdbc.sql("UPDATE payment SET status = 'PAYMENT_STATUS.ABORTED', updated_by = ? WHERE payment_id = ? AND status = 'PAYMENT_STATUS.IN_PROGRESS'")
                        .params(by, pay).update();
            }
            long live = jdbc.sql("SELECT COUNT(*) FROM payment WHERE order_id = ? AND status IN ('PAYMENT_STATUS.IN_PROGRESS', 'PAYMENT_STATUS.UNKNOWN')")
                    .param(orderId).query(Long.class).single();
            if (live > 0) {
                skipped++;
                continue;
            }
            closeUnpaid(orderId, "CANCELED", "ADMIN_CANCELED", reason, by, null);
            done++;
        }
        return new int[] { done, skipped };
    }

    /** "니트 외 2건" (카드 명세서에 찍혀요, 100자까지) */
    static String orderName(List<CartLine> lines) {
        String first = lines.getFirst().productName();
        String name = lines.size() == 1 ? first : first + " 외 " + (lines.size() - 1) + "건";
        return name.length() <= 100 ? name : name.substring(0, 97) + "...";
    }

    private static String won(Long v) {
        return v == null ? "?" : String.format("%,d원", v);
    }

    /** 결제창에 넘길 요약. 주문명은 주문 상품 줄에서 다시 만들어요 */
    @Transactional(readOnly = true)
    public Created summary(String orderNo) {
        return jdbc.sql("""
                SELECT o.order_no, o.final_payment_amount, o.payment_expires_at,
                       (SELECT oi.product_name FROM order_item oi WHERE oi.order_id = o.order_id ORDER BY oi.order_item_seq LIMIT 1) AS first_name,
                       (SELECT COUNT(DISTINCT oi.sku_id) FROM order_item oi WHERE oi.order_id = o.order_id) AS kinds
                  FROM orders o WHERE o.order_no = ?""")
                .param(orderNo)
                .query((rs, i) -> {
                    String first = rs.getString("first_name");
                    int kinds = rs.getInt("kinds");
                    String name = kinds <= 1 ? first : first + " 외 " + (kinds - 1) + "건";
                    return new Created(rs.getString(1), rs.getLong(2), name.length() <= 100 ? name : name.substring(0, 97) + "...",
                            rs.getTimestamp(3).toLocalDateTime());
                })
                .single();
    }

    // ================================================================ 내 주문 보기

    public record OrderLine(String skuCode, String productCode, String productName, String colorName, String sizeName, String imageUrl,
                            long price, int quantity, long lineTotal, String status, LocalDateTime autoConfirmAt) {
    }

    public record PaymentInfo(String status, String method, String cardInfo, LocalDateTime approvedAt, String receiptUrl,
                              String failMessage) {
    }

    public record OrderDetail(String orderNo, String status, LocalDateTime orderedAt, LocalDateTime paymentExpiresAt, LocalDateTime paidAt,
                              long itemsTotal, long shippingFee, long surchargeFee, long finalAmount, List<OrderLine> lines,
                              String recipientName, String recipientPhone, String zipCode, String roadAddress, String detailAddress,
                              String deliveryRequest, PaymentInfo payment, String shipDueDate, List<Tracking> trackings,
                              boolean canConfirm, List<RefundInfo> refunds, long couponDiscount, long pointUsed, long shippingDiscount) {
    }

    /** 환불 (결제 취소·반품). 금액·상태·완료 시각만 */
    public record RefundInfo(String refundNo, long amount, String status, LocalDateTime completedAt) {
    }

    /** 택배 조회: 중간 경유지는 저장하지 않고 택배사 조회 링크로 보여 줘요. steps = 배송 상태 이력(집하 뒤, 시각 순) */
    public record Tracking(String carrierName, String trackingNo, String status, LocalDateTime pickedUpAt, LocalDateTime deliveredAt, String url,
                           LocalDateTime notReceivedReportedAt, boolean canReportNotReceived, boolean notReceivedResolved, List<TrackStep> steps) {
    }

    /** 배송 단계 하나: 상태 코드(IN_TRANSIT 등)와 택배사가 알려 준 시각 */
    public record TrackStep(String status, LocalDateTime at) {
    }

    private List<TrackStep> trackSteps(long deliveryId) {
        return jdbc.sql("""
                SELECT after_status, changed_at FROM delivery_status_history
                 WHERE delivery_id = ? AND after_status IN ('DELIVERY_STATUS.PICKED_UP', 'DELIVERY_STATUS.IN_TRANSIT', 'DELIVERY_STATUS.OUT_FOR_DELIVERY', 'DELIVERY_STATUS.DELIVERED')
                 ORDER BY changed_at, status_history_seq""").param(deliveryId)
                .query((rs, i) -> new TrackStep(rs.getString(1).substring("DELIVERY_STATUS.".length()), rs.getTimestamp(2).toLocalDateTime()))
                .list();
    }

    public record OrderListItem(String orderNo, String status, LocalDateTime orderedAt, String orderName, long finalAmount, int itemCount) {
    }

    /**
     * 화면에 보일 주문 상태: 주문 상태는 돈의 상태라 결제 뒤 전액 취소해도 "결제 완료"로 남아요(T1).
     * 물건이 모두 취소됐으면 PAID_CANCELED(결제 취소)로 보여 줘요
     */
    static final String DISPLAY_STATUS = """
            CASE WHEN o.status = 'ORDER_STATUS.PAID' AND NOT EXISTS (SELECT 1 FROM order_item x WHERE x.order_id = o.order_id
                                                                      AND x.status <> 'ORDER_ITEM_STATUS.CANCELED')
                 THEN 'ORDER_STATUS.PAID_CANCELED' ELSE o.status END""";

    /** 마이 페이지 "나의 주문 처리 현황" (최근 3개월, 주문 건수 = 그 상태의 상품이 1개라도 있는 주문 수) + 전체 결제 주문 수 */
    public record MySummary(long pending, long preparing, long shipping, long delivered, long canceled, long exchanged, long returned, long totalOrders) {
    }

    @Transactional(readOnly = true)
    public MySummary mySummary(long memberId) {
        var m = jdbc.sql("""
                SELECT COUNT(DISTINCT CASE WHEN o.status = 'ORDER_STATUS.PENDING' THEN o.order_id END) AS pending,
                       COUNT(DISTINCT CASE WHEN oi.status IN ('ORDER_ITEM_STATUS.PAID', 'ORDER_ITEM_STATUS.PREPARING') AND o.status = 'ORDER_STATUS.PAID' THEN o.order_id END) AS preparing,
                       COUNT(DISTINCT CASE WHEN oi.status = 'ORDER_ITEM_STATUS.SHIPPED' THEN o.order_id END) AS shipping,
                       COUNT(DISTINCT CASE WHEN oi.status IN ('ORDER_ITEM_STATUS.DELIVERED', 'ORDER_ITEM_STATUS.CONFIRMED') THEN o.order_id END) AS delivered,
                       COUNT(DISTINCT CASE WHEN oi.status = 'ORDER_ITEM_STATUS.CANCELED' AND o.paid_at IS NOT NULL THEN o.order_id END) AS canceled,
                       COUNT(DISTINCT CASE WHEN oi.status = 'ORDER_ITEM_STATUS.EXCHANGED' THEN o.order_id END) AS exchanged,
                       COUNT(DISTINCT CASE WHEN oi.status = 'ORDER_ITEM_STATUS.RETURNED' THEN o.order_id END) AS returned
                  FROM orders o JOIN order_item oi ON oi.order_id = o.order_id
                 WHERE o.customer_id IN (SELECT ? UNION ALL SELECT g.guest_id FROM guest g WHERE g.claimed_member_id = ?)
                   AND o.created_at >= NOW(3) - INTERVAL 3 MONTH""").params(memberId, memberId).query().singleRow();
        long total = jdbc.sql("""
                SELECT COUNT(*) FROM orders o WHERE o.customer_id IN (SELECT ? UNION ALL SELECT g.guest_id FROM guest g WHERE g.claimed_member_id = ?)
                   AND o.paid_at IS NOT NULL""").params(memberId, memberId).query(Long.class).single();
        java.util.function.Function<String, Long> n = k -> m.get(k) == null ? 0 : ((Number) m.get(k)).longValue();
        return new MySummary(n.apply("pending"), n.apply("preparing"), n.apply("shipping"), n.apply("delivered"), n.apply("canceled"),
                n.apply("exchanged"), n.apply("returned"), total);
    }

    /** 내 주문 목록: 결제 완료 + 결제 대기만 (결제하지 않고 끝난 시도는 숨겨요) */
    @Transactional(readOnly = true)
    public List<OrderListItem> myOrders(long memberId) {
        return jdbc.sql("""
                SELECT o.order_no, %s AS status, o.created_at, o.final_payment_amount,
                       (SELECT oi.product_name FROM order_item oi WHERE oi.order_id = o.order_id ORDER BY oi.order_item_seq LIMIT 1) AS first_name,
                       (SELECT COUNT(DISTINCT oi.sku_id) FROM order_item oi WHERE oi.order_id = o.order_id) AS kinds,
                       (SELECT COUNT(*) FROM order_item oi WHERE oi.order_id = o.order_id) AS cnt
                  FROM orders o
                 WHERE o.customer_id IN (SELECT ? UNION ALL SELECT g.guest_id FROM guest g WHERE g.claimed_member_id = ?)   -- 가져간 비회원 주문 포함
                   AND o.status IN ('ORDER_STATUS.PAID', 'ORDER_STATUS.PENDING')
                 ORDER BY o.created_at DESC LIMIT 50""".formatted(DISPLAY_STATUS))
                .params(memberId, memberId)
                .query((rs, i) -> {
                    int kinds = rs.getInt("kinds");
                    String first = rs.getString("first_name");
                    return new OrderListItem(rs.getString(1), rs.getString(2).substring("ORDER_STATUS.".length()),
                            rs.getTimestamp(3).toLocalDateTime(), kinds <= 1 ? first : first + " 외 " + (kinds - 1) + "건",
                            rs.getLong(4), rs.getInt("cnt"));
                })
                .list();
    }

    /** 주문 상세. 남의 주문이면 "없음"과 똑같이 답해요 (주문번호가 있는지 알려 주지 않으려고) */
    @Transactional(readOnly = true)
    public OrderDetail detail(long memberId, String orderNo) {
        Map<String, Object> o = jdbc.sql("""
                SELECT o.order_id, o.order_no, %s AS status, o.created_at, o.payment_expires_at, o.paid_at, o.items_total_amount, o.coupon_discount_amount, o.point_used_amount,
                       o.base_shipping_fee, o.surcharge_shipping_fee, o.shipping_discount_amount, o.final_payment_amount,
                       a.recipient_name_encrypted, a.recipient_phone_encrypted, a.zip_code, a.road_address, a.detail_address_encrypted,
                       a.delivery_request_encrypted
                  FROM orders o JOIN order_shipping_address a ON a.order_id = o.order_id AND a.is_current = 1
                 WHERE o.order_no = ? AND %s""".formatted(DISPLAY_STATUS, GuestOrderService.OWNED_BY))
                .params(orderNo, memberId).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "주문을 찾을 수 없어요"));
        long orderId = ((Number) o.get("order_id")).longValue();

        List<OrderLine> lines = jdbc.sql("""
                SELECT oi.sku_code, oi.product_code, oi.product_name, oi.color_name, oi.size_name, MIN(oi.image_url), oi.sale_price,
                       COUNT(*) AS qty, SUM(oi.sale_price) AS total, MIN(oi.status) AS status,
                       MIN(IF(oi.status IN ('ORDER_ITEM_STATUS.DELIVERED', 'ORDER_ITEM_STATUS.EXCHANGED'), oi.auto_confirm_at, NULL)) AS confirm_at
                  FROM order_item oi WHERE oi.order_id = ?
                 GROUP BY oi.sku_code, oi.product_code, oi.product_name, oi.color_name, oi.size_name, oi.sale_price
                 ORDER BY MIN(oi.order_item_seq)""")
                .param(orderId)
                .query((rs, i) -> new OrderLine(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getLong(7), rs.getInt(8), rs.getLong(9), rs.getString(10).substring("ORDER_ITEM_STATUS.".length()),
                        rs.getTimestamp(11) == null ? null : rs.getTimestamp(11).toLocalDateTime()))
                .list();

        PaymentInfo pay = jdbc.sql("""
                SELECT p.status, p.method_type, d.card_issuer_code, d.card_no_masked, d.easy_pay_provider_type, p.approved_at, p.receipt_url,
                       p.fail_guide_type
                  FROM payment p LEFT JOIN payment_method_detail d ON d.payment_id = p.payment_id
                 WHERE p.order_id = ? ORDER BY p.payment_id DESC LIMIT 1""")
                .param(orderId)
                .query((rs, i) -> {
                    String card = rs.getString(3) == null ? null
                            : jdbc.sql("SELECT COALESCE(customer_code_name, admin_code_name) FROM common_code WHERE code_id = ?").param(rs.getString(3)).query(String.class).optional().orElse("카드")
                              + (rs.getString(4) == null ? "" : " " + rs.getString(4));
                    return new PaymentInfo(rs.getString(1).substring("PAYMENT_STATUS.".length()),
                            rs.getString(2).endsWith("EASY_PAY") ? "토스페이" : "카드", card,
                            rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toLocalDateTime(), rs.getString(7),
                            PaymentMessages.guide(rs.getString(8)));
                })
                .optional().orElse(null);

        // 출고 예정은 아직 출고 전인 상품만 (취소·출고된 상품은 빼요)
        String due = jdbc.sql("SELECT DATE_FORMAT(MIN(ship_due_date), '%Y-%m-%d') FROM order_item WHERE order_id = ? AND status IN ('ORDER_ITEM_STATUS.PAID', 'ORDER_ITEM_STATUS.PREPARING')").param(orderId)
                .query(String.class).optional().orElse(null);
        // 집하된 배송만 (송장이 있어도 집하 전이면 택배사 조회가 안 돼요)
        List<Tracking> trackings = jdbc.sql("""
                SELECT COALESCE(c.customer_code_name, c.admin_code_name), d.tracking_no, d.status, d.picked_up_at, d.delivered_at,
                       d.not_received_reported_at, (%s) AS can_report, (d.not_received_reported_at IS NULL AND %s) AS resolved, d.delivery_id
                  FROM delivery d LEFT JOIN common_code c ON c.code_id = d.carrier_code
                 WHERE d.order_id = ? AND d.picked_up_at IS NOT NULL ORDER BY d.delivery_id""".formatted(CAN_REPORT_NOT_RECEIVED, REPORTED_ONCE))
                .param(orderId)
                .query((rs, i) -> new Tracking(rs.getString(1), rs.getString(2), rs.getString(3).substring("DELIVERY_STATUS.".length()),
                        rs.getTimestamp(4).toLocalDateTime(), rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toLocalDateTime(),
                        trackingUrl == null || trackingUrl.isBlank() ? null : trackingUrl.replace("{trackingNo}", rs.getString(2).replace("-", "")),
                        rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toLocalDateTime(), rs.getBoolean(7), rs.getBoolean(8),
                        trackSteps(rs.getLong(9))))
                .list();
        List<RefundInfo> refunds = jdbc.sql("""
                SELECT refund_no, refund_total_amount, status, completed_at FROM refund WHERE order_id = ? ORDER BY refund_id""")
                .param(orderId)
                .query((rs, i) -> new RefundInfo(rs.getString(1), rs.getLong(2), rs.getString(3).substring("REFUND_STATUS.".length()),
                        rs.getTimestamp(4) == null ? null : rs.getTimestamp(4).toLocalDateTime()))
                .list();
        byte[] req = (byte[]) o.get("delivery_request_encrypted");
        return new OrderDetail((String) o.get("order_no"), ((String) o.get("status")).substring("ORDER_STATUS.".length()),
                (LocalDateTime) o.get("created_at"), (LocalDateTime) o.get("payment_expires_at"), (LocalDateTime) o.get("paid_at"),
                ((Number) o.get("items_total_amount")).longValue(), ((Number) o.get("base_shipping_fee")).longValue(),
                ((Number) o.get("surcharge_shipping_fee")).longValue(), ((Number) o.get("final_payment_amount")).longValue(), lines,
                crypto.decrypt((byte[]) o.get("recipient_name_encrypted")), crypto.decrypt((byte[]) o.get("recipient_phone_encrypted")),
                (String) o.get("zip_code"), (String) o.get("road_address"), crypto.decrypt((byte[]) o.get("detail_address_encrypted")),
                req == null ? null : crypto.decrypt(req), pay, due, trackings, confirmableSeqs(orderId).size() > 0, refunds,
                ((Number) o.get("coupon_discount_amount")).longValue(), ((Number) o.get("point_used_amount")).longValue(),
                ((Number) o.get("shipping_discount_amount")).longValue());
    }

    // ================================================================ 구매 확정 (O-49, O-140)

    /**
     * 확정을 미루는 경우 (oi = order_item):
     * ① 진행 중 클레임(거절 포함 — 이의 제기 중일 수 있어요) ② 이 물건이 담긴 배송에 미수령 신고 ③ 처리 필요 "배송 문제" 메모
     */
    static final String CONFIRM_BLOCKED = """
            (EXISTS (SELECT 1 FROM claim_item ci WHERE ci.order_id = oi.order_id AND ci.order_item_seq = oi.order_item_seq
                      AND ci.status NOT IN ('CLAIM_ITEM_STATUS.REFUNDED', 'CLAIM_ITEM_STATUS.EXCHANGED', 'CLAIM_ITEM_STATUS.WITHDRAWN',
                                            'CLAIM_ITEM_STATUS.SENT_BACK'))
             OR EXISTS (SELECT 1 FROM shipment_item si JOIN delivery d ON d.shipment_id = si.shipment_id
                         WHERE si.order_id = oi.order_id AND si.order_item_seq = oi.order_item_seq
                           AND si.status <> 'SHIPMENT_ITEM_STATUS.CANCELED' AND d.not_received_reported_at IS NOT NULL)
             OR EXISTS (SELECT 1 FROM order_admin_memo m WHERE m.order_id = oi.order_id
                         AND m.memo_type = 'MEMO_TYPE.DELIVERY_ISSUE' AND m.status = 'MEMO_STATUS.NEEDED'))""";

    /** 지금 확정할 수 있는 물건 순번 (배송 완료·교환 완료 + 미루는 경우 아님) */
    List<Integer> confirmableSeqs(long orderId) {
        return jdbc.sql("""
                SELECT oi.order_item_seq FROM order_item oi
                 WHERE oi.order_id = ? AND oi.status IN ('ORDER_ITEM_STATUS.DELIVERED', 'ORDER_ITEM_STATUS.EXCHANGED') AND NOT %s ORDER BY oi.order_item_seq"""
                .formatted(CONFIRM_BLOCKED)).param(orderId).query(Integer.class).list();
    }

    /** 고객 직접 구매 확정: 이 주문에서 배송 완료된 물건 전부. 남의 주문이면 "없음"과 같게 답해요 */
    @Transactional
    public int confirm(long memberId, String orderNo) {
        Long orderId = jdbc.sql("SELECT o.order_id FROM orders o WHERE o.order_no = ? AND " + GuestOrderService.OWNED_BY + " FOR UPDATE").params(orderNo, memberId)
                .query(Long.class).optional()
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "주문을 찾을 수 없어요"));
        List<Integer> seqs = confirmableSeqs(orderId);
        if (seqs.isEmpty()) {
            long delivered = jdbc.sql("SELECT COUNT(*) FROM order_item WHERE order_id = ? AND status IN ('ORDER_ITEM_STATUS.DELIVERED', 'ORDER_ITEM_STATUS.EXCHANGED')")
                    .param(orderId).query(Long.class).single();
            if (delivered > 0) throw new BusinessRuleException("교환·반품이나 배송 문의를 처리하는 중이라 지금은 구매 확정할 수 없어요");
            long confirmed = jdbc.sql("SELECT COUNT(*) FROM order_item WHERE order_id = ? AND status = 'ORDER_ITEM_STATUS.CONFIRMED'")
                    .param(orderId).query(Long.class).single();
            throw new BusinessRuleException(confirmed > 0 ? "이미 구매 확정된 주문이에요" : "배송 완료된 상품이 없어요");
        }
        return confirmItems(orderId, seqs, "CUSTOMER_CONFIRM", "고객이 직접 구매 확정", "CUSTOMER:" + memberId);
    }

    /** 자동 구매 확정 1건(주문 단위, 정기 작업이 트랜잭션 안에서 불러요): 예정 일시가 지난 물건만. 돌려준 값 = 확정한 물건 수 */
    public int autoConfirm(long orderId, String by) {
        jdbc.sql("SELECT order_id FROM orders WHERE order_id = ? FOR UPDATE").param(orderId).query(Long.class).single();
        List<Integer> seqs = jdbc.sql("""
                SELECT oi.order_item_seq FROM order_item oi
                 WHERE oi.order_id = ? AND oi.status IN ('ORDER_ITEM_STATUS.DELIVERED', 'ORDER_ITEM_STATUS.EXCHANGED') AND oi.auto_confirm_at <= NOW(3) AND NOT %s
                 ORDER BY oi.order_item_seq""".formatted(CONFIRM_BLOCKED)).param(orderId).query(Integer.class).list();
        if (seqs.isEmpty()) return 0;
        return confirmItems(orderId, seqs, "AUTO_CONFIRM", "배송 완료 7일 경과 자동 확정", by);
    }

    private int confirmItems(long orderId, List<Integer> seqs, String reasonType, String reason, String by) {
        session.set(DbSession.ITEM_REASON_TYPE, reasonType);
        session.set(DbSession.ITEM_REASON, reason);
        String in = String.join(",", seqs.stream().map(String::valueOf).toList());
        // T3: 이력 + 구매 적립 확정(적립 예정이 있으면)
        return jdbc.sql("UPDATE order_item SET status = 'ORDER_ITEM_STATUS.CONFIRMED', updated_by = ? WHERE order_id = ? AND status IN ('ORDER_ITEM_STATUS.DELIVERED', 'ORDER_ITEM_STATUS.EXCHANGED') AND order_item_seq IN (" + in + ")")
                .params(by, orderId).update();
    }

    // ================================================================ 못 받았어요 (미수령 신고, DL-52)

    /**
     * 신고할 수 있는 배송(d = delivery): 집하 뒤 ~ 배송 완료, 아직 신고 안 함, 구매 확정 안 된 물건이 남아 있음.
     * 분실·반송·취소된 배송은 이미 처리 중이라 빼요
     */
    /** 이 배송에 고객 미수령 신고를 한 적이 있음 (신고 때 시스템 계정이 쓰는 "배송 문제" 메모로 판단, 처리 뒤에도 남아요) */
    static final String REPORTED_ONCE = """
            EXISTS (SELECT 1 FROM order_admin_memo m JOIN admin a ON a.admin_id = m.written_by_admin_id AND a.system_job_code = 'SYSTEM'
                     WHERE m.order_id = d.order_id AND m.target_delivery_id = d.delivery_id AND m.memo_type = 'MEMO_TYPE.DELIVERY_ISSUE')""";

    /** 배송마다 한 번만 신고할 수 있어요. 처리된 뒤 다시 문제가 있으면 고객센터로 (자동 확정을 계속 멈추지 못하게) */
    static final String CAN_REPORT_NOT_RECEIVED = """
            d.picked_up_at IS NOT NULL AND d.not_received_reported_at IS NULL AND NOT""" + " " + REPORTED_ONCE + """

            AND d.status IN ('DELIVERY_STATUS.PICKED_UP', 'DELIVERY_STATUS.IN_TRANSIT', 'DELIVERY_STATUS.OUT_FOR_DELIVERY', 'DELIVERY_STATUS.DELIVERED')
            AND EXISTS (SELECT 1 FROM shipment_item si JOIN order_item oi ON oi.order_id = si.order_id AND oi.order_item_seq = si.order_item_seq
                         WHERE si.shipment_id = d.shipment_id AND si.status <> 'SHIPMENT_ITEM_STATUS.CANCELED'
                           AND oi.status IN ('ORDER_ITEM_STATUS.SHIPPED', 'ORDER_ITEM_STATUS.DELIVERED'))""";

    /**
     * 고객 "못 받았어요": 신고 일시를 남기고 처리 필요 "배송 문제" 메모를 자동으로 만들어요(작성자 = 시스템 계정).
     * 신고가 풀릴 때까지 자동 구매 확정을 멈춰요(O-140). 처리는 관리자가 해요
     */
    @Transactional
    public void reportNotReceived(long memberId, String orderNo, String detail) {
        String text = detail == null ? "" : detail.strip();
        if (text.length() > 500) throw new BusinessRuleException("내용은 500자까지 쓸 수 있어요");
        Long orderId = jdbc.sql("SELECT o.order_id FROM orders o WHERE o.order_no = ? AND " + GuestOrderService.OWNED_BY + " FOR UPDATE").params(orderNo, memberId)
                .query(Long.class).optional()
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "주문을 찾을 수 없어요"));
        Map<String, Object> d = jdbc.sql("""
                SELECT d.delivery_id, d.delivery_no, d.tracking_no FROM delivery d
                 WHERE d.order_id = ? AND %s ORDER BY d.delivery_id DESC LIMIT 1 FOR UPDATE""".formatted(CAN_REPORT_NOT_RECEIVED))
                .param(orderId).query().listOfRows().stream().findFirst().orElse(null);
        if (d == null) {
            long reported = jdbc.sql("SELECT COUNT(*) FROM delivery WHERE order_id = ? AND not_received_reported_at IS NOT NULL")
                    .param(orderId).query(Long.class).single();
            long resolved = jdbc.sql("SELECT COUNT(*) FROM delivery d WHERE d.order_id = ? AND d.not_received_reported_at IS NULL AND " + REPORTED_ONCE)
                    .param(orderId).query(Long.class).single();
            throw new BusinessRuleException(reported > 0 ? "이미 신고했어요. 고객센터에서 확인하고 연락드릴게요"
                    : resolved > 0 ? "이미 신고하신 배송이에요. 다시 문제가 있으면 고객센터로 문의해 주세요"
                    : "택배사가 가져간 뒤부터, 구매 확정 전까지 신고할 수 있어요");
        }
        String by = "CUSTOMER:" + memberId;
        jdbc.sql("UPDATE delivery SET not_received_reported_at = NOW(3), updated_by = ? WHERE delivery_id = ?")
                .params(by, d.get("delivery_id")).update();
        long systemAdmin = jdbc.sql("SELECT admin_id FROM admin WHERE system_job_code = 'SYSTEM'").query(Long.class).single();
        String content = "고객 미수령 신고 (" + d.get("delivery_no") + ", 송장 " + d.get("tracking_no") + ")" + (text.isEmpty() ? "" : ": " + text);
        jdbc.sql("""
                INSERT INTO order_admin_memo (order_id, memo_seq, target_delivery_id, memo_type, memo_content, written_by_admin_id, status,
                                              destroy_scheduled_at, created_by, updated_by)
                SELECT ?, IFNULL(MAX(memo_seq), 0) + 1, ?, 'MEMO_TYPE.DELIVERY_ISSUE', ?, ?, 'MEMO_STATUS.NEEDED', NOW(3) + INTERVAL 3 YEAR, ?, ?
                  FROM order_admin_memo WHERE order_id = ?""")
                .params(orderId, d.get("delivery_id"), content, systemAdmin, by, by, orderId).update();
    }

    /** 고객이 결제를 그만둠: 진행 중 결제가 없을 때만 바로 취소 (재고 예약이 풀려요) */
    @Transactional
    public void abandon(long memberId, String orderNo) {
        Long orderId = jdbc.sql("SELECT order_id FROM orders WHERE order_no = ? AND customer_id = ? AND status = 'ORDER_STATUS.PENDING' FOR UPDATE")
                .params(orderNo, memberId).query(Long.class).optional()
                .orElseThrow(() -> new BusinessRuleException("결제 대기 중인 주문이 아니에요"));
        long live = jdbc.sql("SELECT COUNT(*) FROM payment WHERE order_id = ? AND status IN ('PAYMENT_STATUS.IN_PROGRESS', 'PAYMENT_STATUS.UNKNOWN')")
                .param(orderId).query(Long.class).single();
        if (live > 0) throw new BusinessRuleException("결제를 확인하는 중이라 지금은 취소할 수 없어요. 잠시 뒤에 다시 해 주세요");
        closeUnpaid(orderId, "CANCELED", "CUSTOMER_ABANDONED", "고객이 결제 전 취소", "CUSTOMER:" + memberId, null);
    }
}
