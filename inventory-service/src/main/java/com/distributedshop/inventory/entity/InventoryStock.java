package com.distributedshop.inventory.entity;

import jakarta.persistence.*;

@Entity
@Table(name = "inventory_stock")
public class InventoryStock {
    @Id @Column(name = "product_id", columnDefinition = "char(36)") private String productId;
    @Column(name = "on_hand_quantity", nullable = false) private int onHandQuantity;
    @Column(name = "reserved_quantity", nullable = false) private int reservedQuantity;
    @Column(nullable = false) private long version;
    protected InventoryStock() { }
}
