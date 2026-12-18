package com.fashionshop.order;

import java.time.LocalDate;
import java.util.Map;

import org.springframework.format.annotation.DateTimeFormat;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.order.AdminClaimService.ClaimRow;
import com.fashionshop.order.AdminOrderService.Page;
import com.fashionshop.order.AdminOrderService.Search;
import com.fashionshop.order.AdminPaymentCancelService.CancelResult;
import com.fashionshop.order.AdminPaymentCancelService.PaymentIssues;

/** 관리자 결제 전액 취소 + 결제 확인(확인 필요 결제·실패한 취소). 역할은 서비스가 다시 확인해요 */
@RestController
public class AdminPaymentController {

    private final AdminPaymentCancelService cancels;
    private final AdminClaimService claims;
    private final AdminRefundQueryService refunds;

    public AdminPaymentController(AdminPaymentCancelService cancels, AdminClaimService claims, AdminRefundQueryService refunds) {
        this.cancels = cancels;
        this.claims = claims;
        this.refunds = refunds;
    }

    /** 환불 관리 목록 (tab: ALL / BEFORE / DONE / TRANSFER / CANCELED) */
    @GetMapping("/api/admin/refunds")
    public AdminRefundQueryService.RefundPage refunds(@AuthenticationPrincipal ActiveAdmin admin,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "ALL") String tab, @RequestParam(defaultValue = "") String keyword,
            @RequestParam(defaultValue = "1") int page) {
        return refunds.refunds(admin, from, to, tab, keyword, page);
    }

    /** 결제 취소 조회 (토스 취소 1건 = 1줄) */
    @GetMapping("/api/admin/payment-cancels")
    public com.fashionshop.admin.AdminCustomerService.Page<AdminRefundQueryService.CancelRow> paymentCancels(@AuthenticationPrincipal ActiveAdmin admin,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "") String keyword, @RequestParam(defaultValue = "1") int page) {
        return refunds.paymentCancels(admin, from, to, keyword, page);
    }

    /** 취소·환불 목록. keyword = 클레임번호·주문번호·환불번호 앞부분, 기간 = 클레임 접수일 */
    @GetMapping("/api/admin/claims")
    public Page<ClaimRow> claims(@AuthenticationPrincipal ActiveAdmin admin,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "") String keyword,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return claims.list(admin, new Search(from, to, "ANY", keyword, "", page, size));
    }

    public record CancelRequest(String reasonCode, String reason) {
    }

    @PostMapping("/api/admin/orders/{orderNo}/cancel-payment")
    public CancelResult cancel(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String orderNo, @RequestBody CancelRequest req) {
        return cancels.cancelPaidOrder(admin, orderNo, req.reasonCode(), req.reason());
    }

    @GetMapping("/api/admin/payments/issues")
    public PaymentIssues issues(@AuthenticationPrincipal ActiveAdmin admin) {
        return cancels.issues(admin);
    }

    @PostMapping("/api/admin/payments/{pgOrderNo}/recheck")
    public Map<String, String> recheck(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String pgOrderNo) {
        return Map.of("status", cancels.recheckPayment(admin, pgOrderNo));
    }

    @PostMapping("/api/admin/payment-cancels/{paymentId}/{cancelSeq}/retry")
    public CancelResult retry(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable long paymentId, @PathVariable int cancelSeq) {
        return cancels.retryCancel(admin, paymentId, cancelSeq);
    }
}
