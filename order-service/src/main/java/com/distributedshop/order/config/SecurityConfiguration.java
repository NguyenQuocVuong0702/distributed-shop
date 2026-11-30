package com.distributedshop.order.config;

import com.distributedshop.order.exception.ApiException;
import com.distributedshop.order.security.*;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration(proxyBeanMethods = false)
public class SecurityConfiguration {
    @Bean
    org.springframework.security.core.userdetails.UserDetailsService noPasswordLogin() {
        return username -> { throw new org.springframework.security.core.userdetails.UsernameNotFoundException("Password login disabled"); };
    }
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, TokenRegistry tokens, ErrorWriter errors,
            @org.springframework.beans.factory.annotation.Value("${FRONTEND_ORIGIN:http://localhost:3000}") String origin) throws Exception {
        java.net.URI configuredOrigin = java.net.URI.create(origin);
        if (configuredOrigin.getHost() == null || !java.util.Set.of("http", "https").contains(configuredOrigin.getScheme())
                || !configuredOrigin.getRawPath().isEmpty() || configuredOrigin.getUserInfo() != null
                || configuredOrigin.getQuery() != null || configuredOrigin.getFragment() != null) {
            throw new IllegalStateException("FRONTEND_ORIGIN phải là một origin http/https chính xác, không wildcard.");
        }
        var cors = new org.springframework.web.cors.CorsConfiguration();
        cors.setAllowedOrigins(java.util.List.of(origin));
        cors.setAllowedMethods(java.util.List.of("GET", "POST"));
        cors.setAllowedHeaders(java.util.List.of("Authorization", "Content-Type", "Idempotency-Key", "X-Correlation-ID"));
        cors.setExposedHeaders(java.util.List.of("Location", "X-Correlation-ID", "Idempotency-Replayed", "Retry-After"));
        cors.setAllowCredentials(false);
        var source = new org.springframework.web.cors.UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/orders", cors);
        source.registerCorsConfiguration("/api/v1/orders/**", cors);
        var corsFilter = new org.springframework.web.filter.CorsFilter(source);
        corsFilter.setCorsProcessor(new org.springframework.web.cors.DefaultCorsProcessor() {
            @Override public boolean processRequest(org.springframework.web.cors.CorsConfiguration configuration,
                    jakarta.servlet.http.HttpServletRequest request, jakarta.servlet.http.HttpServletResponse response) throws java.io.IOException {
                if (configuration == null && org.springframework.web.cors.CorsUtils.isPreFlightRequest(request)) {
                    errors.writeCorsRejection(response);
                    return false;
                }
                return super.processRequest(configuration, request, response);
            }
            @Override protected void rejectRequest(org.springframework.http.server.ServerHttpResponse response) throws java.io.IOException {
                if (response instanceof org.springframework.http.server.ServletServerHttpResponse servlet) {
                    errors.writeCorsRejection(servlet.getServletResponse());
                } else {
                    super.rejectRequest(response);
                }
            }
        });
        http.csrf(AbstractHttpConfigurer::disable).formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable).logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/orders", "/api/v1/orders/*").hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/orders", "/api/v1/orders/*/cancellations").hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.GET, "/internal/v1/orders/*/payment-context").hasAuthority("service:payment")
                        .requestMatchers(HttpMethod.POST, "/internal/v1/orders/*/payment-results").hasAuthority("service:payment")
                        .anyRequest().denyAll())
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) -> errors.write(req, res,
                                new ApiException(401, "UNAUTHENTICATED", "Yêu cầu bearer token hợp lệ.")))
                        .accessDeniedHandler((req, res, ex) -> errors.write(req, res,
                                new ApiException(403, "FORBIDDEN", "Principal không có quyền truy cập."))))
                .addFilterBefore(new BearerTokenFilter(tokens, errors), UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(corsFilter, BearerTokenFilter.class)
                .addFilterBefore(new CorrelationFilter(errors), org.springframework.web.filter.CorsFilter.class);
        return http.build();
    }
}
