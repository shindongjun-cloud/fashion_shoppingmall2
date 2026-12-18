package com.fashionshop.purchase;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.purchase.PartnerService.PartnerForm;
import com.fashionshop.purchase.PartnerService.PartnerRow;
import com.fashionshop.purchase.PurchaseOrderService.OrderDetail;
import com.fashionshop.purchase.PurchaseOrderService.OrderForm;
import com.fashionshop.purchase.PurchaseOrderService.OrderRow;
import com.fashionshop.purchase.PurchaseOrderService.ReceiveLine;
import com.fashionshop.purchase.PurchaseOrderService.SkuSuggestion;

/** 거래처·발주·발주 입고 API (관리자) */
@RestController
public class AdminPurchaseController {

    private final PartnerService partners;
    private final PurchaseOrderService orders;

    public AdminPurchaseController(PartnerService partners, PurchaseOrderService orders) {
        this.partners = partners;
        this.orders = orders;
    }

    // ---------------------------------------------------------------- 거래처

    public record IdResponse(long id) {
    }

    public record ActiveRequest(boolean active) {
    }

    @GetMapping("/api/admin/partners")
    public List<PartnerRow> partners(@AuthenticationPrincipal ActiveAdmin admin) {
        return partners.list(admin);
    }

    @PostMapping("/api/admin/partners")
    public IdResponse createPartner(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody PartnerForm form) {
        return new IdResponse(partners.create(admin, form));
    }

    @PostMapping("/api/admin/partners/{id}")
    public void updatePartner(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable long id, @RequestBody PartnerForm form) {
        partners.update(admin, id, form);
    }

    @PostMapping("/api/admin/partners/{id}/active")
    public void setActive(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable long id, @RequestBody ActiveRequest req) {
        partners.setActive(admin, id, req.active());
    }

    // ---------------------------------------------------------------- 발주

    public record NoResponse(String no) {
    }

    public record DateRequest(int seq, LocalDate date, String reason) {
    }

    public record ReasonRequest(String reason) {
    }

    public record ReceiveRequest(String invoiceNo, String memo, List<ReceiveLine> lines) {
    }

    @GetMapping("/api/admin/purchase-orders")
    public List<OrderRow> list(@AuthenticationPrincipal ActiveAdmin admin, @RequestParam(defaultValue = "ALL") String status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "") String keyword) {
        return orders.list(admin, status, from, to, keyword);
    }

    /** 발주서 만들기 화면에 미리 채울 SKU (skus=1,2,3) */
    @GetMapping("/api/admin/purchase-orders/suggest")
    public List<SkuSuggestion> suggest(@AuthenticationPrincipal ActiveAdmin admin, @RequestParam(defaultValue = "") String skus) {
        List<Long> ids = Arrays.stream(skus.split(",")).map(String::strip).filter(s -> s.matches("\\d{1,18}")).map(Long::parseLong).toList();
        return orders.suggest(admin, ids);
    }

    @GetMapping("/api/admin/purchase-orders/{no}")
    public OrderDetail detail(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String no) {
        return orders.detail(admin, no);
    }

    @PostMapping("/api/admin/purchase-orders")
    public NoResponse create(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody OrderForm form) {
        return new NoResponse(orders.create(admin, form));
    }

    @PostMapping("/api/admin/purchase-orders/{no}")
    public void update(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String no, @RequestBody OrderForm form) {
        orders.update(admin, no, form);
    }

    @PostMapping("/api/admin/purchase-orders/{no}/confirm")
    public void confirm(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String no) {
        orders.confirm(admin, no);
    }

    @PostMapping("/api/admin/purchase-orders/{no}/expected-date")
    public void expectedDate(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String no, @RequestBody DateRequest req) {
        orders.changeExpectedDate(admin, no, req.seq(), req.date(), req.reason());
    }

    @PostMapping("/api/admin/purchase-orders/{no}/close")
    public void close(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String no, @RequestBody ReasonRequest req) {
        orders.close(admin, no, req.reason());
    }

    @PostMapping("/api/admin/purchase-orders/{no}/cancel")
    public void cancel(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String no) {
        orders.cancel(admin, no);
    }

    @PostMapping("/api/admin/purchase-orders/{no}/receipts")
    public NoResponse receive(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String no, @RequestBody ReceiveRequest req) {
        return new NoResponse(orders.receive(admin, no, req.invoiceNo(), req.memo(), req.lines()));
    }
}
