package com.fashionshop.order;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.cart.CartService;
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
    private final SecureRandom random = new SecureRandom();

    public OrderService(JdbcClient jdbc, CartService cart, CryptoService crypto, DbSession session) {
        this.jdbc = jdbc;
        this.cart = cart;
        this.crypto = crypto;
        this.session = session;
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
                           String pgCustomerKey) {
    }

    @Transactional
    public Checkout checkout(long memberId) {
        var view = cart.view(memberId);
        List<CartLine> chosen = view.lines().stream().filter(CartLine::selected).toList();
        List<String> problems = new ArrayList<>();
        if (chosen.isEmpty()) problems.add("주문할 상품을 장바구니에서 골라 주세요");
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
        return new Checkout(chosen, itemsTotal, count, addresses, purchaseTerms(), problems, who[0], who[1], who[2], who[3]);
    }

    private Terms purchaseTerms() {
        return jdbc.sql("""
                SELECT terms_id, terms_title, terms_content FROM terms
                 WHERE terms_type = 'TERMS_TYPE.PURCHASE' AND status = 'TERMS_STATUS.FINAL' AND start_at <= NOW(3)
                 ORDER BY start_at DESC LIMIT 1""")
                .query((rs, i) -> new Terms(rs.getLong(1), rs.getString(2), rs.getString(3))).single();
    }

    // ================================================================ 주문 만들기

    public record CreateRequest(String requestKey, Integer addressSeq, Long purchaseTermsId, boolean purchaseAgreed, Long expectedAmount) {
    }

    /** 주문을 만든 결과: 결제창에 넘길 값 */
    public record Created(String orderNo, long amount, String orderName, LocalDateTime paymentExpiresAt) {
    }

    @Transactional
    public Created create(long memberId, CreateRequest req, String ipMasked, String ipHash) {
        if (req.requestKey() == null || !req.requestKey().matches("[A-Za-z0-9-]{16,64}")) throw new BusinessRuleException("주문 요청 키가 올바르지 않아요. 새로고침해 주세요");
        // 회원 행을 잠가요: 두 탭에서 동시에 주문해도 차례로 처리돼요
        String status = jdbc.sql("SELECT status FROM member WHERE member_id = ? FOR UPDATE").param(memberId).query(String.class).single();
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
        AddressOption addr = c.addresses().stream().filter(a -> req.addressSeq() != null && a.addressSeq() == req.addressSeq()).findFirst()
                .orElseThrow(() -> new BusinessRuleException("배송지를 골라 주세요"));
        if (!addr.shipping().available()) throw new BusinessRuleException("이 주소는 배송할 수 없는 지역이에요");

        ShippingQuote ship = addr.shipping();
        long finalAmount = c.itemsTotal() + ship.total();
        if (req.expectedAmount() == null || req.expectedAmount() != finalAmount) {
            // 화면을 연 사이 가격·배송비가 바뀌었어요. 고객이 본 금액과 다른 금액으로 결제창을 띄우면 안 돼요
            throw new BusinessRuleException("그 사이 결제 금액이 바뀌었어요 (" + won(req.expectedAmount()) + " → " + won(finalAmount) + "). 새로고침해서 확인해 주세요");
        }

        LocalDateTime now = jdbc.sql("SELECT NOW(3)").query(LocalDateTime.class).single();
        long businessInfoId = jdbc.sql("""
                SELECT shop_business_info_id FROM shop_business_info WHERE status = 'VERSION_STATUS.ACTIVE' AND start_at <= ?
                 ORDER BY start_at DESC LIMIT 1""").param(now).query(Long.class).single();
        String by = "CUSTOMER:" + memberId;
        String orderName = orderName(c.lines());

        // 1) 주문 (주문번호는 날짜 + 무작위 8자리: 순서대로 매기면 남의 주문 수를 짐작할 수 있어서)
        long orderId = 0;
        String orderNo = null;
        for (int attempt = 0; attempt < 5 && orderNo == null; attempt++) {
            String candidate = now.format(DAY) + "-" + String.format("%08d", random.nextInt(100_000_000));
            try {
                jdbc.sql("""
                        INSERT INTO orders (order_no, order_request_key, customer_id, orderer_type, order_ip_hash, order_ip_masked,
                               purchase_terms_id, purchase_agreed_at, shop_business_info_id, shipping_fee_policy_start_at,
                               payment_expires_at, items_total_amount, base_shipping_fee, surcharge_shipping_fee, final_payment_amount,
                               created_at, created_by, updated_by)
                        VALUES (?, ?, ?, 'CUSTOMER_TYPE.MEMBER', ?, ?, ?, ?, ?, ?, ? + INTERVAL %d MINUTE, ?, ?, ?, ?, ?, ?, ?)"""
                        .formatted(PAYMENT_MINUTES))
                        .params(candidate, req.requestKey(), memberId, ipHash, ipMasked, terms.termsId(), now, businessInfoId,
                                ship.policyStartAt(), now, c.itemsTotal(), ship.baseFee(), ship.surchargeFee(), finalAmount, now, by, by)
                        .update();
                orderNo = candidate;
            } catch (DuplicateKeyException e) {
                if (e.getMessage() != null && e.getMessage().contains("uk_orders_2")) throw new BusinessRuleException("이미 처리한 주문 요청이에요. 새로고침해 주세요");
            }
        }
        if (orderNo == null) throw new IllegalStateException("주문번호를 만들지 못했어요");
        orderId = jdbc.sql("SELECT order_id FROM orders WHERE order_no = ?").param(orderNo).query(Long.class).single();

        // 2) 주문자 (회원 개인정보 암호문을 그대로 복사: 주문 당시 값의 스냅샷)
        jdbc.sql("""
                INSERT INTO order_orderer (order_id, orderer_name_encrypted, orderer_name_masked, orderer_phone_encrypted, orderer_phone_hash,
                       orderer_phone_masked, orderer_email_encrypted, orderer_email_masked, created_by, updated_by)
                SELECT ?, name_encrypted, name_masked, phone_encrypted, phone_hash, phone_masked, email_encrypted, email_masked, ?, ?
                  FROM customer_privacy WHERE customer_id = ?""")
                .params(orderId, by, by, memberId).update();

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
                        "SURCHARGE_ZONE_TYPE." + ("UNAVAILABLE".equals(ship.zoneType()) ? "NONE" : ship.zoneType()), memberId, by, by)
                .update();

        // 4) 주문 상품: 물건 1개 = 1줄 (부분 취소·반품을 1개 단위로 하려고). 가격·이름·사진은 스냅샷
        int seq = 0;
        for (CartLine l : c.lines()) {
            for (int q = 0; q < l.quantity(); q++) {
                seq++;
                int n = jdbc.sql("""
                        INSERT INTO order_item (order_id, order_item_seq, sku_id, product_id, price_start_at, product_code, sku_code, product_name,
                               color_name, size_name, image_url, list_price, sale_price, payment_amount, cart_added_by_type, created_by, updated_by)
                        SELECT ?, ?, k.sku_id, k.product_id, pp.start_at, p.product_code, k.sku_code, p.product_name, co.color_name, sz.size_name,
                               (SELECT m.media_url FROM product_media m WHERE m.product_color_id = k.product_color_id ORDER BY m.display_order LIMIT 1),
                               pp.list_price, pp.list_price, pp.list_price,
                               IF(ci.first_added_by_type = 'ACTOR_TYPE.AGENT', 'CART_SOURCE_TYPE.AGENT', 'CART_SOURCE_TYPE.CUSTOMER'), ?, ?
                          FROM sku k
                          JOIN product p ON p.product_id = k.product_id
                          JOIN product_color pc ON pc.product_color_id = k.product_color_id
                          JOIN color co ON co.color_id = pc.color_id
                          JOIN size sz ON sz.size_id = k.size_id
                          JOIN product_price pp ON pp.product_id = k.product_id AND pp.status = 'PRICE_STATUS.CONFIRMED'
                               AND pp.start_at = (SELECT MAX(x.start_at) FROM product_price x
                                                   WHERE x.product_id = k.product_id AND x.status = 'PRICE_STATUS.CONFIRMED' AND x.start_at <= ?)
                          LEFT JOIN cart_item ci ON ci.member_id = ? AND ci.sku_id = k.sku_id
                         WHERE k.sku_code = ?""")
                        .params(orderId, seq, by, by, now, memberId, l.skuCode()).update();
                if (n != 1) throw new BusinessRuleException(l.productName() + ": 지금 가격을 찾지 못했어요. 새로고침해 주세요");
                long price = jdbc.sql("SELECT sale_price FROM order_item WHERE order_id = ? AND order_item_seq = ?").params(orderId, seq).query(Long.class).single();
                if (price != l.price()) throw new BusinessRuleException("그 사이 " + l.productName() + " 가격이 바뀌었어요. 새로고침해 주세요");
            }
        }

        // 5) 이전 결제 대기 주문 정리 → "새 주문으로 대체" (재고 예약이 풀려요)
        //    결제창만 열고 승인 요청을 안 보낸 결제(결제 키 없음)는 "새 시도로 대체"로 닫아요: 승인 요청을 보내야 돈이 빠지므로 안전해요.
        //    (나중에 그 창에서 결제를 끝내도 승인 단계에서 닫힌 결제라 거절돼요.) 승인 요청을 보낸 결제·확인 필요가 있는 주문은 건드리지 않아요
        List<Long> openWindows = jdbc.sql("""
                SELECT p.payment_id FROM payment p JOIN orders o ON o.order_id = p.order_id
                 WHERE o.customer_id = ? AND o.status = 'ORDER_STATUS.PENDING' AND o.order_id <> ?
                   AND p.status = 'PAYMENT_STATUS.IN_PROGRESS' AND p.pg_payment_key IS NULL FOR UPDATE""")
                .params(memberId, orderId).query(Long.class).list();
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
                .params(memberId, orderId).query(Long.class).list();
        for (long o : old) {
            closeUnpaid(o, "CANCELED", "REPLACED", "새 주문 " + orderNo + "으로 대체", by, orderId);
        }

        // 6) 재고 예약: 물건 1개 = 예약 1건, 결제 만료까지. 마지막 1개를 두 사람이 동시에 주문하면 T15가 한 명만 통과시켜요
        reserve(orderId, by);
        return summary(orderNo);
    }

    private void reserve(long orderId, String by) {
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
        jdbc.sql("UPDATE orders SET status = ?, replaced_by_order_id = ?, updated_by = ? WHERE order_id = ? AND status = 'ORDER_STATUS.PENDING'")
                .params("ORDER_STATUS." + toStatus, replacedBy, by, orderId).update();
        jdbc.sql("UPDATE order_orderer SET destroy_scheduled_at = NOW(3) + INTERVAL 1 DAY, updated_by = ? WHERE order_id = ?")
                .params(by, orderId).update();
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
                            long price, int quantity, long lineTotal, String status) {
    }

    public record PaymentInfo(String status, String method, String cardInfo, LocalDateTime approvedAt, String receiptUrl,
                              String failMessage) {
    }

    public record OrderDetail(String orderNo, String status, LocalDateTime orderedAt, LocalDateTime paymentExpiresAt, LocalDateTime paidAt,
                              long itemsTotal, long shippingFee, long surchargeFee, long finalAmount, List<OrderLine> lines,
                              String recipientName, String recipientPhone, String zipCode, String roadAddress, String detailAddress,
                              String deliveryRequest, PaymentInfo payment, String shipDueDate) {
    }

    public record OrderListItem(String orderNo, String status, LocalDateTime orderedAt, String orderName, long finalAmount, int itemCount) {
    }

    /** 내 주문 목록: 결제 완료 + 결제 대기만 (결제하지 않고 끝난 시도는 숨겨요) */
    @Transactional(readOnly = true)
    public List<OrderListItem> myOrders(long memberId) {
        return jdbc.sql("""
                SELECT o.order_no, o.status, o.created_at, o.final_payment_amount,
                       (SELECT oi.product_name FROM order_item oi WHERE oi.order_id = o.order_id ORDER BY oi.order_item_seq LIMIT 1) AS first_name,
                       (SELECT COUNT(DISTINCT oi.sku_id) FROM order_item oi WHERE oi.order_id = o.order_id) AS kinds,
                       (SELECT COUNT(*) FROM order_item oi WHERE oi.order_id = o.order_id) AS cnt
                  FROM orders o
                 WHERE o.customer_id = ? AND o.status IN ('ORDER_STATUS.PAID', 'ORDER_STATUS.PENDING')
                 ORDER BY o.created_at DESC LIMIT 50""")
                .param(memberId)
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
                SELECT o.order_id, o.order_no, o.status, o.created_at, o.payment_expires_at, o.paid_at, o.items_total_amount,
                       o.base_shipping_fee, o.surcharge_shipping_fee, o.final_payment_amount,
                       a.recipient_name_encrypted, a.recipient_phone_encrypted, a.zip_code, a.road_address, a.detail_address_encrypted,
                       a.delivery_request_encrypted
                  FROM orders o JOIN order_shipping_address a ON a.order_id = o.order_id AND a.is_current = 1
                 WHERE o.order_no = ? AND o.customer_id = ?""")
                .params(orderNo, memberId).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "주문을 찾을 수 없어요"));
        long orderId = ((Number) o.get("order_id")).longValue();

        List<OrderLine> lines = jdbc.sql("""
                SELECT oi.sku_code, oi.product_code, oi.product_name, oi.color_name, oi.size_name, MIN(oi.image_url), oi.sale_price,
                       COUNT(*) AS qty, SUM(oi.sale_price) AS total, MIN(oi.status) AS status
                  FROM order_item oi WHERE oi.order_id = ?
                 GROUP BY oi.sku_code, oi.product_code, oi.product_name, oi.color_name, oi.size_name, oi.sale_price
                 ORDER BY MIN(oi.order_item_seq)""")
                .param(orderId)
                .query((rs, i) -> new OrderLine(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getLong(7), rs.getInt(8), rs.getLong(9), rs.getString(10).substring("ORDER_ITEM_STATUS.".length())))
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

        String due = jdbc.sql("SELECT DATE_FORMAT(MIN(ship_due_date), '%Y-%m-%d') FROM order_item WHERE order_id = ?").param(orderId)
                .query(String.class).optional().orElse(null);
        byte[] req = (byte[]) o.get("delivery_request_encrypted");
        return new OrderDetail((String) o.get("order_no"), ((String) o.get("status")).substring("ORDER_STATUS.".length()),
                (LocalDateTime) o.get("created_at"), (LocalDateTime) o.get("payment_expires_at"), (LocalDateTime) o.get("paid_at"),
                ((Number) o.get("items_total_amount")).longValue(), ((Number) o.get("base_shipping_fee")).longValue(),
                ((Number) o.get("surcharge_shipping_fee")).longValue(), ((Number) o.get("final_payment_amount")).longValue(), lines,
                crypto.decrypt((byte[]) o.get("recipient_name_encrypted")), crypto.decrypt((byte[]) o.get("recipient_phone_encrypted")),
                (String) o.get("zip_code"), (String) o.get("road_address"), crypto.decrypt((byte[]) o.get("detail_address_encrypted")),
                req == null ? null : crypto.decrypt(req), pay, due);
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
