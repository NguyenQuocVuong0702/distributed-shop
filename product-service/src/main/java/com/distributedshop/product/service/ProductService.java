package com.distributedshop.product.service;

import com.distributedshop.product.dto.*;
import com.distributedshop.product.dto.ErrorResponse.Detail;
import com.distributedshop.product.entity.Product;
import com.distributedshop.product.exception.ApiException;
import com.distributedshop.product.repository.ProductRepository;
import java.time.Clock;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class ProductService {
    private final ProductRepository repository;
    private final Clock clock;
    public ProductService(ProductRepository repository, Clock clock) { this.repository = repository; this.clock = clock; }
    public ApiResponse<List<ProductResponse>> list(int page, int size) {
        var result = repository.findByStatus("ACTIVE", PageRequest.of(page, size, Sort.by("productId").ascending()));
        return new ApiResponse<>(result.map(ProductResponse::from).getContent(),
                new ApiResponse.PageMeta(page, size, result.getTotalElements(), result.getTotalPages()));
    }
    public ProductResponse detail(UUID id) {
        return repository.findByProductIdAndStatus(id, "ACTIVE").map(ProductResponse::from)
                .orElseThrow(ProductService::notFound);
    }
    public PriceQuoteResponse quote(PriceQuoteRequest request) {
        Set<UUID> ids = new LinkedHashSet<>();
        for (int index = 0; index < request.items().size(); index++) {
            if (!ids.add(UuidValue.parse(request.items().get(index).productId()))) {
                throw new ApiException(400, "VALIDATION_ERROR", "Không được lặp productId trong items.",
                        List.of(new Detail("items[" + index + "].productId", "DUPLICATE_PRODUCT_ID", "Sản phẩm bị lặp.")));
            }
        }
        Map<UUID, Product> snapshot = repository.findSnapshot(ids).stream()
                .collect(Collectors.toMap(Product::getProductId, Function.identity()));
        if (snapshot.size() != ids.size()) throw notFound();
        if (snapshot.values().stream().anyMatch(p -> !"ACTIVE".equals(p.getStatus()))) {
            throw new ApiException(422, "PRODUCT_INACTIVE", "Sản phẩm đã ngừng bán.");
        }
        long total = 0;
        List<PriceQuoteResponse.Line> lines = new ArrayList<>();
        for (var item : request.items()) {
            Product product = snapshot.get(UuidValue.parse(item.productId()));
            long amount = Money.lineAmount(product.getUnitPrice(), item.quantity());
            total = Money.add(total, amount);
            lines.add(new PriceQuoteResponse.Line(item.productId(), product.getName(), item.quantity(),
                    product.getUnitPrice(), amount, product.getPriceVersion()));
        }
        return new PriceQuoteResponse(List.copyOf(lines), "VND", total, UtcTimestamp.format(clock.instant()));
    }
    private static ApiException notFound() { return new ApiException(404, "PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm."); }
}
