package com.distributedshop.inventory.security;

import com.distributedshop.inventory.exception.ApiException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

public class BearerTokenFilter extends OncePerRequestFilter {
    private final TokenRegistry tokens;
    private final ErrorWriter errors;
    public BearerTokenFilter(TokenRegistry tokens, ErrorWriter errors) { this.tokens = tokens; this.errors = errors; }
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        var headers = Collections.list(request.getHeaders("Authorization"));
        if (headers.isEmpty()) { chain.doFilter(request, response); return; }
        String header = headers.getFirst();
        if (headers.size() != 1 || !header.startsWith("Bearer ") || header.length() > 1024) {
            errors.write(request, response, unauthorized()); return;
        }
        var identity = tokens.authenticate(header.substring(7));
        if (identity == null) { errors.write(request, response, unauthorized()); return; }
        var authentication = new UsernamePasswordAuthenticationToken(identity.principal(), null,
                List.of(new SimpleGrantedAuthority(identity.authority())));
        authentication.setDetails(identity.customerId());
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        chain.doFilter(request, response);
    }
    private static ApiException unauthorized() { return new ApiException(401, "UNAUTHENTICATED", "Thông tin xác thực không hợp lệ."); }
}
