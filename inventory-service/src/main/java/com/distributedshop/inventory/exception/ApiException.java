package com.distributedshop.inventory.exception;

import com.distributedshop.inventory.dto.ErrorResponse.Detail;
import java.util.List;

public class ApiException extends RuntimeException {
    private final int status;
    private final String code;
    private final List<Detail> details;
    public ApiException(int status, String code, String message) { this(status, code, message, List.of()); }
    public ApiException(int status, String code, String message, List<Detail> details) {
        super(message); this.status = status; this.code = code; this.details = List.copyOf(details);
    }
    public int status() { return status; }
    public String code() { return code; }
    public List<Detail> details() { return details; }
}
