package com.fashionshop.payment;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminPermissions;
import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 토스 웹훅 받는 주소 + 관리자 대사 화면 API.
 * 웹훅 주소는 토스 개발자센터에 등록해요: {배포 주소}/api/payments/toss/webhook (실제 운영 전 등록·확인 필요)
 */
@RestController
public class TossWebhookController {

    private final TossWebhookService webhooks;
    private final PaymentReconciler reconciler;

    public TossWebhookController(TossWebhookService webhooks, PaymentReconciler reconciler) {
        this.webhooks = webhooks;
        this.reconciler = reconciler;
    }

    /** 토스가 불러요. 받기만 하면 200 (형식이 틀리면 400) */
    @PostMapping("/api/payments/toss/webhook")
    public ResponseEntity<Map<String, String>> webhook(@RequestBody(required = false) String body) {
        try {
            var r = webhooks.receive(body);
            return ResponseEntity.ok(Map.of("result", r.result()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("result", "BAD_REQUEST"));
        }
    }

    public record Last(PaymentReconciler.Report last, long webhooksToday, long webhooksWaiting, long webhooksFailed) {
    }

    /** 마지막 매일 대사 결과(서버를 켠 뒤 아직 안 돌았으면 null) + 웹훅 처리 현황 */
    @GetMapping("/api/admin/payments/reconcile")
    public Last last(@AuthenticationPrincipal ActiveAdmin admin) {
        require(admin, AdminPermissions.ORDER_VIEW);
        return new Last(reconciler.last(), webhooks.count("created_at >= CURDATE()"),
                webhooks.count("status IN ('WEBHOOK_STATUS.RECEIVED', 'WEBHOOK_STATUS.RETRY_WAIT')"), webhooks.count("status = 'WEBHOOK_STATUS.FAILED'"));
    }

    /** 지금 대사 돌리기 (결제 취소 권한) */
    @PostMapping("/api/admin/payments/reconcile/run")
    public PaymentReconciler.Report run(@AuthenticationPrincipal ActiveAdmin admin) {
        require(admin, AdminPermissions.PAYMENT_CANCEL);
        return reconciler.runDaily();
    }

    private static void require(ActiveAdmin admin, String permission) {
        if (admin == null || !admin.can(permission)) throw new BusinessRuleException("결제 대사는 주문 보기 권한(실행은 결제 취소 권한)이 있어야 해요");
    }
}
