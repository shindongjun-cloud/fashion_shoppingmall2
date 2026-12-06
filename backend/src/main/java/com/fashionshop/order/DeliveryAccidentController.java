package com.fashionshop.order;

import java.util.Map;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.order.DeliveryAccidentService.Accident;
import com.fashionshop.order.DeliveryAccidentService.LostRefund;

/** 배송 사고 API: 분실 확정 → 재발송 / 분실 환불, 반송 확정 (반송 뒤는 반품 관리 화면) */
@RestController
public class DeliveryAccidentController {

    private final DeliveryAccidentService accidents;

    public DeliveryAccidentController(DeliveryAccidentService accidents) {
        this.accidents = accidents;
    }

    public record ReasonRequest(String reason) {
    }

    public record BounceRequest(String bounceReason, String detail) {
    }

    @GetMapping("/api/admin/deliveries/{deliveryNo}/accident")
    public Accident accident(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String deliveryNo) {
        return accidents.accident(admin, deliveryNo);
    }

    @PostMapping("/api/admin/deliveries/{deliveryNo}/lost")
    public void lost(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String deliveryNo, @RequestBody ReasonRequest req) {
        accidents.markLost(admin, deliveryNo, req.reason());
    }

    @PostMapping("/api/admin/deliveries/{deliveryNo}/resend")
    public Map<String, String> resend(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String deliveryNo, @RequestBody ReasonRequest req) {
        return Map.of("shipmentNo", accidents.resend(admin, deliveryNo, req.reason()));
    }

    @PostMapping("/api/admin/deliveries/{deliveryNo}/lost-refund")
    public LostRefund lostRefund(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String deliveryNo, @RequestBody ReasonRequest req) {
        return accidents.lostRefund(admin, deliveryNo, req.reason());
    }

    @PostMapping("/api/admin/deliveries/{deliveryNo}/bounce")
    public Map<String, String> bounce(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String deliveryNo, @RequestBody BounceRequest req) {
        return Map.of("claimNo", accidents.markBounced(admin, deliveryNo, req.bounceReason(), req.detail()));
    }
}
