package com.distributedshop.payment.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
public class DatabaseBoundary {
    @Bean
    static BeanFactoryPostProcessor validateDatabaseConfiguration(Environment environment) {
        return factory -> {
            String username = environment.getProperty("spring.datasource.username", "");
            String url = environment.getProperty("spring.datasource.url", "");
            if (!"payment_user".equals(username)
                    || !url.matches("^jdbc:mysql://[^/]+/payment_db(?:\\?.*)?$")) {
                throw new IllegalStateException("Payment Service chỉ được dùng payment_user và payment_db.");
            }
        };
    }

    @Bean
    ApplicationRunner verifyPrimary(JdbcTemplate jdbc) {
        return args -> {
            if (!"payment_db".equals(jdbc.queryForObject("SELECT DATABASE()", String.class))
                    || !jdbc.queryForObject("SELECT CURRENT_USER()", String.class).startsWith("payment_user@")
                    || jdbc.queryForObject("SELECT @@global.read_only", Integer.class) != 0) {
                throw new IllegalStateException("Payment Service yêu cầu database primary và tài khoản riêng.");
            }
        };
    }
}
