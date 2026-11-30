package com.distributedshop.payment.config;

import com.distributedshop.payment.exception.ApiException;
import com.distributedshop.payment.security.*;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration(proxyBeanMethods=false)
public class SecurityConfiguration {
    @Bean org.springframework.security.core.userdetails.UserDetailsService noPasswordLogin() {
        return username -> { throw new org.springframework.security.core.userdetails.UsernameNotFoundException("Password login disabled"); };
    }
    @Bean SecurityFilterChain security(HttpSecurity http, TokenRegistry tokens, ErrorWriter errors) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable).formLogin(AbstractHttpConfigurer::disable).httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable).requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/readiness", "/actuator/health/liveness").permitAll()
                        .requestMatchers(HttpMethod.POST, "/internal/v1/payments", "/internal/v1/payments/closures", "/internal/v1/payments/*/refunds").hasAuthority("service:order")
                        .requestMatchers(HttpMethod.GET, "/internal/v1/payments/*", "/internal/v1/payments/by-order/*").hasAuthority("service:order")
                        .anyRequest().denyAll())
                .exceptionHandling(e -> e.authenticationEntryPoint((req,res,ex) -> errors.write(req,res,new ApiException(401,"UNAUTHENTICATED","Yêu cầu bearer token hợp lệ.")))
                        .accessDeniedHandler((req,res,ex) -> errors.write(req,res,new ApiException(403,"FORBIDDEN","Principal không có quyền truy cập."))))
                .addFilterBefore(new BearerTokenFilter(tokens,errors),UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(new CorrelationFilter(errors),BearerTokenFilter.class);
        return http.build();
    }
}
