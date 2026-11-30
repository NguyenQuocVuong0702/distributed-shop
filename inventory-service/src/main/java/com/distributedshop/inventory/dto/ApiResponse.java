package com.distributedshop.inventory.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResponse<T>(T data, PageMeta meta) {
    public static <T> ApiResponse<T> of(T data) { return new ApiResponse<>(data, null); }
    public record PageMeta(int page, int size, long totalElements, int totalPages) { }
}
