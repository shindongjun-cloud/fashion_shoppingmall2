package com.fashionshop.order;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 고객 클레임: 출고 전 취소, 반품·교환 신청·철회 (마이페이지 주문 상세).
 *
 * 반품·교환 흐름 (관리자 쪽은 {@link AdminReturnService}):
 *   신청(클레임 + 회수 + 클레임 상품 "회수 대기", 교환이면 교환 SKU 재고 예약) → 관리자 회수 접수(송장) → 수거 → 도착(반품 입고·검수 대기 재고)
 *   → 검수(등급) → 판정(승인·거절) → 반품 승인 = 환불(부분 취소) / 교환 승인 = 교환 출고(기존 배송 화면) → 교환품 배송 완료 = 교환 완료
 * 고객은 수거 전까지만 철회할 수 있어요(T21, RF-17).
 *
 * 지금 안 되는 것: 쿠폰·적립금 주문(되돌리기 미구현), 고객 직접 발송, 수거지 바꾸기(주문 배송지로 수거해요)
 */
@Service
public class ClaimService {

    public static final int MAX_PHOTOS = 5;

    private final JdbcClient jdbc;
    private final DbSession session;
    private final CryptoService crypto;
    private final ReturnRefundCalculator calculator;
    private final RefundExecutor refunds;
    private final AdminPaymentCancelService cancels;
    private final OrderNotifier notifier;
    private final TransactionTemplate tx;
    private final Path photoDir;

    public ClaimService(JdbcClient jdbc, DbSession session, CryptoService crypto, ReturnRefundCalculator calculator, RefundExecutor refunds,
                        AdminPaymentCancelService cancels, OrderNotifier notifier, PlatformTransactionManager txm,
                        @Value("${shop.claim.photo-dir:data/claim-photos}") String photoDir) {
        this.jdbc = jdbc;
        this.session = session;
        this.crypto = crypto;
        this.calculator = calculator;
        this.refunds = refunds;
        this.cancels = cancels;
        this.notifier = notifier;
        this.tx = new TransactionTemplate(txm);
        this.photoDir = Path.of(photoDir).toAbsolutePath();
    }

    // ================================================================ 신청 화면

    public record SkuOption(long skuId, String colorName, String sizeName, boolean sameColor, int available) {
    }

    /**
     * 주문 상품 1개. cancelable = 출고 전 바로 취소 가능, returnable = 반품·교환 신청 가능. blocked = 안 되는 이유.
     * freeExchangeUsed = 사이즈 무료 교환을 이미 씀(두 번째 고객 사유 교환은 안 돼요)
     */
    public record ClaimableItem(int seq, String productName, String colorName, String sizeName, String imageUrl, long paymentAmount, String status,
                                boolean cancelable, boolean returnable, String blocked, LocalDateTime deliveredAt, LocalDateTime customerDeadline,
                                LocalDateTime sellerDeadline, boolean freeExchangeUsed, List<SkuOption> exchangeOptions) {
    }

    public record Reason(String code, String name, boolean sellerFault, boolean photoRequired, boolean exchangeAllowed) {
    }

    public record Pickup(String name, String phone, String zipCode, String address, String detailAddress) {
    }

    public record ClaimForm(String orderNo, List<ClaimableItem> items, List<Reason> reasons, Pickup pickup, long returnFee, long baseShippingFee,
                            long freeShippingThreshold, String blockedOrder) {
    }

