package com.fashionshop.benefit;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.benefit.AdminPromotionService.ActionRequest;
import com.fashionshop.benefit.AdminPromotionService.ActionResult;
import com.fashionshop.benefit.AdminPromotionService.AddResult;
import com.fashionshop.benefit.AdminPromotionService.ProductsRequest;
import com.fashionshop.benefit.AdminPromotionService.PromotionDetail;
import com.fashionshop.benefit.AdminPromotionService.PromotionForm;
import com.fashionshop.benefit.AdminPromotionService.PromotionRow;

/** 관리자 할인 행사 API (/api/admin/** 는 관리자 로그인 필터가 지켜요) */
@RestController
public class PromotionController {

    private final AdminPromotionService promotions;

    public PromotionController(AdminPromotionService promotions) {
        this.promotions = promotions;
    }

    @GetMapping("/api/admin/promotions")
    public List<PromotionRow> list(@AuthenticationPrincipal ActiveAdmin a) {
        return promotions.list(a);
    }

    @GetMapping("/api/admin/promotions/{code}")
    public PromotionDetail detail(@AuthenticationPrincipal ActiveAdmin a, @PathVariable String code) {
        return promotions.detail(a, code);
    }

    public record CodeResponse(String code) {
    }

    @PostMapping("/api/admin/promotions")
    public CodeResponse create(@AuthenticationPrincipal ActiveAdmin a, @RequestBody PromotionForm f) {
        return new CodeResponse(promotions.create(a, f));
    }

    @PostMapping("/api/admin/promotions/{code}/edit")
    public void update(@AuthenticationPrincipal ActiveAdmin a, @PathVariable String code, @RequestBody PromotionForm f) {
        promotions.update(a, code, f);
    }

    @PostMapping("/api/admin/promotions/{code}/products")
    public AddResult add(@AuthenticationPrincipal ActiveAdmin a, @PathVariable String code, @RequestBody ProductsRequest r) {
        return promotions.addProducts(a, code, r);
    }

    @PostMapping("/api/admin/promotions/{code}/products/{productCode}/remove")
    public void remove(@AuthenticationPrincipal ActiveAdmin a, @PathVariable String code, @PathVariable String productCode) {
        promotions.removeProduct(a, code, productCode);
    }

    @PostMapping("/api/admin/promotions/{code}/status")
    public ActionResult act(@AuthenticationPrincipal ActiveAdmin a, @PathVariable String code, @RequestBody ActionRequest r) {
        return promotions.act(a, code, r);
    }
}
