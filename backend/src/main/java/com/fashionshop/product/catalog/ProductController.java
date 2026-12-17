package com.fashionshop.product.catalog;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.fashionshop.customer.CustomerAuthFilter.CustomerPrincipal;
import com.fashionshop.product.catalog.ProductCatalogService.CategoryNode;
import com.fashionshop.product.catalog.ProductCatalogService.Page;
import com.fashionshop.product.catalog.ProductCatalogService.ProductCard;
import com.fashionshop.product.catalog.ProductCatalogService.ProductDetail;

/** 고객용 상품 조회 API (로그인 없이 공개). 로그인한 회원에게는 "회원만" 할인 행사 가격도 보여 줘요 */
@RestController
public class ProductController {

    private final ProductCatalogService catalog;

    public ProductController(ProductCatalogService catalog) {
        this.catalog = catalog;
    }

    @GetMapping("/api/categories")
    public List<CategoryNode> categories() {
        return catalog.categories();
    }

    /** 예: /api/products?category=OUTER&sort=priceAsc&page=2 */
    @GetMapping("/api/products")
    public Page<ProductCard> list(@RequestParam(required = false) String category,
                                  @RequestParam(required = false) String q,
                                  @RequestParam(defaultValue = "new") String sort,
                                  @RequestParam(defaultValue = "1") int page,
                                  @AuthenticationPrincipal CustomerPrincipal me) {
        return catalog.list(category == null || category.isBlank() ? null : category, q, sort, page, isMember(me));
    }

    /** 판매 중이 아니거나 없는 상품은 똑같이 404 */
    @GetMapping("/api/products/{productCode}")
    public ProductDetail detail(@PathVariable String productCode, @AuthenticationPrincipal CustomerPrincipal me) {
        return catalog.detail(productCode, isMember(me))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "상품을 찾을 수 없어요"));
    }

    /** 비회원 주문 세션(guest)은 회원이 아니에요 */
    static boolean isMember(CustomerPrincipal me) {
        return me != null && !me.guest();
    }
}
