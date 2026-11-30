package com.distributedshop.product.repository;

import com.distributedshop.product.entity.Product;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ProductRepository extends JpaRepository<Product, UUID> {
    Page<Product> findByStatus(String status, Pageable pageable);
    Optional<Product> findByProductIdAndStatus(UUID productId, String status);
    @Query("select p from Product p where p.productId in :ids")
    List<Product> findSnapshot(@Param("ids") Collection<UUID> ids);
}
