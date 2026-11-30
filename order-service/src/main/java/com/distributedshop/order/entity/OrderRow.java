package com.distributedshop.order.entity;

import jakarta.persistence.*;

@Entity
@Table(name = "orders")
public class OrderRow {
    @Id @Column(name = "order_id", columnDefinition = "char(36)") private String orderId;
    @Column(name = "total_amount", nullable = false) private long totalAmount;
    @Column(nullable = false) private long version;
    protected OrderRow() { }
}
