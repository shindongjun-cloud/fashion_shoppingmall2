package com.fashionshop.product.admin;

import java.math.BigDecimal;
import java.time.LocalDateTime;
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
import com.fashionshop.product.admin.AdminProductService.Masters;
import com.fashionshop.product.admin.AdminProductService.ProductDetail;
import com.fashionshop.product.admin.AdminProductService.ProductForm;
import com.fashionshop.product.admin.AdminProductService.ProductPage;

/** 관리자 상품 관리 API (목록·등록·옵션·사진·실측·고시·가격·판매 상태·분류) */
@RestController
public class AdminProductController {

    private final AdminProductService service;

    public AdminProductController(AdminProductService service) {
        this.service = service;
    }

    @GetMapping("/api/admin/products")
    public ProductPage list(@AuthenticationPrincipal ActiveAdmin admin, @RequestParam(defaultValue = "ALL") String status,
            @RequestParam(defaultValue = "") String keyword, @RequestParam(required = false) Long categoryId,
            @RequestParam(defaultValue = "CREATED_DESC") String sort, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.list(admin, status, keyword, categoryId, sort, page, size);
    }

    @GetMapping("/api/admin/products/masters")
    public Masters masters(@AuthenticationPrincipal ActiveAdmin admin) {
        return service.masters(admin);
    }

    @GetMapping("/api/admin/products/{code}")
    public ProductDetail detail(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code) {
        return service.detail(admin, code);
    }

    public record Created(String productCode) {
    }

    @PostMapping("/api/admin/products")
    public Created create(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody ProductForm form) {
        return new Created(service.create(admin, form));
    }

    @PostMapping("/api/admin/products/{code}")
    public void update(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code, @RequestBody ProductForm form) {
        service.update(admin, code, form);
    }

    public record ColorRequest(long colorId) {
    }

    public record StatusRequest(String status) {
    }

    @PostMapping("/api/admin/products/{code}/colors")
    public void addColor(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code, @RequestBody ColorRequest req) {
        service.addColor(admin, code, req.colorId());
    }

    @PostMapping("/api/admin/products/{code}/colors/{pcId}/status")
    public void colorStatus(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code, @PathVariable long pcId, @RequestBody StatusRequest req) {
        service.setColorStatus(admin, code, pcId, req.status());
    }

    @PostMapping("/api/admin/products/{code}/skus/{skuId}/status")
    public void skuStatus(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code, @PathVariable long skuId, @RequestBody StatusRequest req) {
        service.setSkuStatus(admin, code, skuId, req.status());
    }

    public record MediaRequest(Long productColorId, String url, String alt) {
    }

    @PostMapping("/api/admin/products/{code}/media")
    public void addMedia(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code, @RequestBody MediaRequest req) {
        service.addMedia(admin, code, req.productColorId(), req.url(), req.alt());
    }

    @PostMapping("/api/admin/products/{code}/media/{seq}/delete")
    public void removeMedia(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code, @PathVariable int seq) {
        service.removeMedia(admin, code, seq);
    }

    @PostMapping("/api/admin/products/{code}/measurements")
    public void measurements(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code,
                             @RequestBody Map<String, Map<Long, BigDecimal>> values) {
        service.saveMeasurements(admin, code, values);
    }

    @PostMapping("/api/admin/products/{code}/notices")
    public void notices(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code, @RequestBody Map<Integer, String> values) {
        service.saveNotices(admin, code, values);
    }

    public record PriceRequest(long listPrice, LocalDateTime startAt, String reason) {
    }

    @PostMapping("/api/admin/products/{code}/prices")
    public void draftPrice(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code, @RequestBody PriceRequest req) {
        service.draftPrice(admin, code, req.listPrice(), req.startAt(), req.reason());
    }

    @PostMapping("/api/admin/products/{code}/prices/confirm")
    public void confirmPrice(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code) {
        service.confirmPrice(admin, code);
    }

    @PostMapping("/api/admin/products/{code}/prices/cancel")
    public void cancelPrice(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code) {
        service.cancelPrice(admin, code);
    }

    public record SaleRequest(String action) {
    }

    @PostMapping("/api/admin/products/{code}/sale")
    public void sale(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String code, @RequestBody SaleRequest req) {
        service.setSaleStatus(admin, code, req.action());
    }

    public record CategoryRequest(Long parentId, String code, String name, Integer displayOrder) {
    }

    public record IdResponse(long id) {
    }

    @PostMapping("/api/admin/categories")
    public IdResponse createCategory(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody CategoryRequest req) {
        return new IdResponse(service.createCategory(admin, req.parentId(), req.code(), req.name(), req.displayOrder()));
    }

    @PostMapping("/api/admin/categories/{id}")
    public void renameCategory(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable long id, @RequestBody CategoryRequest req) {
        service.renameCategory(admin, id, req.name(), req.displayOrder());
    }

    public record ColorMaster(String code, String name, String hex) {
    }

    @PostMapping("/api/admin/colors")
    public IdResponse createColor(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody ColorMaster req) {
        return new IdResponse(service.createColor(admin, req.code(), req.name(), req.hex()));
    }

    public record SizeGroupRequest(String name, List<String> sizes) {
    }

    @PostMapping("/api/admin/size-groups")
    public IdResponse createSizeGroup(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody SizeGroupRequest req) {
        return new IdResponse(service.createSizeGroup(admin, req.name(), req.sizes()));
    }
}
