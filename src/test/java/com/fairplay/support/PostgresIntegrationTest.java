package com.fairplay.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

public abstract class PostgresIntegrationTest {
    private static final String EXTERNAL_URL = System.getenv("FAIRPLAY_TEST_DB_URL");
    private static final PostgreSQLContainer<?> POSTGRES;

    static {
        if (EXTERNAL_URL == null || EXTERNAL_URL.isBlank()) {
            POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
            POSTGRES.start();
        } else {
            POSTGRES = null;
        }
    }

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES == null ? EXTERNAL_URL : POSTGRES.getJdbcUrl());
        registry.add("spring.datasource.username", () -> POSTGRES == null
                ? System.getenv().getOrDefault("FAIRPLAY_TEST_DB_USERNAME", "fairplay_test") : POSTGRES.getUsername());
        registry.add("spring.datasource.password", () -> POSTGRES == null
                ? System.getenv().getOrDefault("FAIRPLAY_TEST_DB_PASSWORD", "") : POSTGRES.getPassword());
        registry.add("app.google.client-id", () -> "test-client");
        registry.add("app.google.client-secret", () -> "test-secret");
        registry.add("app.google.redirect-uri", () -> "http://localhost:3000");
        registry.add("server.servlet.session.cookie.secure", () -> "false");
    }
}
