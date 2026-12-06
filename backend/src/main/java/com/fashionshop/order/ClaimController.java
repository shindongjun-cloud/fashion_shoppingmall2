package com.fashionshop.order;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.customer.CustomerAuthFilter.CustomerPrincipal;
import com.fashionshop.order.AdminOrderService.Page;
import com.fashionshop.order.AdminOrderService.Search;
import com.fashionshop.order.AdminPaymentCancelService.CancelResult;
import com.fashionshop.order.AdminReturnService.ProcessResult;
import com.fashionshop.order.AdminReturnService.ReturnDetail;
import com.fashionshop.order.AdminReturnService.ReturnRow;
import com.fashionshop.order.AdminReturnService.StageCount;
import com.fashionshop.order.ClaimService.ClaimForm;
import com.fashionshop.order.ClaimService.ClaimInfo;
import com.fashionshop.order.ClaimService.ClaimRequest;
import com.fashionshop.order.ClaimService.Quote;
import com.fashionshop.order.ClaimService.Requested;

import tools.jackson.databind.json.JsonMapper;

/** 클레임 API: 고객(취소·교환·반품 신청·철회)과 관리자(반품·교환 관리) */
@RestController
public class ClaimController {

    private final ClaimService claims;
    private final AdminReturnService returns;
    private final JsonMapper json;

    public ClaimController(ClaimService claims, AdminReturnService returns, JsonMapper json) {
        this.json = json;
        this.claims = claims;
        this.returns = returns;
    }

    // ================================================================ 고객

    @GetMapping("/api/orders/{orderNo}/claim-form")
    public ClaimForm form(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String orderNo) {
        return claims.form(me.memberId(), orderNo);
    }

    @PostMapping("/api/orders/{orderNo}/claims/quote")
    public Quote quote(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String orderNo, @RequestBody ClaimRequest req) {
        return claims.quote(me.memberId(), orderNo, req);
    }

    /** 교환·반품 신청: form = 신청 내용(JSON 문자열), photos = 증빙 사진(최대 5장) */
    @PostMapping(value = "/api/orders/{orderNo}/claims", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Requested request(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String orderNo, @RequestParam("form") String form,
                             @RequestPart(name = "photos", required = false) List<MultipartFile> photos) throws IOException {
        ClaimRequest req;
        try {
            req = json.readValue(form, ClaimRequest.class);
        } catch (RuntimeException e) {
            throw new BusinessRuleException("신청 내용을 읽지 못했어요");
        }
        List<byte[]> bytes = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (photos != null) {
            for (MultipartFile f : photos) {
                if (f.isEmpty()) continue;
                if (f.getSize() > AdminShippingService.MAX_PHOTO_BYTES) throw new BusinessRuleException("사진은 10MB까지 올릴 수 있어요");
                bytes.add(f.getBytes());
                names.add(f.getOriginalFilename());
            }
        }
        return claims.request(me.memberId(), orderNo, req, bytes, names);
    }

    @GetMapping("/api/orders/{orderNo}/claims")
    public List<ClaimInfo> myClaims(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String orderNo) {
        return claims.myClaims(me.memberId(), orderNo);
    }

    @PostMapping("/api/claims/{claimNo}/withdraw")
    public void withdraw(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String claimNo) {
        claims.withdraw(me.memberId(), claimNo);
    }

    /** 출고 전 취소 예상 금액 */
    @PostMapping("/api/orders/{orderNo}/cancel/quote")
    public ClaimService.Quote cancelQuote(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String orderNo, @RequestBody ClaimService.CancelForm form) {
        return claims.cancelQuote(me.memberId(), orderNo, form);
    }

    /** 출고 전 취소 (결제 완료 상품만, 일부도 돼요) */
    @PostMapping("/api/orders/{orderNo}/cancel")
    public CancelResult cancel(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String orderNo, @RequestBody ClaimService.CancelForm form) {
        return claims.cancel(me.memberId(), orderNo, form);
    }

    // ================================================================ 관리자: 반품·교환 관리

    @GetMapping("/api/admin/returns")
    public Page<ReturnRow> list(@AuthenticationPrincipal ActiveAdmin admin, @RequestParam(defaultValue = "RETURN") String action,
            @RequestParam(defaultValue = "ALL") String stage,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "") String keyword,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return returns.list(admin, action, stage, new Search(from, to, "ANY", keyword, "", page, size));
    }

