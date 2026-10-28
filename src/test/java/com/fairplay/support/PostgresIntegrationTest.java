package com.fairplay.support;

import com.fairplay.evaluation.dto.response.EvaluationRoundResponse;
import com.fairplay.evaluation.service.EvaluationRoundLifecycleWorker;
import com.fairplay.evaluation.service.EvaluationRoundService;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.scheduling.TaskScheduler;

public abstract class PostgresIntegrationTest {
    @Autowired private EvaluationRoundLifecycleWorker scheduledRounds;
    @Autowired private EvaluationRoundService evaluationRounds;

    protected EvaluationRoundResponse processSchedulesAndGetRound(UUID viewerId, Long roundId) {
        scheduledRounds.processScheduledRounds();
        Long spaceId = cleanupJdbc.queryForObject("SELECT space_id FROM evaluation_rounds WHERE id=?", Long.class, roundId);
        return evaluationRounds.list(viewerId, spaceId).stream().filter(round -> round.id().equals(roundId)).findFirst().orElseThrow();
    }

    private static final String EXTERNAL_URL = requiredEnvironment("FAIRPLAY_TEST_DB_URL");

    @Autowired
    private JdbcTemplate cleanupJdbc;

    // 서로 다른 테스트 시계를 쓰는 캐시된 컨텍스트가 공유 DB의 회차를 자동 시작·마감하지 않게 한다.
    // 워커의 업무 계약은 각 테스트에서 실제 메서드를 직접 호출해 검증한다.
    @MockitoBean(name = "taskScheduler")
    private TaskScheduler taskScheduler;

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
