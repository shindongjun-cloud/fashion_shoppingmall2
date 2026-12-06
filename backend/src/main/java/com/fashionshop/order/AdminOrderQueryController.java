package com.fashionshop.order;

import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.order.AdminOrderQueryService.OrderDetail;
import com.fashionshop.order.AdminOrderQueryService.OrderRow;
import com.fashionshop.order.AdminOrderService.Page;
import com.fashionshop.order.AdminOrderService.Search;

/** 전체 주문 조회 API */
@RestController
public class AdminOrderQueryController {

    private final AdminOrderQueryService query;

    public AdminOrderQueryController(AdminOrderQueryService query) {
        this.query = query;
    }

    @GetMapping("/api/admin/orders/all")
    public Page<OrderRow> list(@AuthenticationPrincipal ActiveAdmin admin, @RequestParam(defaultValue = "ALL") String status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "ORDER_NO") String keywordType, @RequestParam(defaultValue = "") String keyword,
            @RequestParam(defaultValue = "ORDERED_DESC") String sort,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return query.list(admin, status, new Search(from, to, keywordType, keyword, sort, page, size));
    }

    @GetMapping("/api/admin/orders/detail/{orderNo}")
    public OrderDetail detail(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String orderNo) {
        return query.detail(admin, orderNo);
    }

    public record MemoRequest(String type, String channel, String content) {
    }

    @PostMapping("/api/admin/orders/detail/{orderNo}/memos")
    public void addMemo(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String orderNo, @RequestBody MemoRequest req) {
        query.addMemo(admin, orderNo, req.type(), req.channel(), req.content());
    }

    @PostMapping("/api/admin/orders/detail/{orderNo}/memos/{seq}/done")
    public void doneMemo(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String orderNo, @PathVariable int seq) {
        query.doneMemo(admin, orderNo, seq);
    }
}
