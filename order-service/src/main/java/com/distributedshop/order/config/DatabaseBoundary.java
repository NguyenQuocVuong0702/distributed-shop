package com.distributedshop.order.config;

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
            if (!"order_user".equals(username)
                    || !url.matches("^jdbc:mysql://[^/]+/order_db(?:\\?.*)?$")) {
                throw new IllegalStateException("Order Service chỉ được dùng order_user và order_db.");
            }
        };
    }

    @Bean
    ApplicationRunner verifyPrimary(JdbcTemplate jdbc) {
        return args -> {
            if (!"order_db".equals(jdbc.queryForObject("SELECT DATABASE()", String.class))
                    || !jdbc.queryForObject("SELECT CURRENT_USER()", String.class).startsWith("order_user@")
                    || jdbc.queryForObject("SELECT @@global.read_only", Integer.class) != 0) {
                throw new IllegalStateException("Order Service yêu cầu database primary và tài khoản riêng.");
            }
        };
    }
}
