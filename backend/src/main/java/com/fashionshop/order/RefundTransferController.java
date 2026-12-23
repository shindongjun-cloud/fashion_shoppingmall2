package com.fashionshop.order;

import java.util.List;
import java.util.Map;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.customer.CustomerAuthFilter.CustomerPrincipal;

/** 직접 송금 환불 API: 고객 계좌 입력(회원) + 관리자 목록·승인·송금 기록·실패 환불 전환 */
@RestController
public class RefundTransferController {

    private final RefundTransferService transfers;
    private final OrderNotifier notifier;

    public RefundTransferController(RefundTransferService transfers, OrderNotifier notifier) {
        this.transfers = transfers;
        this.notifier = notifier;
    }

    // ---------------------------------------------------------------- 고객

    @GetMapping("/api/me/refund-accounts")
    public List<RefundTransferService.AccountNeeded> pending(@AuthenticationPrincipal CustomerPrincipal me) {
        return transfers.pendingFor(member(me));
    }

    public record AccountForm(String bankCode, String accountNo, String holder) {
    }

    @PostMapping("/api/me/refund-accounts/{refundNo}")
    public Map<String, String> submit(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String refundNo, @RequestBody AccountForm f) {
        String r = transfers.submitAccount(member(me), refundNo, f.bankCode(), f.accountNo(), f.holder());
        return Map.of("result", r, "message", r.equals("MATCHED")
                ? "계좌를 받았어요. 확인 후 송금해 드릴게요"
                : "예금주가 회원 이름과 달라요. 본인 명의 계좌만 받을 수 있어요");
    }

    // ---------------------------------------------------------------- 관리자

    @GetMapping("/api/admin/refund-transfers")
    public List<RefundTransferService.TransferRow> list(@AuthenticationPrincipal ActiveAdmin admin) {
        return transfers.list(admin);
    }

    @PostMapping("/api/admin/refund-transfers/{refundNo}/approve")
    public Map<String, String> approve(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String refundNo) {
        transfers.approve(admin, refundNo);
        return Map.of("message", "승인했어요. 다른 관리자가 송금한 뒤 이체 번호를 기록해요");
    }

    public record ExecuteForm(String referenceNo) {
    }

    @PostMapping("/api/admin/refund-transfers/{refundNo}/execute")
    public Map<String, String> execute(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String refundNo, @RequestBody ExecuteForm f) {
        transfers.execute(admin, refundNo, f.referenceNo());
        notifier.dispatchPending("ADMIN:" + admin.adminId());   // 환불 완료 알림
        return Map.of("message", "송금을 기록하고 환불을 마쳤어요");
    }

    public record ConvertForm(String reason) {
    }

    @PostMapping("/api/admin/refund-transfers/{refundNo}/convert")
    public Map<String, String> convert(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String refundNo, @RequestBody ConvertForm f) {
        String no = transfers.convertFailed(admin, refundNo, f.reason());
        notifier.dispatchPending("ADMIN:" + admin.adminId());   // 계좌 요청 메일은 거래가 끝난 뒤 바로 보내요
        return Map.of("refundNo", no, "message", "환불 " + no + "를 직접 송금으로 바꾸고 고객에게 계좌를 요청했어요");
    }

    private static long member(CustomerPrincipal me) {
        if (me == null || me.guest()) throw new BusinessRuleException("로그인한 회원만 계좌를 넣을 수 있어요. 비회원 주문은 고객센터로 알려 주세요");
        return me.memberId();
    }
}
