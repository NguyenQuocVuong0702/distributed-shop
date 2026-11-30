package com.distributedshop.inventory.dto;

import com.distributedshop.inventory.exception.ApiException;
import java.util.UUID;

public final class UuidValue {
    public static final String PATTERN = "^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$";
    private UuidValue() { }
    public static UUID parse(String value) {
        if (value == null || !value.matches(PATTERN)) {
            throw new ApiException(400, "INVALID_ID", "ID phải là UUID v4 lowercase hợp lệ.");
        }
        return UUID.fromString(value);
    }
}
