package com.distributedshop.product.dto;

import java.util.List;

public record ErrorResponse(ErrorBody error) {
    public record ErrorBody(String code, String message, List<Detail> details, String timestamp, String correlationId) { }
    public record Detail(String field, String code, String message) { }
}
