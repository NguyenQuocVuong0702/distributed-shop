package com.distributedshop.product.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "products")
public class Product {
    @Id @JdbcTypeCode(SqlTypes.CHAR) @Column(name = "product_id", length = 36, nullable = false)
    private UUID productId;
    @Column(nullable = false, length = 200) private String name;
    @Column(length = 2000) private String description;
    @Column(name = "unit_price", nullable = false) private long unitPrice;
    @JdbcTypeCode(SqlTypes.CHAR) @Column(nullable = false, length = 3) private String currency;
    @Column(nullable = false, length = 8) private String status;
    @Column(name = "price_version", nullable = false) private long priceVersion;
    @JdbcTypeCode(SqlTypes.TIMESTAMP) @Column(name = "updated_at", nullable = false, columnDefinition = "datetime(3)")
    private Instant updatedAt;

    protected Product() { }

    public Product(UUID productId, String name, String description, long unitPrice, String currency,
                   String status, long priceVersion, Instant updatedAt) {
        this.productId = productId; this.name = name; this.description = description;
        this.unitPrice = unitPrice; this.currency = currency; this.status = status;
        this.priceVersion = priceVersion; this.updatedAt = updatedAt;
    }

    public UUID getProductId() { return productId; }
    public String getName() { return name; }
    public String getDescription() { return description; }
    public long getUnitPrice() { return unitPrice; }
    public String getCurrency() { return currency; }
    public String getStatus() { return status; }
    public long getPriceVersion() { return priceVersion; }
    public Instant getUpdatedAt() { return updatedAt; }
}
