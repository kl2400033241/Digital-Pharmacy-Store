package com.zingzing.pharmacy.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "app")
public record AppProperties(Security security, Seed seed) {

    public record Security(String jwtSecret, long jwtExpirationMinutes, List<String> corsAllowedOrigins) {
    }

    public record Seed(boolean enabled, String adminEmail, String adminPassword,
                       String userEmail, String userPassword) {
    }
}
