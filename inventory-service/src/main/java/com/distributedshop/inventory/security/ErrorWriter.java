package com.distributedshop.inventory.security;

import com.distributedshop.inventory.dto.ErrorResponse;
import com.distributedshop.inventory.dto.UtcTimestamp;
import com.distributedshop.inventory.exception.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class ErrorWriter {
    private final JsonMapper mapper;
    private final Clock clock;
    public ErrorWriter(JsonMapper mapper, Clock clock) { this.mapper = mapper; this.clock = clock; }
    public ErrorResponse body(HttpServletRequest request, ApiException failure) {
        Object correlation = request.getAttribute(CorrelationFilter.ATTRIBUTE);
        String id = correlation instanceof String s ? s : UUID.randomUUID().toString();
        return new ErrorResponse(new ErrorResponse.ErrorBody(failure.code(), failure.getMessage(), failure.details(),
                UtcTimestamp.format(clock.instant()), id));
    }
    public void write(HttpServletRequest request, HttpServletResponse response, ApiException failure) throws IOException {
        ErrorResponse body = body(request, failure);
        writeBody(response, failure, body);
    }
    public void writeCorsRejection(HttpServletResponse response) throws IOException {
        String id = response.getHeader("X-Correlation-ID");
        if (id == null) id = UUID.randomUUID().toString();
        var failure = new ApiException(403, "FORBIDDEN", "Origin hoặc CORS preflight không được phép.");
        var body = new ErrorResponse(new ErrorResponse.ErrorBody(failure.code(), failure.getMessage(), failure.details(), UtcTimestamp.format(clock.instant()), id));
        writeBody(response, failure, body);
    }
    private void writeBody(HttpServletResponse response, ApiException failure, ErrorResponse body) throws IOException {
        response.setStatus(failure.status());
        response.setHeader("X-Correlation-ID", body.error().correlationId());
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        if (failure.status() == 401) response.setHeader("WWW-Authenticate", "Bearer");
        response.getOutputStream().write(mapper.writeValueAsBytes(body));
    }
}
