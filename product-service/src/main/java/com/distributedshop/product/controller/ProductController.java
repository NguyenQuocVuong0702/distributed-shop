package com.distributedshop.product.controller;

import com.distributedshop.product.dto.*;
import com.distributedshop.product.exception.ApiException;
import com.distributedshop.product.service.ProductService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Set;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;

@RestController
public class ProductController {
    private final ProductService products;
    public ProductController(ProductService products) { this.products = products; }
    @GetMapping("/api/v1/products")
    public ApiResponse<List<ProductResponse>> list(@RequestParam MultiValueMap<String, String> parameters) {
        if (!Set.of("page", "size").containsAll(parameters.keySet())
                || parameters.values().stream().anyMatch(v -> v.size() != 1)) throw invalidPage();
        int page = number(parameters.getFirst("page"), 0);
        int size = number(parameters.getFirst("size"), 20);
        if (size < 1 || size > 100) throw invalidPage();
        return products.list(page, size);
    }
    @GetMapping("/api/v1/products/{productId}")
    public ApiResponse<ProductResponse> detail(@PathVariable String productId) {
        return ApiResponse.of(products.detail(UuidValue.parse(productId)));
    }
    @PostMapping(value = "/internal/v1/products/price-quotes", consumes = "application/json")
    public ApiResponse<PriceQuoteResponse> quote(@Valid @RequestBody PriceQuoteRequest request) {
        return ApiResponse.of(products.quote(request));
    }
    private static int number(String value, int fallback) {
        if (value == null) return fallback;
        if (!value.matches("0|[1-9][0-9]*")) throw invalidPage();
        try { return Integer.parseInt(value); } catch (NumberFormatException e) { throw invalidPage(); }
    }
    private static ApiException invalidPage() { return new ApiException(400, "VALIDATION_ERROR", "Tham số phân trang không hợp lệ."); }
}
