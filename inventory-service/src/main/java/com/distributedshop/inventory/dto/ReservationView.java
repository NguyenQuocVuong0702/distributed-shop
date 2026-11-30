package com.distributedshop.inventory.dto;

import java.util.List;
import com.distributedshop.inventory.dto.InventoryRequests.Item;

public record ReservationView(String reservationId, String orderId, String status, List<Item> items,
        String expiresAt, String failureCode, String createdAt, String updatedAt, long version) { }
