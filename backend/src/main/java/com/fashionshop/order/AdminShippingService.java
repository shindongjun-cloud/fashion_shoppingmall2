package com.fashionshop.order;

import static com.fashionshop.order.AdminOrderService.IN_DELIVERY;
import static com.fashionshop.order.AdminOrderService.SHIP_ROLES;
import static com.fashionshop.order.AdminOrderService.VIEW_ROLES;
import static com.fashionshop.order.AdminOrderService.code;
import static com.fashionshop.order.AdminOrderService.dbMessage;
import static com.fashionshop.order.AdminOrderService.distinct;
import static com.fashionshop.order.AdminOrderService.orderName;
import static com.fashionshop.order.AdminOrderService.page;
import static com.fashionshop.order.AdminOrderService.require;
import static com.fashionshop.order.AdminOrderService.requiredReason;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.order.AdminOrderService.BulkResult;
import com.fashionshop.order.AdminOrderService.Failure;
import com.fashionshop.order.AdminOrderService.Page;
import com.fashionshop.order.AdminOrderService.Search;
import com.fashionshop.order.AdminOrderService.Where;

/**
 * 관리자 주문 관리 2단계: 피킹(바코드) → 포장(상자·사진) → 송장 → 배송중 처리(집하) → 배송완료 처리.
 * 화면은 카페24 "배송 대기 관리 / 배송 중 관리"를 참고했어요.
 *
 * - 바코드 = SKU 코드. 이 상자에서 아직 안 찍은 물건과 맞을 때만 피킹으로 기록하고, 다르면 저장하지 않아요
 * - 수동 입력은 사유 필수 (IV-85). 피킹 위치 = 예약 위치 (IV-89)
 * - 포장 완료: 전부 피킹 + 상자 크기 + 사진 (IV-76, IV-86 — V21에서 T17도 검사)
 * - 재포장: 포장 완료 → 피킹 중, 사유는 주문 관리자 메모("기타"), 사진은 다시 (IV-167)
 * - 송장: 택배사 1곳(설정값), 관리자가 입력. 다시 입력하면 이전 번호를 메모로 남겨요 (DL-155)
 * - 집하: 포장 완료 + 송장 + 배송지 버전이 현재 버전일 때. 배송 "집하 완료" → T10 → 출고 완료 → T17 예약 확정·재고 차감
 * - 배송 완료: 관리자 입력(근거 ADMIN_INPUT), 사유 필수. T10이 주문 상품 배송 완료·자동 확정 +7일
 * - 관리자가 배송 상태를 바꾸면 상태 이력 사유가 필수예요 (ck_delivery_status_history_admin_reason)
 */
@Service
public class AdminShippingService {

    public static final long MAX_PHOTO_BYTES = 10L * 1024 * 1024;
    public static final Set<String> BOX_SIZES = Set.of("XS", "S", "M", "L");
    public static final Set<String> PLACES = Set.of("SELF", "DOOR", "SECURITY", "LOCKER", "PROXY");
    static final String PICKUP_REASON = "택배 집하 확인(관리자 입력)";

    private final JdbcClient jdbc;
    private final DbSession session;
    private final AdminOrderService orders;
    private final OrderNotifier notifier;
    private final AdminReturnService returns;
    private final TransactionTemplate tx;
    private final Path photoDir;
    private final String carrierCode;
    private final SecureRandom random = new SecureRandom();

    public AdminShippingService(JdbcClient jdbc, DbSession session, AdminOrderService orders, OrderNotifier notifier, AdminReturnService returns,
                                PlatformTransactionManager txm, @Value("${shop.shipping.photo-dir:data/packing-photos}") String photoDir,
                                @Value("${shop.shipping.carrier-code:CARRIER.CJ}") String carrierCode) {
        this.jdbc = jdbc;
        this.session = session;
        this.orders = orders;
        this.notifier = notifier;
        this.returns = returns;
        this.tx = new TransactionTemplate(txm);
        this.photoDir = Paths.get(photoDir).toAbsolutePath().normalize();
        this.carrierCode = carrierCode;
    }

    // ================================================================ 작업 화면 (출고 1건)

    public record PickItem(int seq, int orderItemSeq, String productName, String colorName, String sizeName, String skuCode,
                           String locationName, LocalDateTime pickedAt, String pickType, String manualReason) {
    }

    public record ShipmentWork(String shipmentNo, String status, String orderNo, String deliveryNo, String deliveryStatus,
                               String carrierName, String trackingNo, String boxSize, boolean hasPhoto, LocalDateTime packedAt,
                               boolean addressChanged, List<PickItem> items) {
    }

