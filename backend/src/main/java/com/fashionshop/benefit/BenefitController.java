package com.fashionshop.benefit;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.benefit.AdminBenefitService.IssueResult;
import com.fashionshop.benefit.AdminBenefitService.IssueRow;
import com.fashionshop.benefit.AdminBenefitService.LedgerRow;
import com.fashionshop.benefit.AdminBenefitService.MemberPoints;
import com.fashionshop.benefit.AdminBenefitService.PolicyForm;
import com.fashionshop.benefit.AdminBenefitService.PolicyRow;
import com.fashionshop.benefit.BenefitService.MyBenefits;
import com.fashionshop.customer.CustomerAuthFilter.CustomerPrincipal;

/** 혜택 API: 고객 내 적립금·쿠폰, 관리자 쿠폰·적립금 관리 */
@RestController
public class BenefitController {

    private final BenefitService benefits;
    private final AdminBenefitService admin;

    public BenefitController(BenefitService benefits, AdminBenefitService admin) {
        this.benefits = benefits;
        this.admin = admin;
    }

    @GetMapping("/api/me/benefits")
    public MyBenefits mine(@AuthenticationPrincipal CustomerPrincipal me) {
        return benefits.mine(me.memberId());
    }

    // ---------------------------------------------------------------- 관리자 쿠폰

    @GetMapping("/api/admin/coupons")
    public List<PolicyRow> policies(@AuthenticationPrincipal ActiveAdmin a) {
        return admin.policies(a);
    }

    public record CodeResponse(String code) {
    }

    @PostMapping("/api/admin/coupons")
    public CodeResponse create(@AuthenticationPrincipal ActiveAdmin a, @RequestBody PolicyForm f) {
        return new CodeResponse(admin.createPolicy(a, f));
    }

    public record ActionRequest(String action) {
    }

    @PostMapping("/api/admin/coupons/{code}/status")
    public void status(@AuthenticationPrincipal ActiveAdmin a, @PathVariable String code, @RequestBody ActionRequest r) {
        admin.setPolicyStatus(a, code, r.action());
    }

    public record IssueRequest(List<Long> memberIds, String reason) {
    }

    @PostMapping("/api/admin/coupons/{code}/issue")
    public IssueResult issue(@AuthenticationPrincipal ActiveAdmin a, @PathVariable String code, @RequestBody IssueRequest r) {
        return admin.issue(a, code, r.memberIds(), r.reason());
    }

    @GetMapping("/api/admin/coupons/{code}/issues")
    public List<IssueRow> issues(@AuthenticationPrincipal ActiveAdmin a, @PathVariable String code) {
        return admin.issues(a, code);
    }

    public record ReasonRequest(String reason) {
    }

    @PostMapping("/api/admin/coupon-issues/{id}/revoke")
    public void revoke(@AuthenticationPrincipal ActiveAdmin a, @PathVariable long id, @RequestBody ReasonRequest r) {
        admin.revoke(a, id, r.reason());
    }

    // ---------------------------------------------------------------- 관리자 적립금

    @GetMapping("/api/admin/points")
    public List<LedgerRow> ledger(@AuthenticationPrincipal ActiveAdmin a, @RequestParam(required = false) Long memberId) {
        return admin.ledger(a, memberId);
    }

    /** 회원 적립금 관리: 기간 통계 + 가용(원장)·미가용(적립 예정) 내역 */
    @GetMapping("/api/admin/points/search")
    public AdminBenefitService.PointSearch pointSearch(@AuthenticationPrincipal ActiveAdmin a,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate from,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate to,
            @RequestParam(required = false) Long memberId, @RequestParam(defaultValue = "AVAILABLE") String tab,
            @RequestParam(required = false) String type, @RequestParam(defaultValue = "1") int page) {
        return admin.pointSearch(a, from, to, memberId, tab, type, page);
    }

    @GetMapping("/api/admin/points/members/{memberId}")
    public MemberPoints member(@AuthenticationPrincipal ActiveAdmin a, @PathVariable long memberId) {
        return admin.memberPoints(a, memberId);
    }

    public record PointRequest(long amount, String type, String reason) {
    }

    @PostMapping("/api/admin/points/members/{memberId}/grant")
    public void grant(@AuthenticationPrincipal ActiveAdmin a, @PathVariable long memberId, @RequestBody PointRequest r) {
        admin.grant(a, memberId, r.amount(), r.type(), r.reason());
    }

    @PostMapping("/api/admin/points/members/{memberId}/deduct")
    public void deduct(@AuthenticationPrincipal ActiveAdmin a, @PathVariable long memberId, @RequestBody PointRequest r) {
        admin.deduct(a, memberId, r.amount(), r.reason());
    }
}
