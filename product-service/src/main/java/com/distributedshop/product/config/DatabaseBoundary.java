package com.distributedshop.product.config;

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
            if (!"product_user".equals(username)
                    || !url.matches("^jdbc:mysql://[^/]+/product_db(?:\\?.*)?$")) {
                throw new IllegalStateException("Product Service chỉ được dùng product_user và product_db.");
            }
        };
    }

    @Bean
    ApplicationRunner verifyPrimary(JdbcTemplate jdbc) {
        return args -> {
            if (!"product_db".equals(jdbc.queryForObject("SELECT DATABASE()", String.class))
                    || !jdbc.queryForObject("SELECT CURRENT_USER()", String.class).startsWith("product_user@")
                    || jdbc.queryForObject("SELECT @@global.read_only", Integer.class) != 0) {
                throw new IllegalStateException("Product Service yêu cầu database primary và tài khoản riêng.");
            }
        };
    }
}
