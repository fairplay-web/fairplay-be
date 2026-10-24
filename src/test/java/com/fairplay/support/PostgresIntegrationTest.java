package com.fairplay.support;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

public abstract class PostgresIntegrationTest {
    private static final String EXTERNAL_URL = requiredEnvironment("FAIRPLAY_TEST_DB_URL");

    @Autowired
    private JdbcTemplate cleanupJdbc;

    @BeforeEach
    @AfterEach
    void clearApplicationData() {
        cleanupJdbc.update("DELETE FROM peer_evaluations");
        cleanupJdbc.update("DELETE FROM evaluation_round_participants");
        cleanupJdbc.update("DELETE FROM evaluation_rounds");
        cleanupJdbc.update("DELETE FROM file_cleanup_jobs");
        cleanupJdbc.update("DELETE FROM activity_logs");
        cleanupJdbc.update("DELETE FROM spaces");
        cleanupJdbc.update("DELETE FROM spring_session");
        cleanupJdbc.update("DELETE FROM users");
    }

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> EXTERNAL_URL);
        // Multiple cached test contexts share one local PostgreSQL instance.
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> 4);
        registry.add("spring.datasource.hikari.minimum-idle", () -> 0);
        registry.add("app.deliverables.cleanup-enabled", () -> "false");
        registry.add("app.ai-review.poll-delay", () -> 3600000);
        registry.add("app.rag.poll-delay", () -> 3600000);
        registry.add("app.rag.keyword-poll-delay", () -> 3600000);
        registry.add("spring.datasource.username", () -> System.getenv()
                .getOrDefault("FAIRPLAY_TEST_DB_USERNAME", "fairplay_test"));
        registry.add("spring.datasource.password", () -> System.getenv()
                .getOrDefault("FAIRPLAY_TEST_DB_PASSWORD", ""));
        registry.add("app.auth.frontend-origin", () -> "http://localhost:3000");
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
