package com.fashionshop.inventory;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.inventory.AdminInventoryService.AdjustmentRow;
import com.fashionshop.inventory.AdminInventoryService.Location;
import com.fashionshop.inventory.AdminInventoryService.ReceiptLine;
import com.fashionshop.inventory.AdminInventoryService.SkuDetail;
import com.fashionshop.inventory.AdminInventoryService.StockPage;

/** 재고 관리 API: 재고 목록·품절·안전 재고·기타 입고·조정(승인) */
@RestController
public class AdminInventoryController {

    private final AdminInventoryService service;

    public AdminInventoryController(AdminInventoryService service) {
        this.service = service;
    }

    @GetMapping("/api/admin/inventory")
    public StockPage list(@AuthenticationPrincipal ActiveAdmin admin, @RequestParam(defaultValue = "ALL") String view,
            @RequestParam(defaultValue = "") String keyword, @RequestParam(defaultValue = "") String sort,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "50") int size) {
        return service.list(admin, view, keyword, sort, page, size);
    }

    @GetMapping("/api/admin/inventory/skus/{skuId}")
    public SkuDetail sku(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable long skuId) {
        return service.sku(admin, skuId);
    }

    @GetMapping("/api/admin/inventory/locations")
    public List<Location> locations(@AuthenticationPrincipal ActiveAdmin admin) {
        return service.locations(admin);
    }

    public record SafetyRequest(int value) {
    }

    @PostMapping("/api/admin/inventory/safety-stock")
    public void safety(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody SafetyRequest req) {
        service.setSafetyStock(admin, req.value());
    }

    public record ReceiveRequest(long locationId, List<ReceiptLine> lines, String memo) {
    }

    public record NoResponse(String no) {
    }

    @PostMapping("/api/admin/inventory/receipts")
    public NoResponse receive(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody ReceiveRequest req) {
        return new NoResponse(service.receive(admin, req.locationId(), req.lines(), req.memo()));
    }

    public record AdjustRequest(String type, long skuId, long fromLocationId, Long toLocationId, String fromGrade, String toGrade, int quantity,
                                String reason) {
    }

    @PostMapping("/api/admin/inventory/adjustments")
    public NoResponse adjust(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody AdjustRequest r) {
        return new NoResponse(service.adjust(admin, r.type(), r.skuId(), r.fromLocationId(), r.toLocationId(), r.fromGrade(), r.toGrade(),
                r.quantity(), r.reason()));
    }

    @GetMapping("/api/admin/inventory/adjustments")
    public List<AdjustmentRow> adjustments(@AuthenticationPrincipal ActiveAdmin admin, @RequestParam(defaultValue = "ALL") String status) {
        return service.adjustments(admin, status);
    }

    @PostMapping("/api/admin/inventory/adjustments/{no}/approve")
    public void approve(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String no) {
        service.approve(admin, no);
    }

    @PostMapping("/api/admin/inventory/adjustments/{no}/cancel")
    public void cancel(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String no) {
        service.cancel(admin, no);
    }
}
