package com.distributedshop.payment.exception;

import com.distributedshop.payment.dto.ErrorResponse;
import com.distributedshop.payment.dto.ErrorResponse.Detail;
import com.distributedshop.payment.security.ErrorWriter;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tools.jackson.databind.exc.UnrecognizedPropertyException;

@RestControllerAdvice
public class ApiExceptionHandler {
    private final ErrorWriter errors;
    public ApiExceptionHandler(ErrorWriter errors) { this.errors = errors; }
    @ExceptionHandler(ApiException.class)
    ResponseEntity<ErrorResponse> domain(ApiException e, HttpServletRequest request) { return response(request, e); }
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> validation(MethodArgumentNotValidException e, HttpServletRequest request) {
        List<Detail> details = e.getBindingResult().getFieldErrors().stream()
                .map(f -> new Detail(f.getField(), "INVALID_VALUE", "Giá trị không hợp lệ.")).toList();
        boolean invalidId = details.stream().anyMatch(d -> d.field().endsWith("Id"));
        return response(request, new ApiException(400, invalidId ? "INVALID_ID" : "VALIDATION_ERROR", "Request không hợp lệ.", details));
    }
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> json(HttpMessageNotReadableException e, HttpServletRequest request) {
        Throwable cause = e;
        while (cause != null) {
            if (cause instanceof UnrecognizedPropertyException) {
                return response(request, new ApiException(400, "UNKNOWN_FIELD", "Request chứa field không được hỗ trợ."));
            }
            cause = cause.getCause();
        }
        return response(request, new ApiException(400, "INVALID_JSON", "JSON không hợp lệ hoặc sai kiểu dữ liệu."));
    }
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ErrorResponse> method(HttpServletRequest r) { return response(r, new ApiException(405, "METHOD_NOT_ALLOWED", "HTTP method không được hỗ trợ.")); }
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ErrorResponse> media(HttpServletRequest r) { return response(r, new ApiException(415, "UNSUPPORTED_MEDIA_TYPE", "Yêu cầu application/json.")); }
    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ErrorResponse> missing(HttpServletRequest r) { return response(r, new ApiException(404, "PAYMENT_NOT_FOUND", "Không tìm thấy tài nguyên.")); }
    @ExceptionHandler({DataAccessException.class, org.springframework.transaction.TransactionException.class})
    ResponseEntity<ErrorResponse> database(HttpServletRequest r) { return response(r, new ApiException(503, "DEPENDENCY_UNAVAILABLE", "Database tạm thời không sẵn sàng.")); }
    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorResponse> unexpected(HttpServletRequest r) { return response(r, new ApiException(500, "INTERNAL_ERROR", "Lỗi xử lý nội bộ.")); }
    private ResponseEntity<ErrorResponse> response(HttpServletRequest r, ApiException e) {
        var body = errors.body(r, e);
        var response = ResponseEntity.status(e.status()).header("X-Correlation-ID", body.error().correlationId());
        if (e.code().equals("REQUEST_IN_PROGRESS")) response.header("Retry-After", "1");
        return response.body(body);
    }
}