    @Transactional(readOnly = true)
    public ShipmentWork work(ActiveAdmin admin, String shipmentNo) {
        require(admin, VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        var head = jdbc.sql("""
                SELECT s.shipment_id, s.shipment_no, s.status, o.order_no, d.delivery_no, d.status AS d_status, c.admin_code_name AS carrier,
                       d.tracking_no, s.box_size_type, s.packing_photo_url IS NOT NULL AS has_photo, s.packed_at,
                       (d.address_version <> sa.address_version) AS address_changed
                  FROM shipment s JOIN orders o ON o.order_id = s.order_id
                  LEFT JOIN delivery d ON d.shipment_id = s.shipment_id
                  LEFT JOIN common_code c ON c.code_id = d.carrier_code
                  LEFT JOIN order_shipping_address sa ON sa.order_id = s.order_id AND sa.is_current = 1
                 WHERE s.shipment_no = ?""").param(shipmentNo).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("출고를 찾을 수 없어요"));
        List<PickItem> items = jdbc.sql("""
                SELECT si.shipment_item_seq, si.order_item_seq, oi.product_name, xc.color_name, xz.size_name, k.sku_code, l.location_name,
                       si.picked_at, si.pick_confirm_type, si.manual_pick_reason
                  FROM shipment_item si
                  JOIN shipment s ON s.shipment_id = si.shipment_id
                  JOIN order_item oi ON oi.order_id = si.order_id AND oi.order_item_seq = si.order_item_seq
                  LEFT JOIN claim_item ci ON ci.claim_id = si.claim_id AND ci.claim_item_seq = si.claim_item_seq
                  LEFT JOIN return_receipt_item rr ON rr.return_receipt_id = si.return_target_receipt_id AND rr.return_receipt_item_seq = si.return_target_receipt_item_seq
                  JOIN sku k ON k.sku_id = CASE s.shipment_type WHEN 'DELIVERY_TYPE.EXCHANGE' THEN ci.exchange_sku_id WHEN 'DELIVERY_TYPE.RETURN_BOUNCE' THEN rr.received_sku_id ELSE oi.sku_id END
                  JOIN product_color xpc ON xpc.product_color_id = k.product_color_id JOIN color xc ON xc.color_id = xpc.color_id
                  JOIN size xz ON xz.size_id = k.size_id
                  JOIN stock_location l ON l.stock_location_id = si.pick_location_id
                 WHERE si.shipment_id = ? AND si.status = 'SHIPMENT_ITEM_STATUS.WAITING'
                 ORDER BY si.shipment_item_seq""").param(((Number) head.get("shipment_id")).longValue())
                .query((rs, i) -> new PickItem(rs.getInt(1), rs.getInt(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
                        rs.getString(7), rs.getTimestamp(8) == null ? null : rs.getTimestamp(8).toLocalDateTime(), code(rs.getString(9)),
                        rs.getString(10)))
                .list();
        return new ShipmentWork((String) head.get("shipment_no"), code((String) head.get("status")), (String) head.get("order_no"),
                (String) head.get("delivery_no"), code((String) head.get("d_status")), (String) head.get("carrier"),
                (String) head.get("tracking_no"), code((String) head.get("box_size_type")), truthy(head.get("has_photo")),
                (LocalDateTime) head.get("packed_at"), truthy(head.get("address_changed")), items);
    }

    // ================================================================ 피킹

    public record PickResult(int seq, String skuCode, int picked, int total) {
    }

    /** 바코드(SKU 코드) 스캔: 이 상자에서 아직 안 찍은 같은 SKU 물건 하나를 피킹으로 */
    public PickResult scan(ActiveAdmin admin, String shipmentNo, String barcode) {
        require(admin, SHIP_ROLES, "피킹은 최고 관리자·물류센터 역할만 할 수 있어요");
        String code = barcode == null ? "" : barcode.trim();
        if (code.isEmpty()) throw new BusinessRuleException("바코드를 찍어 주세요");
        return run(() -> pick(admin, shipmentNo, code, null, null), "피킹을 저장하지 못했어요");
    }

    /** 수동 입력: 바코드가 훼손된 경우. 사유 필수 (IV-85) */
    public PickResult manualPick(ActiveAdmin admin, String shipmentNo, int shipmentItemSeq, String reason) {
        require(admin, SHIP_ROLES, "피킹은 최고 관리자·물류센터 역할만 할 수 있어요");
        String why = requiredReason(reason, "수동 입력 사유");
        return run(() -> pick(admin, shipmentNo, null, shipmentItemSeq, why), "피킹을 저장하지 못했어요");
    }

    private PickResult pick(ActiveAdmin admin, String shipmentNo, String barcode, Integer manualSeq, String manualReason) {
        String by = actor(admin);
        Map<String, Object> s = lockShipment(shipmentNo);
        long shipmentId = ((Number) s.get("shipment_id")).longValue();
        String status = (String) s.get("status");
        if (!status.equals("SHIPMENT_STATUS.INSTRUCTED") && !status.equals("SHIPMENT_STATUS.PICKING")) {
            throw new BusinessRuleException(status.equals("SHIPMENT_STATUS.PACKED")
                    ? "이미 포장 완료된 출고예요. 다시 담으려면 [재포장]을 눌러 주세요" : "피킹할 수 없는 출고 상태예요");
        }
        // 이 상자의 대기 중 물건 (기준 SKU = 주문 SKU / 교환 SKU / 반송할 입고 SKU, 예약 위치. 반송은 예약 없이 반품 받은 위치)
        record Row(int seq, long skuId, String skuCode, boolean picked, long pickLocation, Long reservedLocation) {
        }
        List<Row> rows = jdbc.sql("""
                SELECT si.shipment_item_seq, k.sku_id, k.sku_code, si.picked_at IS NOT NULL, si.pick_location_id,
                       IF(s.shipment_type = 'DELIVERY_TYPE.RETURN_BOUNCE', si.pick_location_id, r.stock_location_id)
                  FROM shipment_item si
                  JOIN shipment s ON s.shipment_id = si.shipment_id
                  JOIN order_item oi ON oi.order_id = si.order_id AND oi.order_item_seq = si.order_item_seq
                  LEFT JOIN claim_item ci ON ci.claim_id = si.claim_id AND ci.claim_item_seq = si.claim_item_seq
                  LEFT JOIN return_receipt_item rr ON rr.return_receipt_id = si.return_target_receipt_id AND rr.return_receipt_item_seq = si.return_target_receipt_item_seq
                  JOIN sku k ON k.sku_id = CASE s.shipment_type WHEN 'DELIVERY_TYPE.EXCHANGE' THEN ci.exchange_sku_id WHEN 'DELIVERY_TYPE.RETURN_BOUNCE' THEN rr.received_sku_id ELSE oi.sku_id END
                  LEFT JOIN stock_reservation r ON r.stock_reservation_id = si.stock_reservation_id
                 WHERE si.shipment_id = ? AND si.status = 'SHIPMENT_ITEM_STATUS.WAITING'
                 ORDER BY si.shipment_item_seq""").param(shipmentId)   // 출고 행을 잠갔으니 따로 잠그지 않아요(SKU 행까지 잠기지 않게)
                .query((rs, i) -> new Row(rs.getInt(1), rs.getLong(2), rs.getString(3), rs.getBoolean(4), rs.getLong(5),
                        rs.getObject(6) == null ? null : rs.getLong(6)))
                .list();
        Row target;
        if (barcode != null) {
            List<Row> same = rows.stream().filter(r -> r.skuCode().equalsIgnoreCase(barcode)).toList();
            if (same.isEmpty()) throw new BusinessRuleException("이 상자의 상품이 아니에요 (" + barcode + "). 다시 확인해 주세요");
            target = same.stream().filter(r -> !r.picked()).findFirst()
                    .orElseThrow(() -> new BusinessRuleException(barcode + "는 이미 필요한 수량만큼 찍었어요"));
        } else {
            target = rows.stream().filter(r -> r.seq() == manualSeq).findFirst()
                    .orElseThrow(() -> new BusinessRuleException("이 상자에 없는 상품 순번이에요"));
            if (target.picked()) throw new BusinessRuleException("이미 피킹한 상품이에요");
        }
        if (target.reservedLocation() == null || target.reservedLocation() != target.pickLocation()) {
            throw new BusinessRuleException("피킹 위치가 재고 예약 위치와 달라요. 재고 예약을 확인해 주세요 (IV-89)");
        }
        jdbc.sql("""
                UPDATE shipment_item SET shipped_sku_id = ?, picked_at = NOW(3), picked_by_id = ?, pick_confirm_type = ?,
                       manual_pick_reason = ?, updated_by = ?
                 WHERE shipment_id = ? AND shipment_item_seq = ?""")
                .params(target.skuId(), admin.adminId(), barcode != null ? "PICK_CONFIRM_TYPE.BARCODE" : "PICK_CONFIRM_TYPE.MANUAL",
                        manualReason, by, shipmentId, target.seq())
                .update();
        if (status.equals("SHIPMENT_STATUS.INSTRUCTED")) {
            jdbc.sql("UPDATE shipment SET status = 'SHIPMENT_STATUS.PICKING', updated_by = ? WHERE shipment_id = ?").params(by, shipmentId).update();
        }
        int picked = (int) rows.stream().filter(Row::picked).count() + 1;
        return new PickResult(target.seq(), target.skuCode(), picked, rows.size());
    }

    // ================================================================ 포장

    /** 포장 완료: 전부 피킹 + 상자 크기 + 사진. 사진은 서버 폴더에 저장하고 관리자 API로만 보여 줘요(비공개) */
    public void pack(ActiveAdmin admin, String shipmentNo, String boxSize, byte[] photo) {
        require(admin, SHIP_ROLES, "포장은 최고 관리자·물류센터 역할만 할 수 있어요");
        if (boxSize == null || !BOX_SIZES.contains(boxSize)) throw new BusinessRuleException("상자 크기를 골라 주세요");
        String ext = imageExt(photo);
        String file = shipmentNo.replaceAll("[^A-Za-z0-9-]", "") + "-" + HexFormat.of().formatHex(randomBytes(8)) + "." + ext;
        Path path = photoDir.resolve(file);
        try {
            Files.createDirectories(photoDir);
            Files.write(path, photo);
        } catch (IOException e) {
            throw new IllegalStateException("포장 사진을 저장하지 못했어요", e);
        }
        try {
            run(() -> {
                packOne(admin, shipmentNo, boxSize, "packing-photos/" + file);
                return null;
            }, "포장 완료를 저장하지 못했어요");
        } catch (RuntimeException e) {
            deleteQuietly(path);   // 저장이 안 됐으면 사진도 남기지 않아요
            throw e;
        }
    }

    private void packOne(ActiveAdmin admin, String shipmentNo, String boxSize, String photoKey) {
        String by = actor(admin);
        Map<String, Object> s = lockShipment(shipmentNo);
        long shipmentId = ((Number) s.get("shipment_id")).longValue();
        String status = (String) s.get("status");
        if (status.equals("SHIPMENT_STATUS.PACKED")) throw new BusinessRuleException("이미 포장 완료된 출고예요");
        if (status.equals("SHIPMENT_STATUS.INSTRUCTED")) throw new BusinessRuleException("먼저 상품을 피킹(바코드 스캔)해 주세요");
        if (!status.equals("SHIPMENT_STATUS.PICKING")) throw new BusinessRuleException("포장할 수 없는 출고 상태예요");
        long notPicked = jdbc.sql("""
                SELECT COUNT(*) FROM shipment_item WHERE shipment_id = ? AND status = 'SHIPMENT_ITEM_STATUS.WAITING' AND picked_at IS NULL""")
                .param(shipmentId).query(Long.class).single();
        if (notPicked > 0) throw new BusinessRuleException("피킹하지 않은 상품이 " + notPicked + "개 있어요 (IV-86)");
        jdbc.sql("""
                UPDATE shipment SET status = 'SHIPMENT_STATUS.PACKED', box_size_type = ?, packed_at = NOW(3), packing_photo_url = ?, updated_by = ?
                 WHERE shipment_id = ?""").params("BOX_SIZE_TYPE." + boxSize, photoKey, by, shipmentId).update();
    }

    /** 재포장: 포장 완료 → 피킹 중. 사유는 주문 관리자 메모, 사진은 다시 찍어요 (IV-167) */
    public void repack(ActiveAdmin admin, String shipmentNo, String reason) {
        require(admin, SHIP_ROLES, "재포장은 최고 관리자·물류센터 역할만 할 수 있어요");
        String why = requiredReason(reason, "재포장 사유");
        String oldPhoto = run(() -> {
            String by = actor(admin);
            Map<String, Object> s = lockShipment(shipmentNo);
            long shipmentId = ((Number) s.get("shipment_id")).longValue();
            if (!"SHIPMENT_STATUS.PACKED".equals(s.get("status"))) throw new BusinessRuleException("포장 완료된 출고만 재포장할 수 있어요");
            String photo = jdbc.sql("SELECT packing_photo_url FROM shipment WHERE shipment_id = ?").param(shipmentId).query(String.class).single();
            // T17이 포장 일시·사진 칸을 비워요
            jdbc.sql("UPDATE shipment SET status = 'SHIPMENT_STATUS.PICKING', box_size_type = NULL, updated_by = ? WHERE shipment_id = ?")
                    .params(by, shipmentId).update();
            long orderId = ((Number) s.get("order_id")).longValue();
            jdbc.sql("""
                    INSERT INTO order_admin_memo (order_id, memo_seq, memo_type, memo_content, written_by_admin_id, status,
                                                  destroy_scheduled_at, created_by, updated_by)
                    SELECT ?, IFNULL(MAX(memo_seq), 0) + 1, 'MEMO_TYPE.ETC', ?, ?, 'MEMO_STATUS.NA', NOW(3) + INTERVAL 3 YEAR, ?, ?
                      FROM order_admin_memo WHERE order_id = ?""")
                    .params(orderId, "재포장 " + shipmentNo + ": " + why, admin.adminId(), by, by, orderId).update();
            return photo;
        }, "재포장을 저장하지 못했어요");
        Path p = photoPath(oldPhoto);
        if (p != null) deleteQuietly(p);
    }

    /** 포장 사진 보기 (관리자만) */
    @Transactional(readOnly = true)
    public byte[] photo(ActiveAdmin admin, String shipmentNo) {
        require(admin, VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        var row = jdbc.sql("SELECT packing_photo_url, packing_photo_destroyed_at FROM shipment WHERE shipment_no = ?").param(shipmentNo)
                .query().listOfRows().stream().findFirst().orElse(null);
        if (row != null && row.get("packing_photo_destroyed_at") != null) {
            throw new BusinessRuleException("보관 기간(출고 + 4개월)이 지나 파기된 사진이에요");
        }
        Path p = photoPath(row == null ? null : (String) row.get("packing_photo_url"));
        if (p == null || !Files.exists(p)) throw new BusinessRuleException("포장 사진이 없어요");
        try {
            return Files.readAllBytes(p);
        } catch (IOException e) {
            throw new IllegalStateException("포장 사진을 읽지 못했어요", e);
        }
    }

    // ================================================================ 송장

    /** 송장번호 입력(집하 전). 다시 입력하면 덮어쓰고 이전 번호는 메모로 남겨요(DL-155). 배송지 버전도 현재 버전으로 맞춰요 */
    public void registerTracking(ActiveAdmin admin, String shipmentNo, String trackingNo) {
        require(admin, SHIP_ROLES, "송장 입력은 최고 관리자·물류센터 역할만 할 수 있어요");
        String no = trackingNo == null ? "" : trackingNo.trim().replaceAll("\\s", "");
        if (!no.matches("[0-9-]{8,30}")) throw new BusinessRuleException("송장번호는 숫자와 - 로 8~30자예요");
        try {
            run(() -> {
                String by = actor(admin);
                Map<String, Object> s = lockShipment(shipmentNo);
                long shipmentId = ((Number) s.get("shipment_id")).longValue();
                String status = (String) s.get("status");
                if (status.equals("SHIPMENT_STATUS.SHIPPED") || status.equals("SHIPMENT_STATUS.CANCELED")) {
                    throw new BusinessRuleException("집하 전 출고만 송장을 입력할 수 있어요");
                }
                var d = lockDelivery(shipmentId);
                if (!"DELIVERY_STATUS.WAITING".equals(d.get("status"))) throw new BusinessRuleException("배송 대기 상태에서만 송장을 입력할 수 있어요");
                String before = (String) d.get("tracking_no");
                long orderId = ((Number) s.get("order_id")).longValue();
                int current = currentAddressVersion(orderId);
                int version = ((Number) d.get("address_version")).intValue();
                if (no.equals(before) && version == current) return null;
                jdbc.sql("UPDATE delivery SET carrier_code = ?, tracking_no = ?, address_version = ?, tracking_registered_at = NOW(3), updated_by = ? WHERE delivery_id = ?")
                        .params(carrierCode, no, current, by, d.get("delivery_id")).update();
                if (before != null && !before.equals(no)) {
                    jdbc.sql("""
                            INSERT INTO order_admin_memo (order_id, memo_seq, target_delivery_id, memo_type, memo_content, written_by_admin_id, status,
                                                          destroy_scheduled_at, created_by, updated_by)
                            SELECT ?, IFNULL(MAX(memo_seq), 0) + 1, ?, 'MEMO_TYPE.ETC', ?, ?, 'MEMO_STATUS.NA', NOW(3) + INTERVAL 3 YEAR, ?, ?
                              FROM order_admin_memo WHERE order_id = ?""")
                            .params(orderId, d.get("delivery_id"), "송장 재발급 " + d.get("delivery_no") + ": 이전 " + before + " → " + no,
                                    admin.adminId(), by, by, orderId)
                            .update();
                }
                return null;
            }, "송장번호를 저장하지 못했어요");
        } catch (DuplicateKeyException e) {
            throw new BusinessRuleException("이미 다른 배송에 등록된 송장번호예요 (" + no + ")");
        }
    }

    // ================================================================ 배송중 처리 (집하)

    /** 체크한 출고들을 택배 집하로. 출고마다 별도 트랜잭션 */
    public BulkResult pickUp(ActiveAdmin admin, List<String> shipmentNos) {
        require(admin, SHIP_ROLES, "배송중 처리는 최고 관리자·물류센터 역할만 할 수 있어요");
        List<String> keys = distinct(shipmentNos, "출고");
        List<String> ok = new ArrayList<>();
        List<Failure> failed = new ArrayList<>();
        for (String no : keys) {
            try {
                tx.executeWithoutResult(st -> pickUpOne(admin, no));
                ok.add(no);
            } catch (BusinessRuleException e) {
                failed.add(new Failure(no, e.getMessage()));
            } catch (DataAccessException e) {
                failed.add(new Failure(no, dbMessage(e, "배송중 처리를 저장하지 못했어요")));
            }
        }
        return new BulkResult(ok, failed);
    }

    private void pickUpOne(ActiveAdmin admin, String shipmentNo) {
        String by = actor(admin);
        Map<String, Object> s = lockShipment(shipmentNo);
        long shipmentId = ((Number) s.get("shipment_id")).longValue();
        long orderId = ((Number) s.get("order_id")).longValue();
        switch ((String) s.get("status")) {
            case "SHIPMENT_STATUS.PACKED" -> { }
            case "SHIPMENT_STATUS.INSTRUCTED", "SHIPMENT_STATUS.PICKING" -> throw new BusinessRuleException("포장 완료 전이에요. 피킹·포장을 먼저 해 주세요");
            case "SHIPMENT_STATUS.SHIPPED" -> throw new BusinessRuleException("이미 배송중 처리된 출고예요");
            default -> throw new BusinessRuleException("배송중 처리할 수 없는 출고 상태예요");
        }
        var d = lockDelivery(shipmentId);
        if (d.get("tracking_no") == null) throw new BusinessRuleException("송장번호를 먼저 입력해 주세요 (DL-43)");
        if (((Number) d.get("address_version")).intValue() != currentAddressVersion(orderId)) {
            throw new BusinessRuleException("송장 입력 뒤 배송지가 바뀌었어요. 새 주소로 송장을 다시 출력하고 송장번호를 다시 입력해 주세요");
        }
        if (jdbc.sql("""
                SELECT COUNT(*) FROM order_admin_memo WHERE order_id = ? AND memo_type = 'MEMO_TYPE.SHIP_HOLD' AND status = 'MEMO_STATUS.NEEDED'""")
                .param(orderId).query(Long.class).single() > 0) {
            throw new BusinessRuleException("배송 보류 중인 주문이에요");
        }
        session.set(DbSession.DELIVERY_SOURCE_TYPE, "ADMIN_INPUT");
        session.set(DbSession.DELIVERY_REASON, PICKUP_REASON);
        // T10: 이력 + 출고 완료(출고 일시 = 집하 일시) → T17: 예약 확정 → 원장 −1 → 출고 상품·주문 상품 출고 완료
        jdbc.sql("UPDATE delivery SET status = 'DELIVERY_STATUS.PICKED_UP', updated_by = ? WHERE delivery_id = ?")
                .params(by, d.get("delivery_id")).update();
        returns.onShipped(shipmentId, (String) s.get("shipment_type"), by);   // 교환 출고면 클레임 상품 "교환 출고" + 알림
        // 포장 사진 파기 예정 = 출고일 + 4개월 (IV-80)
        jdbc.sql("UPDATE shipment SET packing_photo_delete_due_date = DATE(shipped_at) + INTERVAL 4 MONTH, updated_by = ? WHERE shipment_id = ?")
                .params(by, shipmentId).update();
    }

    // ================================================================ 배송 중 목록 · 배송완료 처리

    public record ShippingRow(String deliveryNo, String deliveryStatus, LocalDateTime pickedUpAt, LocalDateTime deliveredAt,
                              String orderNo, LocalDateTime orderedAt, String ordererName, String recipientName, String carrierName,
                              String trackingNo, String shipmentNo, String orderName, int quantity, String deliveredPlace,
                              LocalDateTime autoConfirmAt, int confirmedCount,
                              LocalDateTime notReceivedReportedAt, String issue, String issueMemo,
                              boolean hasPhoto, LocalDateTime photoDestroyedAt, java.time.LocalDate photoDeleteDueDate,
                              LocalDateTime trackingRegisteredAt, String deliveryType) {
    }

    /**
     * tab: SHIPPING(집하 완료~배송 출발), DELIVERED(배송 완료), ISSUE(점검 필요: 미수령 신고·집하 지연·배송 정체), ACCIDENT(분실·반송).
     * 기간 = 배송 시작일(집하 일시). 점검 필요 탭은 집하 전이면 송장 등록 일시
     */
    @Transactional(readOnly = true)
    public Page<ShippingRow> shippingList(ActiveAdmin admin, String tab, Search s) {
        require(admin, VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        boolean delivered = "DELIVERED".equals(tab);
        boolean issue = "ISSUE".equals(tab);
        Where k = orders.keyword(s, issue ? "COALESCE(d.picked_up_at, d.tracking_registered_at)" : "d.picked_up_at", true);
        String stalled = orders.stalled();
        String from = """
                  FROM delivery d
                  JOIN shipment s ON s.shipment_id = d.shipment_id
                  JOIN orders o ON o.order_id = d.order_id
                  JOIN order_orderer oo ON oo.order_id = o.order_id
                  JOIN order_shipping_address sa ON sa.order_id = d.order_id AND sa.address_version = d.address_version
                  LEFT JOIN common_code c ON c.code_id = d.carrier_code
                 WHERE %s"""
                .formatted(issue ? orders.deliveryIssue() : "d.status IN (" + (delivered ? "'DELIVERY_STATUS.DELIVERED'"
                        : "ACCIDENT".equals(tab) ? "'DELIVERY_STATUS.LOST', 'DELIVERY_STATUS.BOUNCED'" : IN_DELIVERY) + ")") + k.sql();
        long total = jdbc.sql("SELECT COUNT(*) " + from).params(k.params()).query(Long.class).single();
        String order = switch (s.sort() == null ? "" : s.sort()) {
            case "PICKED_UP_ASC" -> "d.picked_up_at, d.delivery_id";
            case "ORDERED_DESC" -> "o.created_at DESC, d.delivery_id DESC";
            default -> issue ? "COALESCE(d.not_received_reported_at, d.picked_up_at, d.tracking_registered_at) DESC, d.delivery_id DESC"
                    : "d.picked_up_at DESC, d.delivery_id DESC";
        };
        List<Object> params = new ArrayList<>(k.params());
        params.add(s.safeSize());
        params.add((s.safePage() - 1) * s.safeSize());
        List<ShippingRow> rows = jdbc.sql("""
                SELECT d.delivery_no, d.status, d.picked_up_at, d.delivered_at, o.order_no, o.created_at AS ordered_at, oo.orderer_name_masked,
                       sa.recipient_name_masked, c.admin_code_name AS carrier, d.tracking_no, s.shipment_no, d.delivered_place_type,
                       (SELECT oi.product_name FROM shipment_item si JOIN order_item oi ON oi.order_id = si.order_id AND oi.order_item_seq = si.order_item_seq
                         WHERE si.shipment_id = s.shipment_id ORDER BY si.shipment_item_seq LIMIT 1) AS first_name,
                       (SELECT COUNT(DISTINCT oi.sku_id) FROM shipment_item si JOIN order_item oi ON oi.order_id = si.order_id AND oi.order_item_seq = si.order_item_seq
                         WHERE si.shipment_id = s.shipment_id) AS kinds,
                       (SELECT COUNT(*) FROM shipment_item si WHERE si.shipment_id = s.shipment_id AND si.status <> 'SHIPMENT_ITEM_STATUS.CANCELED') AS qty,
                       (SELECT MIN(oi.auto_confirm_at) FROM shipment_item si JOIN order_item oi ON oi.order_id = si.order_id AND oi.order_item_seq = si.order_item_seq
                         WHERE si.shipment_id = s.shipment_id AND oi.status = 'ORDER_ITEM_STATUS.DELIVERED') AS confirm_at,
                       (SELECT COUNT(*) FROM shipment_item si JOIN order_item oi ON oi.order_id = si.order_id AND oi.order_item_seq = si.order_item_seq
                         WHERE si.shipment_id = s.shipment_id AND oi.status = 'ORDER_ITEM_STATUS.CONFIRMED') AS confirmed,
                       d.not_received_reported_at, s.packing_photo_url IS NOT NULL AS has_photo, s.packing_photo_destroyed_at, s.packing_photo_delete_due_date,
                       d.tracking_registered_at, d.delivery_type,
                       CASE WHEN %s THEN 'NOT_RECEIVED' WHEN %s THEN 'PICKUP_OVERDUE' WHEN %s THEN 'STALLED' END AS issue,
                       (SELECT m.memo_content FROM order_admin_memo m WHERE m.order_id = d.order_id AND m.target_delivery_id = d.delivery_id
                         AND m.memo_type = 'MEMO_TYPE.DELIVERY_ISSUE' AND m.status = 'MEMO_STATUS.NEEDED' ORDER BY m.memo_seq DESC LIMIT 1) AS issue_memo
                """.formatted(AdminOrderService.NOT_RECEIVED, AdminOrderService.PICKUP_OVERDUE, stalled) + from + " ORDER BY " + order + " LIMIT ? OFFSET ?")
                .params(params)
                .query((rs, i) -> new ShippingRow(rs.getString("delivery_no"), code(rs.getString("status")),
                        ts(rs.getTimestamp("picked_up_at")), ts(rs.getTimestamp("delivered_at")), rs.getString("order_no"),
                        ts(rs.getTimestamp("ordered_at")), rs.getString("orderer_name_masked"), rs.getString("recipient_name_masked"),
                        rs.getString("carrier"), rs.getString("tracking_no"), rs.getString("shipment_no"),
                        orderName(rs.getString("first_name"), rs.getInt("kinds")), rs.getInt("qty"), code(rs.getString("delivered_place_type")),
                        ts(rs.getTimestamp("confirm_at")), rs.getInt("confirmed"), ts(rs.getTimestamp("not_received_reported_at")),
                        rs.getString("issue"), rs.getString("issue_memo"), rs.getBoolean("has_photo"), ts(rs.getTimestamp("packing_photo_destroyed_at")),
                        rs.getDate("packing_photo_delete_due_date") == null ? null : rs.getDate("packing_photo_delete_due_date").toLocalDate(),
                        ts(rs.getTimestamp("tracking_registered_at")), code(rs.getString("delivery_type"))))
                .list();
        return page(rows, s, total);
    }

    /** 배송완료 처리(관리자 입력). 사유 필수, 수령 장소는 선택. 배송마다 별도 트랜잭션 */
    public BulkResult deliver(ActiveAdmin admin, List<String> deliveryNos, String place, String reason) {
        require(admin, SHIP_ROLES, "배송완료 처리는 최고 관리자·물류센터 역할만 할 수 있어요");
        String why = requiredReason(reason, "배송완료 처리 사유");
        String placeCode = place == null || place.isBlank() ? null : place.trim();
        if (placeCode != null && !PLACES.contains(placeCode)) throw new BusinessRuleException("수령 장소가 올바르지 않아요");
        List<String> keys = distinct(deliveryNos, "배송");
        List<String> ok = new ArrayList<>();
        List<Failure> failed = new ArrayList<>();
        for (String no : keys) {
            try {
                tx.executeWithoutResult(st -> deliverOne(admin, no, placeCode, why));
                ok.add(no);
            } catch (BusinessRuleException e) {
                failed.add(new Failure(no, e.getMessage()));
            } catch (DataAccessException e) {
                failed.add(new Failure(no, dbMessage(e, "배송완료 처리를 저장하지 못했어요")));
            }
        }
        if (!ok.isEmpty()) notifier.dispatchPending("ADMIN:" + admin.adminId());   // 커밋된 배송 완료 알림만 메일로
        return new BulkResult(ok, failed);
    }

    private void deliverOne(ActiveAdmin admin, String deliveryNo, String place, String reason) {
        String by = actor(admin);
        Long orderId = jdbc.sql("SELECT order_id FROM delivery WHERE delivery_no = ?").param(deliveryNo).query(Long.class).optional()
                .orElseThrow(() -> new BusinessRuleException("배송을 찾을 수 없어요"));
        jdbc.sql("SELECT order_id FROM orders WHERE order_id = ? FOR UPDATE").param(orderId).query(Long.class).single();
        var d = jdbc.sql("SELECT delivery_id, status, delivery_type FROM delivery WHERE delivery_no = ? FOR UPDATE").param(deliveryNo)
                .query().singleRow();
        String status = (String) d.get("status");
        if (status.equals("DELIVERY_STATUS.DELIVERED")) throw new BusinessRuleException("이미 배송 완료된 배송이에요");
        if (status.equals("DELIVERY_STATUS.WAITING")) throw new BusinessRuleException("아직 집하 전이에요. 배송중 처리를 먼저 해 주세요");
        if (!List.of("DELIVERY_STATUS.PICKED_UP", "DELIVERY_STATUS.IN_TRANSIT", "DELIVERY_STATUS.OUT_FOR_DELIVERY").contains(status)) {
            throw new BusinessRuleException("배송완료 처리할 수 없는 배송 상태예요");
        }
        session.set(DbSession.DELIVERY_SOURCE_TYPE, "ADMIN_INPUT");
        session.set(DbSession.DELIVERY_REASON, "배송완료 처리: " + reason);
        // T10: 이력 + 주문 상품 배송 완료·자동 확정 예정(+7일)
        jdbc.sql("""
                UPDATE delivery SET status = 'DELIVERY_STATUS.DELIVERED', delivered_at = NOW(3), delivered_evidence_type = 'DELIVERY_SOURCE_TYPE.ADMIN_INPUT',
                       delivered_place_type = ?, updated_by = ?
                 WHERE delivery_id = ?""")
                .params(place == null ? null : "DELIVERED_PLACE_TYPE." + place, by, d.get("delivery_id")).update();
        afterDelivered(d, orderId, by);
    }

    static final List<String> MOVING = List.of("DELIVERY_STATUS.PICKED_UP", "DELIVERY_STATUS.IN_TRANSIT", "DELIVERY_STATUS.OUT_FOR_DELIVERY");

    /**
     * 택배사 조회로 바뀐 상태 반영 (CarrierSync, 호출한 쪽 거래 안). 이력 근거 = 업체 조회, 시각 = 택배사가 알려 준 시각.
     * 앞으로만 가요(집하 완료 → 이동 중 → 배송 출발 → 배송 완료). 배송 완료면 관리자 처리와 같은 뒷일(알림·교환 완료 등)을 해요.
     * 돌려준 값 = 바꿨는지 (그사이 관리자가 바꿨거나 미수령 신고가 있으면 false)
     */
    boolean applyCarrierStatus(long deliveryId, String nextStatus, LocalDateTime at, String place) {
        String by = "SYSTEM:CARRIER";
        Long orderId = jdbc.sql("SELECT order_id FROM delivery WHERE delivery_id = ?").param(deliveryId).query(Long.class).single();
        jdbc.sql("SELECT order_id FROM orders WHERE order_id = ? FOR UPDATE").param(orderId).query(Long.class).single();
        var d = jdbc.sql("SELECT delivery_id, status, delivery_type, not_received_reported_at FROM delivery WHERE delivery_id = ? FOR UPDATE")
                .param(deliveryId).query().singleRow();
        String status = (String) d.get("status");
        if (!MOVING.contains(status) || d.get("not_received_reported_at") != null) return false;
        if (MOVING.indexOf(status) >= (nextStatus.equals("DELIVERY_STATUS.DELIVERED") ? MOVING.size() : MOVING.indexOf(nextStatus))) return false;
        session.set(DbSession.DELIVERY_SOURCE_TYPE, "CARRIER_QUERY");
        session.set(DbSession.DELIVERY_CHANGED_AT, at);
        session.set(DbSession.DELIVERY_REASON, "택배사 조회: " + DELIVERY_STATUS_LABEL.get(nextStatus));
        if (!nextStatus.equals("DELIVERY_STATUS.DELIVERED")) {
            jdbc.sql("UPDATE delivery SET status = ?, updated_by = ? WHERE delivery_id = ?").params(nextStatus, by, deliveryId).update();
            return true;
        }
        jdbc.sql("""
                UPDATE delivery SET status = 'DELIVERY_STATUS.DELIVERED', delivered_at = ?, delivered_evidence_type = 'DELIVERY_SOURCE_TYPE.CARRIER_QUERY',
                       delivered_place_type = ?, updated_by = ?
                 WHERE delivery_id = ?""")
                .params(at, place == null ? null : "DELIVERED_PLACE_TYPE." + place, by, deliveryId).update();
        afterDelivered(d, orderId, by);
        return true;
    }

    /** 배송 완료 뒤 할 일: 교환·반송은 클레임 쪽으로, 일반·재발송은 "자동 구매 확정 예정" 알림 */
    private void afterDelivered(Map<String, Object> d, long orderId, String by) {
        String type = (String) d.get("delivery_type");
        if (!type.equals("DELIVERY_TYPE.NORMAL") && !type.equals("DELIVERY_TYPE.RESEND")) {
            returns.onDelivered(((Number) d.get("delivery_id")).longValue(), type, by);   // 교환 완료 / 반송 완료
            return;
        }
        // 배송 완료 알림: "MM월 dd일 자동 구매 확정 예정" (주문 전 약관 1.1 + 이 알림 + 하루 전 알림으로 미리 알려요)
        LocalDateTime confirmAt = jdbc.sql("""
                SELECT MIN(oi.auto_confirm_at) FROM shipment_item si
                  JOIN order_item oi ON oi.order_id = si.order_id AND oi.order_item_seq = si.order_item_seq
                  JOIN delivery d ON d.shipment_id = si.shipment_id
                 WHERE d.delivery_id = ? AND oi.status = 'ORDER_ITEM_STATUS.DELIVERED'""")
                .param(d.get("delivery_id")).query(LocalDateTime.class).optional().orElse(null);
        if (confirmAt != null) notifier.delivered(orderId, confirmAt, by);
    }

    // ================================================================ 미수령 신고 처리

    static final Map<String, String> DELIVERY_STATUS_LABEL = Map.of(
            "DELIVERY_STATUS.WAITING", "집하 전", "DELIVERY_STATUS.PICKED_UP", "집하 완료", "DELIVERY_STATUS.IN_TRANSIT", "이동 중",
            "DELIVERY_STATUS.OUT_FOR_DELIVERY", "배송 출발", "DELIVERY_STATUS.DELIVERED", "배송 완료");

    /**
     * 미수령 신고 처리: 택배사·고객에게 확인한 결과를 남기고 신고를 닫아요. 신고 일시를 비우고 자동 메모를 처리 완료로,
     * 처리 내용(처리 때 배송 상태 포함)은 새 "배송 문제" 메모(해당 없음)로 남겨요.
     * 자동 확정은 처리 시점 + 7일 뒤로 다시 잡아요. 같은 배송은 다시 신고할 수 없어요(고객센터로). 재발송·분실 확정은 다음 단계예요
     */
    public void resolveNotReceived(ActiveAdmin admin, String deliveryNo, String reason) {
        require(admin, VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 할 수 있어요");
        String why = requiredReason(reason, "처리 내용");
        run(() -> {
            String by = actor(admin);
            Long orderId = jdbc.sql("SELECT order_id FROM delivery WHERE delivery_no = ?").param(deliveryNo).query(Long.class).optional()
                    .orElseThrow(() -> new BusinessRuleException("배송을 찾을 수 없어요"));
            jdbc.sql("SELECT order_id FROM orders WHERE order_id = ? FOR UPDATE").param(orderId).query(Long.class).single();
            var d = jdbc.sql("SELECT delivery_id, shipment_id, status, not_received_reported_at FROM delivery WHERE delivery_no = ? FOR UPDATE").param(deliveryNo)
                    .query().singleRow();
            if (d.get("not_received_reported_at") == null) throw new BusinessRuleException("미수령 신고가 없는 배송이에요");
            jdbc.sql("UPDATE delivery SET not_received_reported_at = NULL, updated_by = ? WHERE delivery_id = ?")
                    .params(by, d.get("delivery_id")).update();
            jdbc.sql("""
                    UPDATE order_admin_memo SET status = 'MEMO_STATUS.DONE', processed_by_admin_id = ?, processed_at = NOW(3), updated_by = ?
                     WHERE order_id = ? AND target_delivery_id = ? AND memo_type = 'MEMO_TYPE.DELIVERY_ISSUE' AND status = 'MEMO_STATUS.NEEDED'""")
                    .params(admin.adminId(), by, orderId, d.get("delivery_id")).update();
            jdbc.sql("""
                    INSERT INTO order_admin_memo (order_id, memo_seq, target_delivery_id, memo_type, memo_content, written_by_admin_id, status,
                                                  destroy_scheduled_at, created_by, updated_by)
                    SELECT ?, IFNULL(MAX(memo_seq), 0) + 1, ?, 'MEMO_TYPE.DELIVERY_ISSUE', ?, ?, 'MEMO_STATUS.NA', NOW(3) + INTERVAL 3 YEAR, ?, ?
                      FROM order_admin_memo WHERE order_id = ?""")
                    .params(orderId, d.get("delivery_id"), "미수령 신고 처리(확인 결과, 처리 때 배송 상태 " + DELIVERY_STATUS_LABEL.getOrDefault((String) d.get("status"), "-")
                            + ") " + deliveryNo + ": " + why, admin.adminId(), by, by, orderId)
                    .update();
            // 확인하는 동안 멈췄던 자동 확정을 바로 하지 않고, 처리 시점부터 다시 7일을 줘요(고객이 상품을 살펴볼 시간)
            jdbc.sql("""
                    UPDATE order_item oi JOIN shipment_item si ON si.order_id = oi.order_id AND si.order_item_seq = oi.order_item_seq
                       SET oi.auto_confirm_at = GREATEST(oi.auto_confirm_at, NOW(3) + INTERVAL 7 DAY), oi.updated_by = ?
                     WHERE si.shipment_id = ? AND si.status <> 'SHIPMENT_ITEM_STATUS.CANCELED'
                       AND oi.status = 'ORDER_ITEM_STATUS.DELIVERED' AND oi.auto_confirm_at IS NOT NULL""")
                    .params(by, d.get("shipment_id")).update();
            return null;
        }, "미수령 신고 처리를 저장하지 못했어요");
    }

    // ================================================================ 포장 사진 파기 (IV-80, 정기 작업)

    /** 분쟁 중인 주문(s = shipment): 진행 중 클레임 / 처리 필요 배송 문제·클레임·분쟁 메모. 이 동안은 파기를 미뤄요 */
    static final String PHOTO_DISPUTE = """
            (EXISTS (SELECT 1 FROM claim_item ci WHERE ci.order_id = s.order_id
                      AND ci.status NOT IN ('CLAIM_ITEM_STATUS.REFUNDED', 'CLAIM_ITEM_STATUS.EXCHANGED', 'CLAIM_ITEM_STATUS.WITHDRAWN',
                                            'CLAIM_ITEM_STATUS.SENT_BACK'))
             OR EXISTS (SELECT 1 FROM order_admin_memo m WHERE m.order_id = s.order_id AND m.status = 'MEMO_STATUS.NEEDED'
                         AND m.memo_type IN ('MEMO_TYPE.DELIVERY_ISSUE', 'MEMO_TYPE.CLAIM_REFUND', 'MEMO_TYPE.COMPLAINT')))""";

    /** 파기 예정일이 지난 포장 사진을 지워요. 돌려준 값 = 지운 수 */
    public int purgePhotos(String by) {
        List<Long> due = jdbc.sql("""
                SELECT s.shipment_id FROM shipment s
                 WHERE s.packing_photo_delete_due_date <= CURDATE() AND s.packing_photo_url IS NOT NULL AND NOT %s
                 ORDER BY s.packing_photo_delete_due_date LIMIT 500""".formatted(PHOTO_DISPUTE)).query(Long.class).list();
        int n = 0;
        for (long id : due) {
            try {
                // 파일을 먼저 지우고(실패하면 되돌려서 다음에 다시), 주소를 비워요
                Boolean done = tx.execute(st -> {
                    String key = jdbc.sql("""
                            SELECT s.packing_photo_url FROM shipment s
                             WHERE s.shipment_id = ? AND s.packing_photo_url IS NOT NULL AND s.packing_photo_delete_due_date <= CURDATE() AND NOT %s
                             FOR UPDATE""".formatted(PHOTO_DISPUTE)).param(id).query(String.class).optional().orElse(null);
                    if (key == null) return false;
                    Path p = photoPath(key);
                    if (p != null) {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException e) {
                            throw new IllegalStateException("사진 파일을 지우지 못했어요: " + e.getMessage(), e);
                        }
                    }
                    jdbc.sql("UPDATE shipment SET packing_photo_url = NULL, packing_photo_destroyed_at = NOW(3), updated_by = ? WHERE shipment_id = ?")
                            .params(by, id).update();
                    return true;
                });
                if (Boolean.TRUE.equals(done)) n++;
            } catch (RuntimeException e) {
                org.slf4j.LoggerFactory.getLogger(AdminShippingService.class).error("포장 사진 파기 실패 (shipment {}): {}", id, e.getMessage());
            }
        }
        return n;
    }

    // ================================================================ 도우미

    private String actor(ActiveAdmin admin) {
        session.set(DbSession.ADMIN_ID, admin.adminId());
        return "ADMIN:" + admin.adminId();
    }

    /** 잠그는 순서: 주문 → 출고 → 배송 (출고 지시·취소와 같은 순서) */
    private Map<String, Object> lockShipment(String shipmentNo) {
        Long orderId = jdbc.sql("SELECT order_id FROM shipment WHERE shipment_no = ?").param(shipmentNo).query(Long.class).optional()
                .orElseThrow(() -> new BusinessRuleException("출고를 찾을 수 없어요"));
        jdbc.sql("SELECT order_id FROM orders WHERE order_id = ? FOR UPDATE").param(orderId).query(Long.class).single();
        Map<String, Object> s = jdbc.sql("SELECT shipment_id, order_id, status, shipment_type FROM shipment WHERE shipment_no = ? FOR UPDATE")
                .param(shipmentNo).query().singleRow();
        return s;
    }

    private Map<String, Object> lockDelivery(long shipmentId) {
        return jdbc.sql("SELECT delivery_id, delivery_no, status, tracking_no, address_version FROM delivery WHERE shipment_id = ? FOR UPDATE")
                .param(shipmentId).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("배송 정보가 없는 출고예요. 출고를 취소하고 다시 지시해 주세요"));
    }

    private int currentAddressVersion(long orderId) {
        return jdbc.sql("SELECT address_version FROM order_shipping_address WHERE order_id = ? AND is_current = 1")
                .param(orderId).query(Integer.class).single();
    }

    /** 트랜잭션 하나로 실행. DB 오류는 트리거 메시지([T17] …)만 꺼내서 알려 줘요. UK 충돌은 부른 쪽이 처리 */
    private <T> T run(java.util.function.Supplier<T> work, String fallback) {
        try {
            return tx.execute(st -> work.get());
        } catch (DuplicateKeyException e) {
            throw e;
        } catch (DataAccessException e) {
            throw new BusinessRuleException(dbMessage(e, fallback));
        }
    }

    /** JPEG·PNG·WEBP만, 10MB까지 (파일 앞 바이트로 확인) */
    static String imageExt(byte[] b) {
        if (b == null || b.length == 0) throw new BusinessRuleException("포장 사진을 올려 주세요");
        if (b.length > MAX_PHOTO_BYTES) throw new BusinessRuleException("포장 사진은 10MB까지예요");
        if (b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "jpg";
        if (b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "png";
        if (b.length > 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return "webp";
        }
        throw new BusinessRuleException("포장 사진은 JPG·PNG·WEBP만 올릴 수 있어요");
    }

    /** "packing-photos/파일" → 실제 경로. 폴더 밖을 가리키면 null */
    private Path photoPath(String key) {
        if (key == null || !key.startsWith("packing-photos/")) return null;
        Path p = photoDir.resolve(key.substring("packing-photos/".length())).normalize();
        return p.startsWith(photoDir) ? p : null;
    }

    private byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        random.nextBytes(b);
        return b;
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException e) {
            // 다음 사진 정리 작업이 지워요
        }
    }

    private static boolean truthy(Object v) {
        return v instanceof Boolean b ? b : v instanceof Number n && n.intValue() != 0;
    }

    private static LocalDateTime ts(java.sql.Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }
}
