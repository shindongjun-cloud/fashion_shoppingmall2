package com.fashionshop.admin;

import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminCustomerService.Page;
import com.fashionshop.admin.AdminSessionService.ActiveAdmin;

/** 고객 현황 · 주문 회원 조회 · 회원 접속 기록 (읽기만). 역할은 서비스가 확인해요 */
@RestController
public class AdminMemberController {

    private final AdminMemberService members;

    public AdminMemberController(AdminMemberService members) {
        this.members = members;
    }

    @GetMapping("/api/admin/members/overview")
    public AdminMemberService.Overview overview(@AuthenticationPrincipal ActiveAdmin a) {
        return members.overview(a);
    }

    @GetMapping("/api/admin/members/order-members")
    public Page<AdminMemberService.OrderMemberRow> orderMembers(@AuthenticationPrincipal ActiveAdmin a,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Long minPaid, @RequestParam(required = false) Long maxPaid,
            @RequestParam(required = false) Integer minOrders, @RequestParam(required = false) Integer maxOrders,
            @RequestParam(required = false) String sort, @RequestParam(defaultValue = "1") int page) {
        return members.orderMembers(a, from, to, minPaid, maxPaid, minOrders, maxOrders, sort, page);
    }

    @GetMapping("/api/admin/members/logins")
    public Page<AdminMemberService.LoginRow> logins(@AuthenticationPrincipal ActiveAdmin a,
            @RequestParam(required = false) Long memberId, @RequestParam(required = false) String ip,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "1") int page) {
        return members.logins(a, memberId, ip, from, to, page);
    }
}