    @Transactional(readOnly = true)
    public ClaimForm form(long memberId, String orderNo) {
        long orderId = ownOrder(memberId, orderNo, false);
        LocalDateTime now = jdbc.sql("SELECT NOW(3)").query(LocalDateTime.class).single();   // DB 시계 기준
        Map<String, Object> o = jdbc.sql("""
                SELECT o.coupon_discount_amount, o.point_used_amount, p.return_one_way_fee, p.base_shipping_fee, p.free_shipping_threshold_amount,
                       a.recipient_name_encrypted, a.recipient_phone_encrypted, a.zip_code, a.road_address, a.detail_address_encrypted
                  FROM orders o JOIN shipping_fee_policy p ON p.start_at = o.shipping_fee_policy_start_at
                  JOIN order_shipping_address a ON a.order_id = o.order_id AND a.is_current = 1
                 WHERE o.order_id = ?""").param(orderId).query().singleRow();
        String blockedOrder = null;   // 쿠폰·적립금 주문도 돼요: 물건마다 나눈 몫만큼 덜 돌려주고, 환불 완료 때 적립금 환원·쿠폰 복원
        List<ClaimableItem> items = new ArrayList<>();
        for (var r : jdbc.sql("""
                SELECT oi.order_item_seq, oi.product_name, oi.color_name, oi.size_name, oi.image_url, oi.payment_amount, oi.status, oi.delivered_at,
                       oi.is_returnable, oi.return_limit_reason, oi.product_id, oi.sku_id,
                       EXISTS (SELECT 1 FROM claim_item ci WHERE ci.order_id = oi.order_id AND ci.order_item_seq = oi.order_item_seq AND %s) AS active,
                       EXISTS (SELECT 1 FROM claim_item ci WHERE ci.order_id = oi.order_id AND ci.order_item_seq = oi.order_item_seq
                                AND ci.is_free_exchange = 1 AND ci.status <> 'CLAIM_ITEM_STATUS.WITHDRAWN') AS free_used
                  FROM order_item oi WHERE oi.order_id = ? ORDER BY oi.order_item_seq""".formatted(ACTIVE_CLAIM_ITEM))
                .param(orderId).query().listOfRows()) {
            String st = (String) r.get("status");
            boolean active = truthy(r.get("active"));
            LocalDateTime delivered = (LocalDateTime) r.get("delivered_at");
            boolean cancelable = blockedOrder == null && !active && st.equals("ORDER_ITEM_STATUS.PAID");
            String blocked = null;
            LocalDateTime customerDeadline = null, sellerDeadline = null;
            boolean returnState = st.equals("ORDER_ITEM_STATUS.DELIVERED") || st.equals("ORDER_ITEM_STATUS.EXCHANGED");
            if (returnState && delivered != null) {
                customerDeadline = endOfDay(delivered.toLocalDate().plusDays(7));
                sellerDeadline = endOfDay(delivered.toLocalDate().plusMonths(3));
            }
            if (blockedOrder != null) blocked = blockedOrder;
            else if (active) blocked = "진행 중인 취소·교환·반품이 있어요";
            else if (st.equals("ORDER_ITEM_STATUS.PREPARING")) blocked = "상품을 준비하고 있어요. 취소는 고객센터로 문의해 주세요";
            else if (st.equals("ORDER_ITEM_STATUS.SHIPPED")) blocked = "배송 중이에요. 받으신 뒤 반품을 신청해 주세요";
            else if (st.equals("ORDER_ITEM_STATUS.CONFIRMED")) blocked = "구매 확정된 상품이에요. 문제가 있으면 고객센터로 문의해 주세요";
            else if (!truthy(r.get("is_returnable")) && returnState) blocked = (String) r.get("return_limit_reason");
            else if (returnState && sellerDeadline != null && now.isAfter(sellerDeadline)) blocked = "신청 기한이 지났어요";
            boolean returnable = blocked == null && returnState;
            List<SkuOption> options = returnable ? exchangeOptions(((Number) r.get("product_id")).longValue(), ((Number) r.get("sku_id")).longValue()) : List.of();
            items.add(new ClaimableItem(((Number) r.get("order_item_seq")).intValue(), (String) r.get("product_name"), (String) r.get("color_name"),
                    (String) r.get("size_name"), (String) r.get("image_url"), num(r, "payment_amount"), AdminOrderService.code(st), cancelable,
                    returnable, cancelable ? null : blocked, delivered, customerDeadline, sellerDeadline, truthy(r.get("free_used")), options));
        }
        List<Reason> reasons = jdbc.sql("""
                SELECT claim_reason_code, claim_reason_name, fault_type, is_photo_required FROM claim_reason
                 WHERE applicable_action_type = 'CLAIM_ACTION_TYPE.RETURN_EXCHANGE' AND is_customer_selectable = 1 AND status = 'USE_STATUS.ACTIVE'
                 ORDER BY display_order""")
                .query((rs, i) -> {
                    boolean seller = !"FAULT_TYPE.CUSTOMER".equals(rs.getString(3));
                    return new Reason(rs.getString(1), rs.getString(2), seller, rs.getBoolean(4), seller || "SIZE_MISFIT".equals(rs.getString(1)));
                }).list();
        Pickup pickup = new Pickup(crypto.decrypt((byte[]) o.get("recipient_name_encrypted")), crypto.decrypt((byte[]) o.get("recipient_phone_encrypted")),
                (String) o.get("zip_code"), (String) o.get("road_address"), crypto.decrypt((byte[]) o.get("detail_address_encrypted")));
        return new ClaimForm(orderNo, items, reasons, pickup, num(o, "return_one_way_fee"), num(o, "base_shipping_fee"),
                num(o, "free_shipping_threshold_amount"), blockedOrder);
    }

    /** 같은 상품의 다른 옵션 (재고 있는 것만 고를 수 있어요). 사이즈 교환은 같은 색상만 */
    private List<SkuOption> exchangeOptions(long productId, long currentSkuId) {
        long colorId = jdbc.sql("SELECT product_color_id FROM sku WHERE sku_id = ?").param(currentSkuId).query(Long.class).single();
        return jdbc.sql("""
                SELECT k.sku_id, c.color_name, z.size_name, k.product_color_id = ? AS same_color,
                       IFNULL((SELECT SUM(b.on_hand_quantity - b.reserved_quantity) FROM stock_balance b JOIN stock_location l ON l.stock_location_id = b.stock_location_id
                                WHERE b.sku_id = k.sku_id AND b.grade_type = 'STOCK_GRADE.NORMAL' AND l.is_sellable = 1), 0) AS available
                  FROM sku k JOIN product_color pc ON pc.product_color_id = k.product_color_id JOIN color c ON c.color_id = pc.color_id
                  JOIN size z ON z.size_id = k.size_id
                 WHERE k.product_id = ? AND k.status = 'SALE_STATUS.ON_SALE'
                 ORDER BY pc.display_order, z.display_order""")
                .params(colorId, productId)
                .query((rs, i) -> new SkuOption(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getBoolean(4), Math.max(0, rs.getInt(5))))
                .list();
    }

    // ================================================================ 예상 환불 금액

    /** type: RETURN / EXCHANGE, items: 주문 상품 순번(+ 교환 SKU) */
    public record ClaimRequest(String type, List<RequestItem> items, String reasonCode, String detail, LocalDate factKnownDate, String pickupPlace) {
    }

    public record RequestItem(int seq, Long exchangeSkuId) {
    }

    public record QuoteLine(String type, String label, long amount) {
    }

    public record Quote(long productTotal, long deductionTotal, long shippingRefund, long total, List<QuoteLine> lines, String note) {
    }

    @Transactional(readOnly = true)
    public Quote quote(long memberId, String orderNo, ClaimRequest req) {
        long orderId = ownOrder(memberId, orderNo, false);
        Checked c = check(orderId, req);
        return toQuote(c);
    }

