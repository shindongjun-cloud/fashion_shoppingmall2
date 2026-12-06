package com.fashionshop.product.catalog;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.fashionshop.product.catalog.ProductCatalogService.CategoryNode;
import com.fashionshop.product.catalog.ProductCatalogService.Page;
import com.fashionshop.product.catalog.ProductCatalogService.ProductCard;
import com.fashionshop.product.catalog.ProductCatalogService.ProductDetail;

/** 고객용 상품 조회 API (로그인 없이 공개) */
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
                                  @RequestParam(defaultValue = "1") int page) {
        return catalog.list(category == null || category.isBlank() ? null : category, q, sort, page);
    }

    /** 판매 중이 아니거나 없는 상품은 똑같이 404 */
    @GetMapping("/api/products/{productCode}")
    public ProductDetail detail(@PathVariable String productCode) {
        return catalog.detail(productCode)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "상품을 찾을 수 없어요"));
    }
}
