package com.fashionshop.order;

import java.util.List;
import java.util.Map;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;

/** 관리자 API: 판정 변경 추가 환불(RF-120), 판매 후 품절 취소(IV-185), 신청 없는 반품(DL-82) */
@RestController
public class RefundExtrasController {

    private final AdditionalRefundService additional;
    private final SoldOutCancelService soldOut;
    private final AdminReturnService returns;

    public RefundExtrasController(AdditionalRefundService additional, SoldOutCancelService soldOut, AdminReturnService returns) {
        this.additional = additional;
        this.soldOut = soldOut;
        this.returns = returns;
    }

    // ---------------------------------------------------------------- 추가 환불

    @GetMapping("/api/admin/additional-refunds")
    public List<AdditionalRefundService.Pending> pending(@AuthenticationPrincipal ActiveAdmin admin) {
        return additional.pending(admin);
    }

    public record ProposeForm(String claimNo, int claimItemSeq, String reasonCode, Long amount, String memo) {
    }

    @PostMapping("/api/admin/additional-refunds")
    public Map<String, String> propose(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody ProposeForm f) {
        String no = additional.propose(admin, f.claimNo(), f.claimItemSeq(), f.reasonCode(), f.amount(), f.memo());
        return Map.of("refundNo", no, "message", "추가 환불 " + no + "를 만들었어요. 다른 관리자가 승인하면 환불돼요");
    }

    @PostMapping("/api/admin/additional-refunds/{refundNo}/approve")
    public AdminPaymentCancelService.CancelResult approve(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String refundNo) {
        return additional.approve(admin, refundNo);
    }

    public record RejectForm(String reason) {
    }

    @PostMapping("/api/admin/additional-refunds/{refundNo}/reject")
    public Map<String, String> reject(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String refundNo, @RequestBody RejectForm f) {
        additional.reject(admin, refundNo, f.reason());
        return Map.of("message", "추가 환불을 반려했어요");
    }

    // ---------------------------------------------------------------- 판매 후 품절

    @GetMapping("/api/admin/sold-out-cancel")
    public List<SoldOutCancelService.Candidate> preview(@AuthenticationPrincipal ActiveAdmin admin, @RequestParam String sku) {
        return soldOut.preview(admin, sku);
    }

    public record SoldOutForm(String skuCode, int count, String reason) {
    }

    @PostMapping("/api/admin/sold-out-cancel")
    public SoldOutCancelService.SoldOutResult cancel(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody SoldOutForm f) {
        return soldOut.cancel(admin, f.skuCode(), f.count(), f.reason());
    }

    // ---------------------------------------------------------------- 신청 없는 반품

    @GetMapping("/api/admin/unrequested-returns")
    public List<AdminReturnService.Unrequested> unrequested(@AuthenticationPrincipal ActiveAdmin admin) {
        return returns.unrequested(admin);
    }

    public record RegisterForm(String carrierCode, String trackingNo) {
    }

    @PostMapping("/api/admin/unrequested-returns")
    public Map<String, String> register(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody RegisterForm f) {
        String no = returns.registerUnrequested(admin, f.carrierCode(), f.trackingNo());
        return Map.of("returnShipmentNo", no, "message", "신청 없는 반품 " + no + "를 등록했어요. 주문을 찾으면 연결해 주세요");
    }

    public record LinkForm(String orderNo, List<Integer> seqs, String memo) {
    }

    @PostMapping("/api/admin/unrequested-returns/{returnShipmentNo}/link")
    public Map<String, String> link(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String returnShipmentNo, @RequestBody LinkForm f) {
        String claimNo = returns.linkUnrequested(admin, returnShipmentNo, f.orderNo(), f.seqs(), f.memo());
        return Map.of("claimNo", claimNo, "message", "주문에 연결하고 반품 클레임 " + claimNo + "를 만들었어요(도착 처리까지). 반품 화면에서 검수·판정해 주세요");
    }
}
