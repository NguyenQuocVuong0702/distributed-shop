package com.distributedshop.inventory.security;

import com.distributedshop.inventory.dto.UuidValue;
import com.distributedshop.inventory.exception.ApiException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

public class CorrelationFilter extends OncePerRequestFilter {
    public static final String ATTRIBUTE = CorrelationFilter.class.getName() + ".id";
    private final ErrorWriter errors;
    public CorrelationFilter(ErrorWriter errors) { this.errors = errors; }
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        var headers = Collections.list(request.getHeaders("X-Correlation-ID"));
        boolean invalid = headers.size() > 1 || (!headers.isEmpty() && !headers.getFirst().matches(UuidValue.PATTERN));
        String id = headers.isEmpty() || invalid ? UUID.randomUUID().toString() : headers.getFirst();
        request.setAttribute(ATTRIBUTE, id);
        response.setHeader("X-Correlation-ID", id);
        MDC.put("correlationId", id);
        try {
            if (invalid) errors.write(request, response, new ApiException(400, "INVALID_HEADER", "X-Correlation-ID không hợp lệ."));
            else chain.doFilter(request, response);
        } finally { MDC.remove("correlationId"); }
    }
}
