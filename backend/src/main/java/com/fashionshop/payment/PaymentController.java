package com.fashionshop.payment;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.customer.CustomerAuthFilter.CustomerPrincipal;
import com.fashionshop.customer.CustomerSessionService;
import com.fashionshop.payment.PaymentService.Outcome;
import com.fashionshop.payment.PaymentService.Started;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 결제 API (회원만).
 * - POST /api/orders/{orderNo}/payment : 결제창 열기 직전 (결제 1행)
 * - POST /api/payments/confirm : 토스 성공 주소로 돌아온 화면이 paymentKey·orderId·amount를 보내요 → 승인
 * - POST /api/payments/fail : 실패 주소로 돌아왔거나 결제창을 닫았을 때
 * - GET /api/payments/{pgOrderNo}/status : "확인 중" 화면이 몇 초마다 물어봐요
 */
@RestController
public class PaymentController {

    private final PaymentService payments;
    private final CryptoService crypto;

    public PaymentController(PaymentService payments, CryptoService crypto) {
        this.payments = payments;
        this.crypto = crypto;
    }

    public record StartRequest(String method, boolean termsAgreed) {
    }

    @PostMapping("/api/orders/{orderNo}/payment")
    public Started start(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String orderNo, @RequestBody StartRequest req,
                         HttpServletRequest http) {
        String ip = http.getRemoteAddr();
        return payments.start(me.memberId(), orderNo, req.method(), req.termsAgreed(), CustomerSessionService.maskIp(ip),
                ip == null ? null : crypto.hash("ip:" + ip));
    }

    public record ConfirmRequest(String paymentKey, String orderId, long amount) {
    }

    @PostMapping("/api/payments/confirm")
    public Outcome confirm(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody ConfirmRequest req) {
        Outcome out = payments.confirm(me.memberId(), req.paymentKey(), req.orderId(), req.amount());
        payments.dispatchNotices("CUSTOMER:" + me.memberId());   // 주문 완료 메일 (실패해도 결제 결과는 그대로)
        return out;
    }

    public record FailRequest(String orderId, String code, String message) {
    }

    @PostMapping("/api/payments/fail")
    public Outcome fail(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody FailRequest req) {
        return payments.fail(me.memberId(), req.orderId(), req.code(), req.message());
    }

    @GetMapping("/api/payments/{pgOrderNo}/status")
    public Outcome status(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String pgOrderNo) {
        return payments.status(me.memberId(), pgOrderNo);
    }
}
