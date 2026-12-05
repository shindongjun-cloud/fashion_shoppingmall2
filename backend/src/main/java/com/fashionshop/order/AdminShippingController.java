package com.fashionshop.order;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.order.AdminOrderService.BulkResult;
import com.fashionshop.order.AdminOrderService.Page;
import com.fashionshop.order.AdminOrderService.Search;
import com.fashionshop.order.AdminShippingService.PickResult;
import com.fashionshop.order.AdminShippingService.ShipmentWork;
import com.fashionshop.order.AdminShippingService.ShippingRow;

/** 배송중 처리 API: 피킹·포장·송장·집하·배송 완료 (설정을 마친 관리자만) */
@RestController
public class AdminShippingController {

    private final AdminShippingService shipping;

    public AdminShippingController(AdminShippingService shipping) {
        this.shipping = shipping;
    }

    /** 배송 중 관리: tab=SHIPPING(배송 중) 또는 DELIVERED(배송 완료). 기간 = 배송 시작일 */
    @GetMapping("/api/admin/orders/shipping")
    public Page<ShippingRow> list(@AuthenticationPrincipal ActiveAdmin admin,
            @RequestParam(defaultValue = "SHIPPING") String tab,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "ORDER_NO") String keywordType, @RequestParam(defaultValue = "") String keyword,
            @RequestParam(defaultValue = "PICKED_UP_DESC") String sort,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return shipping.shippingList(admin, tab, new Search(from, to, keywordType, keyword, sort, page, size));
    }

    @GetMapping("/api/admin/shipments/{shipmentNo}")
    public ShipmentWork work(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String shipmentNo) {
        return shipping.work(admin, shipmentNo);
    }

    public record ScanRequest(String barcode) {
    }

    public record ManualPickRequest(int seq, String reason) {
    }

    public record ReasonRequest(String reason) {
    }

    public record TrackingRequest(String trackingNo) {
    }

    public record ShipmentsRequest(List<String> shipmentNos) {
    }

    public record DeliverRequest(List<String> deliveryNos, String place, String reason) {
    }

    @PostMapping("/api/admin/shipments/{shipmentNo}/scan")
    public PickResult scan(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String shipmentNo, @RequestBody ScanRequest req) {
        return shipping.scan(admin, shipmentNo, req.barcode());
    }

    @PostMapping("/api/admin/shipments/{shipmentNo}/manual-pick")
    public PickResult manualPick(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String shipmentNo, @RequestBody ManualPickRequest req) {
        return shipping.manualPick(admin, shipmentNo, req.seq(), req.reason());
    }

    @PostMapping(value = "/api/admin/shipments/{shipmentNo}/pack", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public void pack(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String shipmentNo,
            @RequestParam String boxSize, @RequestPart(required = false) MultipartFile photo) throws IOException {
        if (photo == null || photo.isEmpty()) throw new BusinessRuleException("포장 사진을 올려 주세요");
        if (photo.getSize() > AdminShippingService.MAX_PHOTO_BYTES) throw new BusinessRuleException("포장 사진은 10MB까지예요");
        shipping.pack(admin, shipmentNo, boxSize, photo.getBytes());
    }

    @PostMapping("/api/admin/shipments/{shipmentNo}/repack")
    public void repack(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String shipmentNo, @RequestBody ReasonRequest req) {
        shipping.repack(admin, shipmentNo, req.reason());
    }

    @GetMapping("/api/admin/shipments/{shipmentNo}/photo")
    public ResponseEntity<byte[]> photo(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String shipmentNo) {
        byte[] b = shipping.photo(admin, shipmentNo);
        String ext = AdminShippingService.imageExt(b);
        MediaType type = switch (ext) {
            case "png" -> MediaType.IMAGE_PNG;
            case "webp" -> MediaType.parseMediaType("image/webp");
            default -> MediaType.IMAGE_JPEG;
        };
        return ResponseEntity.ok().contentType(type).cacheControl(CacheControl.noStore()).body(b);
    }

    @PostMapping("/api/admin/shipments/{shipmentNo}/tracking")
    public void tracking(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String shipmentNo, @RequestBody TrackingRequest req) {
        shipping.registerTracking(admin, shipmentNo, req.trackingNo());
    }

    @PostMapping("/api/admin/shipments/pick-up")
    public BulkResult pickUp(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody ShipmentsRequest req) {
        return shipping.pickUp(admin, req.shipmentNos());
    }

    @PostMapping("/api/admin/deliveries/deliver")
    public BulkResult deliver(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody DeliverRequest req) {
        return shipping.deliver(admin, req.deliveryNos(), req.place(), req.reason());
    }

    /** 미수령 신고 처리: 고객이 받은 것을 확인함 (재발송·분실은 다음 단계) */
    @PostMapping("/api/admin/deliveries/{deliveryNo}/not-received/resolve")
    public void resolveNotReceived(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String deliveryNo, @RequestBody ReasonRequest req) {
        shipping.resolveNotReceived(admin, deliveryNo, req.reason());
    }
}
