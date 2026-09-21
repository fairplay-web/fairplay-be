package com.fairplay.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

public abstract class PostgresIntegrationTest {
    private static final String EXTERNAL_URL = requiredEnvironment("FAIRPLAY_TEST_DB_URL");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> EXTERNAL_URL);
        registry.add("spring.datasource.username", () -> System.getenv()
                .getOrDefault("FAIRPLAY_TEST_DB_USERNAME", "fairplay_test"));
        registry.add("spring.datasource.password", () -> System.getenv()
                .getOrDefault("FAIRPLAY_TEST_DB_PASSWORD", ""));
        registry.add("app.google.client-id", () -> "test-client");
        registry.add("app.google.client-secret", () -> "test-secret");
        registry.add("app.google.redirect-uri", () -> "http://localhost:3000");
        registry.add("server.servlet.session.cookie.secure", () -> "false");
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " 환경변수로 별도 로컬 PostgreSQL 테스트 DB를 설정해주세요.");
        }
        return value;
    }
}
