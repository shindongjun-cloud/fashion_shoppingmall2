package com.fashionshop.order;

import java.time.LocalDate;
import java.util.List;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.order.AdminOrderService.BulkResult;
import com.fashionshop.order.AdminOrderService.Dashboard;
import com.fashionshop.order.AdminOrderService.Page;
import com.fashionshop.order.AdminOrderService.PrepareRow;
import com.fashionshop.order.AdminOrderService.Search;
import com.fashionshop.order.AdminOrderService.WaitingRow;

/** 관리자 주문 관리 API (설정을 마친 관리자만, SecurityConfig의 /api/admin/**) */
@RestController
public class AdminOrderController {

    private final AdminOrderService orders;

    public AdminOrderController(AdminOrderService orders) {
        this.orders = orders;
    }

    @GetMapping("/api/admin/orders/dashboard")
    public Dashboard dashboard(@AuthenticationPrincipal ActiveAdmin admin) {
        return orders.dashboard(admin);
    }

    /** 배송 준비중: tab=PREPARE(출고 대기) 또는 HOLD(배송 보류) */
    @GetMapping("/api/admin/orders/prepare")
    public Page<PrepareRow> prepare(@AuthenticationPrincipal ActiveAdmin admin,
            @RequestParam(defaultValue = "PREPARE") String tab,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "ORDER_NO") String keywordType, @RequestParam(defaultValue = "") String keyword,
            @RequestParam(defaultValue = "SHIP_DUE") String sort,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return orders.prepareList(admin, tab, new Search(from, to, keywordType, keyword, sort, page, size));
    }

    /** 배송 대기: 출고 지시·피킹 중·포장 완료 */
    @GetMapping("/api/admin/orders/waiting")
    public Page<WaitingRow> waiting(@AuthenticationPrincipal ActiveAdmin admin,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "ORDER_NO") String keywordType, @RequestParam(defaultValue = "") String keyword,
            @RequestParam(defaultValue = "SHIP_DUE") String sort,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return orders.waitingList(admin, new Search(from, to, keywordType, keyword, sort, page, size));
    }

    public record OrdersRequest(List<String> orderNos, String reason) {
    }

    public record ShipmentsRequest(List<String> shipmentNos, String reason) {
    }

    @PostMapping("/api/admin/orders/instruct")
    public BulkResult instruct(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody OrdersRequest req) {
        return orders.instruct(admin, req.orderNos());
    }

    @PostMapping("/api/admin/orders/hold")
    public BulkResult hold(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody OrdersRequest req) {
        return orders.hold(admin, req.orderNos(), req.reason());
    }

    @PostMapping("/api/admin/orders/release")
    public BulkResult release(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody OrdersRequest req) {
        return orders.release(admin, req.orderNos());
    }

    @PostMapping("/api/admin/shipments/cancel")
    public BulkResult cancel(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody ShipmentsRequest req) {
        return orders.cancelShipments(admin, req.shipmentNos(), req.reason());
    }
}
