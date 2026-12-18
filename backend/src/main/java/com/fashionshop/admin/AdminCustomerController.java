package com.fashionshop.admin;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;

import jakarta.servlet.http.HttpServletRequest;

/** 관리자 고객 화면 API (설정을 마친 관리자만, SecurityConfig) */
@RestController
public class AdminCustomerController {

    private final AdminCustomerService customers;

    public AdminCustomerController(AdminCustomerService customers) {
        this.customers = customers;
    }

    @GetMapping("/api/admin/customers")
    public AdminCustomerService.Page<AdminCustomerService.CustomerRow> list(@AuthenticationPrincipal ActiveAdmin admin,
            @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "1") int page,
            @RequestParam(required = false) String status, @RequestParam(required = false) String loginType,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate joinedFrom,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate joinedTo,
            @RequestParam(required = false) String sort) {
        return customers.search(admin, new AdminCustomerService.CustomerFilter(q, status, loginType, joinedFrom, joinedTo, sort), page);
    }

    public record ViewRequest(String reasonType, String reasonDetail, String otp) {
    }

    /** 개인정보 열람 (기록이 남아요) */
    @PostMapping("/api/admin/customers/{memberId}/privacy")
    public AdminCustomerService.PrivacyView view(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable long memberId,
                                                 @RequestBody ViewRequest req, HttpServletRequest http) {
        return customers.viewPrivacy(admin, memberId, req.reasonType(), req.reasonDetail(), req.otp(), http.getRemoteAddr());
    }

    @GetMapping("/api/admin/privacy-logs")
    public AdminCustomerService.Page<AdminCustomerService.AccessLogRow> logs(@AuthenticationPrincipal ActiveAdmin admin,
            @RequestParam(defaultValue = "1") int page) {
        return customers.accessLogs(admin, page);
    }
}
