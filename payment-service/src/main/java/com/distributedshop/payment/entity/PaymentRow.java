package com.distributedshop.payment.entity;

import jakarta.persistence.*;

@Entity
@Table(name="payments")
public class PaymentRow {
    @Id @Column(name="payment_id",columnDefinition="char(36)") private String paymentId;
    private Long amount;
    @Column(nullable=false) private long version;
    protected PaymentRow() { }
}