    @GetMapping("/api/admin/returns/counts")
    public List<StageCount> counts(@AuthenticationPrincipal ActiveAdmin admin, @RequestParam(defaultValue = "RETURN") String action) {
        return returns.counts(admin, action);
    }

    @GetMapping("/api/admin/returns/{claimNo}")
    public ReturnDetail detail(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String claimNo) {
        return returns.detail(admin, claimNo);
    }

    @GetMapping("/api/admin/returns/{claimNo}/attachments/{seq}")
    public ResponseEntity<byte[]> attachment(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String claimNo, @PathVariable int seq) {
        return image(returns.attachment(admin, claimNo, seq));
    }

    public record TrackingRequest(String trackingNo) {
    }

    public record ReasonRequest(String reason) {
    }

    public record JudgeRequest(String decision, String reasonCode, String memo) {
    }

    public record ShipmentNo(String shipmentNo) {
    }

    @PostMapping("/api/admin/returns/{claimNo}/pickup")
    public void pickup(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String claimNo, @RequestBody TrackingRequest req) {
        returns.registerPickup(admin, claimNo, req.trackingNo());
    }

    @PostMapping("/api/admin/returns/{claimNo}/pickup-failed")
    public void pickupFailed(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String claimNo, @RequestBody ReasonRequest req) {
        returns.pickupFailed(admin, claimNo, req.reason());
    }

    @PostMapping("/api/admin/returns/{claimNo}/picked-up")
    public void pickedUp(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String claimNo) {
        returns.pickedUp(admin, claimNo);
    }

    @PostMapping("/api/admin/returns/{claimNo}/arrive")
    public void arrive(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String claimNo) {
        returns.arrive(admin, claimNo);
    }

    @PostMapping(value = "/api/admin/returns/{claimNo}/items/{seq}/inspect", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public void inspect(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String claimNo, @PathVariable int seq,
                        @RequestParam String result, @RequestParam(required = false) String memo,
                        @RequestPart(required = false) MultipartFile photo) throws IOException {
        byte[] b = photo == null || photo.isEmpty() ? null : photo.getBytes();
        returns.inspect(admin, claimNo, seq, result, memo, b, photo == null ? null : photo.getOriginalFilename());
    }

    @PostMapping("/api/admin/returns/{claimNo}/items/{seq}/judge")
    public void judge(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String claimNo, @PathVariable int seq, @RequestBody JudgeRequest req) {
        returns.judge(admin, claimNo, seq, req.decision(), req.reasonCode(), req.memo());
    }

    @PostMapping("/api/admin/returns/{claimNo}/process")
    public ProcessResult process(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String claimNo) {
        return returns.process(admin, claimNo);
    }

    @PostMapping("/api/admin/returns/{claimNo}/send-back")
    public ShipmentNo sendBack(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String claimNo) {
        return new ShipmentNo(returns.sendBack(admin, claimNo));
    }

    @PostMapping("/api/admin/returns/{claimNo}/withdraw")
    public void adminWithdraw(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String claimNo, @RequestBody ReasonRequest req) {
        returns.withdraw(admin, claimNo, req.reason());
    }

    static ResponseEntity<byte[]> image(byte[] b) {
        String ext = AdminShippingService.imageExt(b);
        MediaType type = switch (ext) {
            case "png" -> MediaType.IMAGE_PNG;
            case "webp" -> MediaType.parseMediaType("image/webp");
            default -> MediaType.IMAGE_JPEG;
        };
        return ResponseEntity.ok().contentType(type).cacheControl(CacheControl.noStore()).body(b);
    }
}
