package com.distributedshop.inventory.config;

import com.distributedshop.inventory.exception.ApiException;
import com.distributedshop.inventory.security.*;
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
    SecurityFilterChain securityFilterChain(HttpSecurity http, TokenRegistry tokens, ErrorWriter errors) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable).formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable).logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness").permitAll()
                        .requestMatchers(HttpMethod.POST, "/internal/v1/inventory/availability", "/internal/v1/inventory/reservations",
                                "/internal/v1/inventory/reservations/*/confirm", "/internal/v1/inventory/reservations/*/returns",
                                "/internal/v1/inventory/reservations/by-order/*/release").hasAuthority("service:order")
                        .requestMatchers(HttpMethod.GET, "/internal/v1/inventory/reservations/*",
                                "/internal/v1/inventory/reservations/by-order/*").hasAuthority("service:order")
                        .anyRequest().denyAll())
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) -> errors.write(req, res,
                                new ApiException(401, "UNAUTHENTICATED", "Yêu cầu bearer token hợp lệ.")))
                        .accessDeniedHandler((req, res, ex) -> errors.write(req, res,
                                new ApiException(403, "FORBIDDEN", "Principal không có quyền truy cập."))))
                .addFilterBefore(new BearerTokenFilter(tokens, errors), UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(new CorrelationFilter(errors), BearerTokenFilter.class);
        return http.build();
    }
}