    private Quote toQuote(Checked c) {
        if (c.exchange()) {
            return new Quote(0, 0, 0, 0, List.of(), c.sellerFault() ? "판매자 사유 교환이라 배송비를 받지 않아요"
                    : "사이즈 교환은 상품마다 1번 무료예요");
        }
        ReturnRefundCalculator.Calc calc = c.calc();
        List<QuoteLine> lines = calc.lines().stream().filter(l -> !l.type().equals("PRODUCT"))
                .map(l -> new QuoteLine(l.type(), l.label(), l.amount())).toList();
        return new Quote(calc.productTotal(), calc.deductionTotal(), calc.shippingRefund(), calc.total(), lines,
                c.sellerFault() ? "판매자 사유는 검수에서 확인되면 배송비를 받지 않아요" : "검수 뒤 사유가 바뀌면 금액이 달라질 수 있어요");
    }

    private record Checked(long orderId, boolean exchange, long reasonId, String reasonCode, boolean sellerFault, boolean photoRequired,
                           List<Map<String, Object>> items, Map<Integer, Long> exchangeSkus, ReturnRefundCalculator.Calc calc,
                           LocalDate factKnown, String place) {
    }

    /** 신청 내용 검사 (예상 금액·신청이 같이 써요) */
    private Checked check(long orderId, ClaimRequest req) {
        if (req == null || req.items() == null || req.items().isEmpty()) throw new BusinessRuleException("교환·반품할 상품을 골라 주세요");
        boolean exchange = switch (req.type() == null ? "" : req.type()) {
            case "RETURN" -> false;
            case "EXCHANGE" -> true;
            default -> throw new BusinessRuleException("교환인지 반품인지 골라 주세요");
        };
        Map<String, Object> reason = jdbc.sql("""
                SELECT claim_reason_id, claim_reason_code, fault_type, is_photo_required FROM claim_reason
                 WHERE claim_reason_code = ? AND applicable_action_type = 'CLAIM_ACTION_TYPE.RETURN_EXCHANGE' AND is_customer_selectable = 1
                   AND status = 'USE_STATUS.ACTIVE'""").param(req.reasonCode() == null ? "" : req.reasonCode()).query().listOfRows().stream()
                .findFirst().orElseThrow(() -> new BusinessRuleException("사유를 골라 주세요"));
        boolean seller = !"FAULT_TYPE.CUSTOMER".equals(reason.get("fault_type"));
        String code = (String) reason.get("claim_reason_code");
        if (exchange && !seller && !"SIZE_MISFIT".equals(code)) {
            throw new BusinessRuleException("교환은 사이즈가 맞지 않을 때(1번 무료)와 상품 문제일 때만 돼요. 다른 사유는 반품 뒤 다시 주문해 주세요");
        }
        LocalDate today = jdbc.sql("SELECT CURDATE()").query(LocalDate.class).single();   // DB 시계 기준 (다른 기한 계산과 같게)
        LocalDate fact = null;
        if (seller) {
            fact = req.factKnownDate() == null ? today : req.factKnownDate();
            if (fact.isAfter(today)) throw new BusinessRuleException("문제를 안 날짜가 오늘보다 뒤예요");
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<Integer, Long> exchangeSkus = new LinkedHashMap<>();
        List<Integer> seen = new ArrayList<>();
        for (RequestItem it : req.items()) {
            if (seen.contains(it.seq())) throw new BusinessRuleException("같은 상품을 두 번 골랐어요");
            seen.add(it.seq());
            Map<String, Object> r = jdbc.sql("""
                    SELECT oi.order_item_seq, oi.status, oi.payment_amount, oi.delivered_at, oi.is_returnable, oi.return_limit_reason, oi.product_id,
                           oi.sku_id, oi.product_name, k.product_color_id,
                           EXISTS (SELECT 1 FROM claim_item ci WHERE ci.order_id = oi.order_id AND ci.order_item_seq = oi.order_item_seq AND %s) AS active,
                           EXISTS (SELECT 1 FROM claim_item ci WHERE ci.order_id = oi.order_id AND ci.order_item_seq = oi.order_item_seq
                                    AND ci.is_free_exchange = 1 AND ci.status <> 'CLAIM_ITEM_STATUS.WITHDRAWN') AS free_used
                      FROM order_item oi JOIN sku k ON k.sku_id = oi.sku_id
                     WHERE oi.order_id = ? AND oi.order_item_seq = ?""".formatted(ACTIVE_CLAIM_ITEM))
                    .params(orderId, it.seq()).query().listOfRows().stream().findFirst()
                    .orElseThrow(() -> new BusinessRuleException("이 주문에 없는 상품이에요"));
            String name = (String) r.get("product_name");
            String st = (String) r.get("status");
            if (truthy(r.get("active"))) throw new BusinessRuleException(name + ": 이미 진행 중인 취소·교환·반품이 있어요");
            if (!st.equals("ORDER_ITEM_STATUS.DELIVERED") && !st.equals("ORDER_ITEM_STATUS.EXCHANGED")) {
                throw new BusinessRuleException(name + ": 배송 완료 뒤, 구매 확정 전까지 신청할 수 있어요");
            }
            if (!truthy(r.get("is_returnable"))) throw new BusinessRuleException(name + ": " + r.get("return_limit_reason"));
            LocalDate delivered = ((LocalDateTime) r.get("delivered_at")).toLocalDate();
            LocalDate deadline = seller ? min(delivered.plusMonths(3), fact.plusDays(30)) : delivered.plusDays(7);
            if (seller && fact.isBefore(delivered)) throw new BusinessRuleException("문제를 안 날짜는 받은 날(" + delivered + ") 이후여야 해요");
            if (today.isAfter(deadline)) {
                throw new BusinessRuleException(name + ": 신청 기한(" + deadline + ")이 지났어요" + (seller ? "" : ". 상품에 문제가 있으면 불량·오배송 사유로 신청해 주세요"));
            }
            r.put("deadline", deadline);
            if (exchange) {
                if (it.exchangeSkuId() == null) throw new BusinessRuleException(name + ": 교환받을 옵션을 골라 주세요");
                if (!seller && truthy(r.get("free_used"))) {
                    throw new BusinessRuleException(name + ": 사이즈 무료 교환은 상품마다 1번이에요. 반품 뒤 다시 주문해 주세요");
                }
                Map<String, Object> k = jdbc.sql("SELECT product_id, product_color_id, status FROM sku WHERE sku_id = ?").param(it.exchangeSkuId())
                        .query().listOfRows().stream().findFirst().orElseThrow(() -> new BusinessRuleException("교환 옵션을 찾을 수 없어요"));
                if (num(k, "product_id") != num(r, "product_id")) throw new BusinessRuleException("같은 상품의 다른 옵션으로만 교환할 수 있어요");
                if (!"SALE_STATUS.ON_SALE".equals(k.get("status"))) throw new BusinessRuleException("판매 중인 옵션으로만 교환할 수 있어요");
                if (!seller && num(k, "product_color_id") != num(r, "product_color_id")) {
                    throw new BusinessRuleException("사이즈 교환은 같은 색상의 다른 사이즈로만 돼요. 색상을 바꾸려면 반품 뒤 다시 주문해 주세요");
                }
                if (!seller && it.exchangeSkuId() == num(r, "sku_id")) throw new BusinessRuleException("지금과 다른 사이즈를 골라 주세요");
                exchangeSkus.put(it.seq(), it.exchangeSkuId());
            }
            rows.add(r);
        }
        String place = req.pickupPlace() == null || req.pickupPlace().isBlank() ? "DOOR" : req.pickupPlace();
        if (!List.of("DOOR", "SECURITY", "HAND_OVER").contains(place)) throw new BusinessRuleException("수거 장소가 올바르지 않아요");
        ReturnRefundCalculator.Calc calc = null;
        if (!exchange) {
            List<ReturnRefundCalculator.Item> items = rows.stream()
                    .map(r -> new ReturnRefundCalculator.Item(((Number) r.get("order_item_seq")).intValue(), num(r, "payment_amount"), !seller, null)).toList();
            calc = calculator.calc(orderId, items, null, activeReturnSeqs(orderId));
        }
        return new Checked(orderId, exchange, num(reason, "claim_reason_id"), code, seller, truthy(reason.get("is_photo_required")), rows,
                exchangeSkus, calc, fact, place);
    }

    /** 진행 중인 다른 반품에 걸린 주문 상품 (남는 물건 계산에서 빼요) */
    List<Integer> activeReturnSeqs(long orderId) {
        return jdbc.sql("""
                SELECT ci.order_item_seq FROM claim_item ci WHERE ci.order_id = ? AND ci.item_action_type = 'CLAIM_ITEM_ACTION_TYPE.RETURN' AND %s"""
                .formatted(ACTIVE_CLAIM_ITEM)).param(orderId).query(Integer.class).list();
    }

    // ================================================================ 신청

    public record Requested(String claimNo, String returnShipmentNo, long quotedRefund) {
    }

    /** 반품·교환 신청. photos = 증빙 사진(판매자 사유면 1장 이상) */
    public Requested request(long memberId, String orderNo, ClaimRequest req, List<byte[]> photos, List<String> photoNames) {
        List<byte[]> pics = photos == null ? List.of() : photos;
        if (pics.size() > MAX_PHOTOS) throw new BusinessRuleException("사진은 " + MAX_PHOTOS + "장까지 올릴 수 있어요");
        String detail = req == null || req.detail() == null ? "" : req.detail().strip();
        if (detail.length() > 2000) throw new BusinessRuleException("내용은 2000자까지 쓸 수 있어요");
        // 사진은 거래 전에 파일로 저장 (실패하면 지워요)
        List<String> files = new ArrayList<>();
        try {
            for (byte[] b : pics) files.add(savePhoto(b));
            Requested r;
            try {
                r = tx.execute(st -> {
                    long orderId = ownOrder(memberId, orderNo, true);
                    Checked c = check(orderId, req);
                    if (c.photoRequired() && files.isEmpty()) throw new BusinessRuleException("상품 문제는 사진을 1장 이상 올려 주세요");
                    if (c.sellerFault() && detail.isEmpty()) throw new BusinessRuleException("어떤 문제가 있는지 적어 주세요");
                    return create(memberId, c, detail, files, photoNames);
                });
            } catch (DataAccessException e) {
                throw new BusinessRuleException(AdminOrderService.dbMessage(e, "신청을 저장하지 못했어요"));
            }
            notifier.dispatchPending("CUSTOMER:" + memberId);
            return r;
        } catch (RuntimeException e) {
            for (String f : files) deleteQuietly(photoDir.resolve(f));
            throw e;
        }
    }

    /** 신청 경로: 비회원 본인(조회 세션) = 주문 조회 화면, 회원(가져간 비회원 주문 포함) = 마이페이지 */
    private String channel(long orderId, long memberId) {
        return jdbc.sql("""
                SELECT IF(orderer_type = 'CUSTOMER_TYPE.GUEST' AND customer_id = ?, 'CLAIM_CHANNEL_TYPE.GUEST_LOOKUP', 'CLAIM_CHANNEL_TYPE.MYPAGE')
                  FROM orders WHERE order_id = ?""")
                .params(memberId, orderId).query(String.class).single();
    }

    private Requested create(long memberId, Checked c, String detail, List<String> files, List<String> names) {
        String by = "CUSTOMER:" + memberId;
        long orderId = c.orderId();
        long quoted = c.exchange() ? 0 : c.calc().total();
        String claimNo = refunds.insertNumbered("C", no -> jdbc.sql("""
                INSERT INTO claim (claim_no, order_id, claim_type, requester_type, requester_id, channel_type, request_detail, quoted_refund_amount,
                                   requested_at, created_by, updated_by)
                VALUES (?, ?, 'CLAIM_TYPE.RETURN_EXCHANGE', 'CLAIM_REQUESTER_TYPE.ORDERER', ?, ?, ?, ?, NOW(3), ?, ?)""")
                .params(no, orderId, memberId, channel(orderId, memberId), detail.isEmpty() ? null : detail, quoted, by, by).update());
        long claimId = jdbc.sql("SELECT claim_id FROM claim WHERE claim_no = ?").param(claimNo).query(Long.class).single();

        // 회수 상자 1개 (주문 배송지로 수거). 원래 배송 = 첫 물건이 실려 간 배송
        int firstSeq = ((Number) c.items().get(0).get("order_item_seq")).intValue();
        Long originalDelivery = jdbc.sql("""
                SELECT d.delivery_id FROM shipment_item si JOIN delivery d ON d.shipment_id = si.shipment_id
                 WHERE si.order_id = ? AND si.order_item_seq = ? AND d.status = 'DELIVERY_STATUS.DELIVERED' ORDER BY d.delivery_id DESC LIMIT 1""")
                .params(orderId, firstSeq).query(Long.class).optional().orElse(null);
        Map<String, Object> a = jdbc.sql("""
                SELECT recipient_name_encrypted, recipient_phone_encrypted, zip_code, road_address, detail_address_encrypted
                  FROM order_shipping_address WHERE order_id = ? AND is_current = 1""").param(orderId).query().singleRow();
        String rsNo = refunds.insertNumbered("RT", no -> jdbc.sql("""
                INSERT INTO return_shipment (return_shipment_no, order_id, original_delivery_id, return_type, pickup_request_type, pickup_place_type,
                                             pickup_zip_code, pickup_name_encrypted, pickup_address_encrypted, pickup_detail_address_encrypted,
                                             pickup_phone_encrypted, pickup_requested_date, created_by, updated_by)
                VALUES (?, ?, ?, ?, 'PICKUP_REQUEST_TYPE.ADMIN_MANUAL', ?, ?, ?, ?, ?, ?, CURDATE() + INTERVAL 1 DAY, ?, ?)""")
                .params(no, orderId, originalDelivery, c.exchange() ? "RETURN_SHIPMENT_TYPE.EXCHANGE_PICKUP"
                                : "WRONG_DELIVERY".equals(c.reasonCode()) ? "RETURN_SHIPMENT_TYPE.MISDELIVERY_PICKUP" : "RETURN_SHIPMENT_TYPE.RETURN_PICKUP",
                        "PICKUP_PLACE_TYPE." + c.place(), a.get("zip_code"), a.get("recipient_name_encrypted"), crypto.encrypt((String) a.get("road_address")),
                        a.get("detail_address_encrypted"), a.get("recipient_phone_encrypted"), by, by).update());
        long rsId = jdbc.sql("SELECT return_shipment_id FROM return_shipment WHERE return_shipment_no = ?").param(rsNo).query(Long.class).single();

        // 클레임 상품: 물건마다. 예상 금액은 차감을 앞 물건부터 나눠 빼요(합 = 클레임 예상 금액)
        long deductLeft = c.exchange() ? 0 : c.calc().deductionTotal();
        for (var r : c.items()) {
            int seq = ((Number) r.get("order_item_seq")).intValue();
            long amount = num(r, "payment_amount");
            long quotedItem = 0;
            if (!c.exchange()) {
                long cut = Math.min(deductLeft, amount);
                deductLeft -= cut;
                quotedItem = amount - cut;
            }
            Long reservationId = null;
            Long exchangeSku = c.exchangeSkus().get(seq);
            if (exchangeSku != null) reservationId = reserveExchange(orderId, seq, exchangeSku, by);
            LocalDate deadline = (LocalDate) r.get("deadline");
            jdbc.sql("""
                    INSERT INTO claim_item (claim_id, claim_item_seq, order_id, order_item_seq, item_action_type, request_reason_id, exchange_sku_id,
                                            exchange_reservation_id, is_free_exchange, return_shipment_id, fact_known_date, request_deadline_at,
                                            quoted_item_refund_amount, refundable_amount, created_by, updated_by)
                    VALUES (?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(claimId, orderId, seq, c.exchange() ? "CLAIM_ITEM_ACTION_TYPE.EXCHANGE" : "CLAIM_ITEM_ACTION_TYPE.RETURN", c.reasonId(),
                            exchangeSku, reservationId, c.exchange() && !c.sellerFault() ? 1 : 0, rsId, c.factKnown(), endOfDay(deadline),
                            Math.min(quotedItem, amount), amount, by, by)
                    .update();
        }
        session.set(DbSession.CLAIM_REASON, "고객 신청: 회수 대기");
        jdbc.sql("UPDATE claim_item SET status = 'CLAIM_ITEM_STATUS.PICKUP_WAIT', updated_by = ? WHERE claim_id = ?").params(by, claimId).update();
        // 증빙 사진
        for (int i = 0; i < files.size(); i++) {
            String name = names != null && i < names.size() ? cut(names.get(i), 255) : null;
            jdbc.sql("""
                    INSERT INTO claim_attachment (claim_id, attachment_seq, attachment_type, file_url, original_file_name, uploaded_by_type,
                                                  created_by, updated_by)
                    VALUES (?, ?, 'ATTACHMENT_TYPE.CUSTOMER_EVIDENCE', ?, ?, 'ACTOR_TYPE.CUSTOMER', ?, ?)""")
                    .params(claimId, i + 1, "claim-photo:" + files.get(i), name, by, by).update();
        }
        notifier.claim(orderId, claimId, "CLAIM_RECEIVED", by);
        return new Requested(claimNo, rsNo, quoted);
    }

    /** 교환 SKU 재고 예약 (목적 "교환", 판매 위치 중 재고 있는 곳). 재고가 없으면 T15가 막아요 */
    private long reserveExchange(long orderId, int seq, long skuId, String by) {
        Long location = jdbc.sql("""
                SELECT b.stock_location_id FROM stock_balance b JOIN stock_location l ON l.stock_location_id = b.stock_location_id
                 WHERE b.sku_id = ? AND b.grade_type = 'STOCK_GRADE.NORMAL' AND l.is_sellable = 1 AND b.on_hand_quantity - b.reserved_quantity >= 1
                 ORDER BY b.on_hand_quantity - b.reserved_quantity DESC LIMIT 1""").param(skuId).query(Long.class).optional()
                .orElseThrow(() -> new BusinessRuleException("교환할 옵션의 재고가 없어요. 다른 옵션을 고르거나 반품으로 신청해 주세요"));
        jdbc.sql("""
                INSERT INTO stock_reservation (order_id, order_item_seq, reservation_purpose_type, sku_id, stock_location_id, created_by, updated_by)
                VALUES (?, ?, 'RESERVATION_PURPOSE_TYPE.EXCHANGE', ?, ?, ?, ?)""").params(orderId, seq, skuId, location, by, by).update();
        return jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
    }

    // ================================================================ 철회

    /** 고객 철회: 수거 전까지만(T21). 교환 재고 예약을 풀고 회수 접수를 취소해요 */
    @Transactional
    public void withdraw(long memberId, String claimNo) {
        Map<String, Object> c = jdbc.sql("""
                SELECT c.claim_id, c.order_id, c.status, c.claim_type FROM claim c JOIN orders o ON o.order_id = c.order_id
                 WHERE c.claim_no = ? AND """ + " " + GuestOrderService.OWNED_BY + " FOR UPDATE").params(claimNo, memberId).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "신청을 찾을 수 없어요"));
        if (!"CLAIM_TYPE.RETURN_EXCHANGE".equals(c.get("claim_type"))) throw new BusinessRuleException("교환·반품 신청만 철회할 수 있어요");
        long claimId = num(c, "claim_id");
        String by = "CUSTOMER:" + memberId;
        withdrawItems(claimId, by, "고객 철회(수거 전)", true);
    }

    /**
     * 클레임 상품 철회 (고객·관리자). 회수 대기·미도착·접수·고객 확인 대기만. 교환 예약 해제, 회수 접수 취소, 다 끝나면 클레임 철회.
     * customer = true면 수거 뒤에는 막혀요(T21도 막아요)
     */
    void withdrawItems(long claimId, String by, String reason, boolean customer) {
        List<Map<String, Object>> items = jdbc.sql("""
                SELECT ci.claim_item_seq, ci.status, ci.exchange_reservation_id, ci.return_shipment_id, rs.picked_up_at
                  FROM claim_item ci LEFT JOIN return_shipment rs ON rs.return_shipment_id = ci.return_shipment_id
                 WHERE ci.claim_id = ? FOR UPDATE""").param(claimId).query().listOfRows();
        List<String> open = List.of("CLAIM_ITEM_STATUS.RECEIVED", "CLAIM_ITEM_STATUS.CUSTOMER_CONFIRM_WAIT", "CLAIM_ITEM_STATUS.PICKUP_WAIT",
                "CLAIM_ITEM_STATUS.NOT_ARRIVED");
        List<Map<String, Object>> target = items.stream().filter(i -> open.contains(i.get("status"))).toList();
        if (target.isEmpty()) throw new BusinessRuleException("이미 처리가 진행돼서 철회할 수 없어요");
        if (customer && target.stream().anyMatch(i -> i.get("picked_up_at") != null)) {
            throw new BusinessRuleException("택배사가 이미 상품을 가져갔어요. 철회는 고객센터로 문의해 주세요");
        }
        for (var i : target) {
            session.set(DbSession.CLAIM_REASON, reason);
            jdbc.sql("UPDATE claim_item SET status = 'CLAIM_ITEM_STATUS.WITHDRAWN', updated_by = ? WHERE claim_id = ? AND claim_item_seq = ?")
                    .params(by, claimId, i.get("claim_item_seq")).update();
            if (i.get("exchange_reservation_id") != null) {
                jdbc.sql("""
                        UPDATE stock_reservation SET status = 'RESERVATION_STATUS.RELEASED', release_reason_type = 'RESERVATION_RELEASE_REASON_TYPE.CLAIM_WITHDRAWN',
                               updated_by = ? WHERE stock_reservation_id = ? AND status = 'RESERVATION_STATUS.RESERVED'""")
                        .params(by, i.get("exchange_reservation_id")).update();
            }
        }
        // 이 회수 상자에 살아 있는 물건이 없으면 회수 접수 취소
        for (Object rsId : target.stream().map(i -> i.get("return_shipment_id")).filter(x -> x != null).distinct().toList()) {
            long live = jdbc.sql("SELECT COUNT(*) FROM claim_item WHERE return_shipment_id = ? AND status <> 'CLAIM_ITEM_STATUS.WITHDRAWN'")
                    .param(rsId).query(Long.class).single();
            if (live == 0) {
                jdbc.sql("""
                        UPDATE return_shipment SET status = 'RETURN_SHIPMENT_STATUS.CANCELED', updated_by = ?
                         WHERE return_shipment_id = ? AND status IN ('RETURN_SHIPMENT_STATUS.WAITING', 'RETURN_SHIPMENT_STATUS.REGISTERED', 'RETURN_SHIPMENT_STATUS.FAILED')""")
                        .params(by, rsId).update();
            }
        }
        refunds.closeClaimIfDone(claimId, by, reason);
    }

    // ================================================================ 출고 전 취소 (고객)

    public record CancelForm(List<Integer> seqs, String reason) {
    }

    /** 고객 취소 예상 금액 (취소 화면): 상품 + 배송비(전체 취소) − 쿠폰 차감(조건 미달) + 쿠폰 차감 반환 */
    @Transactional(readOnly = true)
    public Quote cancelQuote(long memberId, String orderNo, CancelForm form) {
        if (form == null || form.seqs() == null || form.seqs().isEmpty()) throw new BusinessRuleException("취소할 상품을 골라 주세요");
        long orderId = ownOrder(memberId, orderNo, false);
        var c = cancels.cancelCalc(orderId, form.seqs().stream().distinct().toList(), true);
        String note = c.deductionTotal() > 0 ? "남는 상품만으로는 쓴 쿠폰의 최소 주문 금액이 안 돼서 남는 상품의 쿠폰 할인만큼 빼고 환불해요. 쿠폰은 다시 쓸 수 있게 돌려드려요" : null;
        return new Quote(c.productTotal(), c.deductionTotal(), c.shippingRefund(), c.total(),
                c.lines().stream().map(l -> new QuoteLine(l.type(), l.label(), l.amount())).toList(), note);
    }

    /** 고객 취소: 결제 완료(출고 지시 전) 물건만 바로 취소·환불. 상품 준비 중이면 고객센터로 */
    public AdminPaymentCancelService.CancelResult cancel(long memberId, String orderNo, CancelForm form) {
        if (form == null || form.seqs() == null || form.seqs().isEmpty()) throw new BusinessRuleException("취소할 상품을 골라 주세요");
        String why = form.reason() == null || form.reason().isBlank() ? "고객 요청" : cut(form.reason().strip(), 300);
        String by = "CUSTOMER:" + memberId;
        RefundExecutor.Prepared p;
        try {
            p = tx.execute(st -> {
                long orderId = ownOrder(memberId, orderNo, true);
                cancels.lockPaidOrder(orderNo);
                for (int seq : form.seqs()) {
                    String status = jdbc.sql("SELECT status FROM order_item WHERE order_id = ? AND order_item_seq = ?").params(orderId, seq)
                            .query(String.class).optional().orElseThrow(() -> new BusinessRuleException("이 주문에 없는 상품이에요"));
                    if (status.equals("ORDER_ITEM_STATUS.PREPARING")) {
                        throw new BusinessRuleException("상품을 준비하고 있어서 바로 취소할 수 없어요. 고객센터로 문의해 주세요");
                    }
                    if (!status.equals("ORDER_ITEM_STATUS.PAID")) throw new BusinessRuleException("출고 전 상품만 취소할 수 있어요");
                }
                return cancels.cancelItems(orderId, form.seqs().stream().distinct().toList(), "CUSTOMER_CANCEL", why, "고객 취소: " + why, "CUSTOMER",
                        memberId, by, "CLAIM_REQUESTER_TYPE.ORDERER", channel(orderId, memberId), "CANCEL_REASON_TYPE.CLAIM_REFUND");
            });
        } catch (DataAccessException e) {
            throw new BusinessRuleException(AdminOrderService.dbMessage(e, "취소를 저장하지 못했어요"));
        }
        return cancels.send(p, by);
    }

    // ================================================================ 주문 상세에 보일 클레임

    public record ClaimLine(int seq, String productName, String option, String action, String status, String exchangeOption, long quotedAmount) {
    }

    public record ClaimInfo(String claimNo, String claimType, String status, LocalDateTime requestedAt, String reasonName, long quotedRefund,
                            String pickupStatus, String pickupTrackingNo, boolean canWithdraw, List<ClaimLine> lines) {
    }

    /** 내 주문의 클레임 (주문 상세 화면) */
    @Transactional(readOnly = true)
    public List<ClaimInfo> myClaims(long memberId, String orderNo) {
        Long orderId = jdbc.sql("SELECT o.order_id FROM orders o WHERE o.order_no = ? AND " + GuestOrderService.OWNED_BY).params(orderNo, memberId).query(Long.class)
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주문을 찾을 수 없어요"));
        return claimsOf(orderId);
    }

    @Transactional(readOnly = true)
    public List<ClaimInfo> claimsOf(long orderId) {
        List<ClaimInfo> out = new ArrayList<>();
        for (var c : jdbc.sql("""
                SELECT c.claim_id, c.claim_no, c.claim_type, c.status, c.requested_at, c.quoted_refund_amount
                  FROM claim c WHERE c.order_id = ? ORDER BY c.claim_id DESC""").param(orderId).query().listOfRows()) {
            long claimId = num(c, "claim_id");
            List<Map<String, Object>> items = jdbc.sql("""
                    SELECT ci.claim_item_seq, oi.product_name, oi.color_name, oi.size_name, ci.item_action_type, ci.status, ci.quoted_item_refund_amount,
                           CONCAT(xc.color_name, ' / ', xz.size_name) AS exchange_option, COALESCE(cr2.claim_reason_name, cr.claim_reason_name) AS reason,
                           rs.status AS rs_status, rs.tracking_no, rs.picked_up_at
                      FROM claim_item ci JOIN order_item oi ON oi.order_id = ci.order_id AND oi.order_item_seq = ci.order_item_seq
                      JOIN claim_reason cr ON cr.claim_reason_id = ci.request_reason_id
                      LEFT JOIN claim_reason cr2 ON cr2.claim_reason_id = ci.confirmed_reason_id
                      LEFT JOIN sku xk ON xk.sku_id = ci.exchange_sku_id
                      LEFT JOIN product_color xpc ON xpc.product_color_id = xk.product_color_id LEFT JOIN color xc ON xc.color_id = xpc.color_id
                      LEFT JOIN size xz ON xz.size_id = xk.size_id
                      LEFT JOIN return_shipment rs ON rs.return_shipment_id = ci.return_shipment_id
                     WHERE ci.claim_id = ? ORDER BY ci.claim_item_seq""").param(claimId).query().listOfRows();
            if (items.isEmpty()) continue;
            var first = items.get(0);
            boolean canWithdraw = "CLAIM_TYPE.RETURN_EXCHANGE".equals(c.get("claim_type"))
                    && items.stream().anyMatch(i -> "CLAIM_ITEM_STATUS.PICKUP_WAIT".equals(i.get("status")) && i.get("picked_up_at") == null);
            out.add(new ClaimInfo((String) c.get("claim_no"), AdminOrderService.code((String) c.get("claim_type")), AdminOrderService.code((String) c.get("status")),
                    (LocalDateTime) c.get("requested_at"), (String) first.get("reason"), num(c, "quoted_refund_amount"),
                    AdminOrderService.code((String) first.get("rs_status")), (String) first.get("tracking_no"), canWithdraw,
                    items.stream().map(i -> new ClaimLine(((Number) i.get("claim_item_seq")).intValue(), (String) i.get("product_name"),
                            i.get("color_name") + " / " + i.get("size_name"), AdminOrderService.code((String) i.get("item_action_type")),
                            AdminOrderService.code((String) i.get("status")), (String) i.get("exchange_option"), num(i, "quoted_item_refund_amount"))).toList()));
        }
        return out;
    }

    // ================================================================ 사진

    /** 사진 파일 읽기 (고객 본인 또는 관리자 화면에서). file_url = "claim-photo:파일이름" */
    public byte[] readPhoto(String fileUrl) {
        if (fileUrl == null || !fileUrl.startsWith("claim-photo:")) throw new BusinessRuleException("사진이 없어요");
        String name = fileUrl.substring("claim-photo:".length());
        if (!name.matches("[A-Za-z0-9.-]+")) throw new BusinessRuleException("사진 이름이 올바르지 않아요");
        try {
            return Files.readAllBytes(photoDir.resolve(name));
        } catch (IOException e) {
            throw new BusinessRuleException("사진 파일을 읽지 못했어요");
        }
    }

    void deletePhoto(String file) {
        deleteQuietly(photoDir.resolve(file));
    }

    String savePhoto(byte[] photo) {
        if (photo == null || photo.length == 0) throw new BusinessRuleException("사진이 비어 있어요");
        if (photo.length > AdminShippingService.MAX_PHOTO_BYTES) throw new BusinessRuleException("사진은 10MB까지 올릴 수 있어요");
        String ext = AdminShippingService.imageExt(photo);
        byte[] rnd = new byte[12];
        new java.security.SecureRandom().nextBytes(rnd);
        String file = "c-" + HexFormat.of().formatHex(rnd) + "." + ext;
        try {
            Files.createDirectories(photoDir);
            Files.write(photoDir.resolve(file), photo);
        } catch (IOException e) {
            throw new BusinessRuleException("사진을 저장하지 못했어요");
        }
        return file;
    }

    // ================================================================ 도우미

    /** 진행 중 클레임 상품(끝 상태가 아님). ci = claim_item */
    static final String ACTIVE_CLAIM_ITEM = """
            ci.status NOT IN ('CLAIM_ITEM_STATUS.REFUNDED', 'CLAIM_ITEM_STATUS.EXCHANGED', 'CLAIM_ITEM_STATUS.WITHDRAWN', 'CLAIM_ITEM_STATUS.SENT_BACK')""";

    /** 내 주문 ID. 남의 주문이면 "없음"과 같게 답해요 */
    private long ownOrder(long memberId, String orderNo, boolean lock) {
        return jdbc.sql("SELECT o.order_id FROM orders o WHERE o.order_no = ? AND " + GuestOrderService.OWNED_BY + " AND o.status = 'ORDER_STATUS.PAID'" + (lock ? " FOR UPDATE" : ""))
                .params(orderNo, memberId).query(Long.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주문을 찾을 수 없어요"));
    }

    static LocalDateTime endOfDay(LocalDate d) {
        return d.atTime(23, 59, 59);
    }

    static LocalDate min(LocalDate a, LocalDate b) {
        return a.isBefore(b) ? a : b;
    }

    static long num(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v == null ? 0 : ((Number) v).longValue();
    }

    static boolean truthy(Object v) {
        return v instanceof Boolean b ? b : v instanceof Number n && n.intValue() != 0;
    }

    static String cut(String s, int max) {
        return s == null ? null : s.length() <= max ? s : s.substring(0, max);
    }

    static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException e) {
            // 지우지 못한 사진은 다음 정리 때
        }
    }
}
