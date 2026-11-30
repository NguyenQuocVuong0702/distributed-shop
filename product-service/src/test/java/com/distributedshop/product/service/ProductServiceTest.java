package com.distributedshop.product.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.distributedshop.product.dto.PriceQuoteRequest;
import com.distributedshop.product.entity.Product;
import com.distributedshop.product.exception.ApiException;
import com.distributedshop.product.repository.ProductRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ProductServiceTest {
    private static final UUID ID = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private final ProductRepository repository = mock(ProductRepository.class);
    private final ProductService service = new ProductService(repository, Clock.fixed(Instant.parse("2026-11-30T03:00:00Z"), ZoneOffset.UTC));
    private PriceQuoteRequest request(PriceQuoteRequest.Item... items) { return new PriceQuoteRequest(List.of(items)); }
    private PriceQuoteRequest.Item item(UUID id, int quantity) { return new PriceQuoteRequest.Item(id.toString(), quantity); }
    private Product product(UUID id, long price, String status) { return new Product(id, "Demo", null, price, "VND", status, 3, Instant.EPOCH); }
    @Test void rejectsDuplicatesBeforeReadingDatabase() {
        assertThatThrownBy(() -> service.quote(request(item(ID, 1), item(ID, 2))))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("VALIDATION_ERROR"));
        verifyNoInteractions(repository);
    }
    @Test void missingProductFailsWholeBatch() {
        when(repository.findSnapshot(any())).thenReturn(List.of());
        assertThatThrownBy(() -> service.quote(request(item(ID, 1)))).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.code()).isEqualTo("PRODUCT_NOT_FOUND"));
    }
    @Test void inactiveProductIsBusinessRejection() {
        when(repository.findSnapshot(any())).thenReturn(List.of(product(ID, 10, "INACTIVE")));
        assertThatThrownBy(() -> service.quote(request(item(ID, 1)))).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.code()).isEqualTo("PRODUCT_INACTIVE"));
    }
    @Test void preservesRequestOrderAndSnapshotPrice() {
        UUID second = UUID.fromString("22222222-2222-4222-8222-222222222223");
        when(repository.findSnapshot(any())).thenReturn(List.of(product(second, 150000, "ACTIVE"), product(ID, 250000, "ACTIVE")));
        var result = service.quote(request(item(ID, 2), item(second, 3)));
        assertThat(result.totalAmount()).isEqualTo(950000);
        assertThat(result.items().getFirst().productId()).isEqualTo(ID.toString());
        assertThat(result.items().getFirst().priceVersion()).isEqualTo(3);
        assertThat(result.pricedAt()).isEqualTo("2026-11-30T03:00:00.000Z");
        verify(repository, times(1)).findSnapshot(any());
    }
    @Test void detectsTotalLimitAcrossLines() {
        UUID second = UUID.fromString("22222222-2222-4222-8222-222222222223");
        when(repository.findSnapshot(any())).thenReturn(List.of(product(ID, Money.MAX_AMOUNT, "ACTIVE"), product(second, 1, "ACTIVE")));
        assertThatThrownBy(() -> service.quote(request(item(ID, 1), item(second, 1))))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("AMOUNT_OUT_OF_RANGE"));
    }
}
