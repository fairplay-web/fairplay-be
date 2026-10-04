package com.fairplay.deliverable;

import com.fairplay.FairplayApplication;
import com.fairplay.deliverable.storage.FileCleanupService;
import com.fairplay.deliverable.storage.LocalFileStore;
import java.nio.file.Files;
import java.sql.DriverManager;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class FileCleanupRestartTest {
    @Test @DisplayName("서버 종료 후 재시작한 자동 worker가 영속 정리 작업을 복구하고 파일·기록을 제거한다")
    void restartsAndCleansDurableJob() throws Exception {
        String baseUrl = System.getenv("FAIRPLAY_TEST_DB_URL");
        String user = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_USERNAME", "fairplay_test");
        String password = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_PASSWORD", "");
        String schema = "cleanup_restart_"+UUID.randomUUID().toString().replace("-", "");
        var root = Files.createTempDirectory("fairplay-restart-test-");
        try (var c=DriverManager.getConnection(baseUrl,user,password); var sql=c.createStatement()) { sql.execute("CREATE SCHEMA "+schema); }
        String url = baseUrl+(baseUrl.contains("?") ? "&" : "?")+"currentSchema="+schema;
        String key = "originals/"+UUID.randomUUID();
        String[] args = {"--server.port=0", "--spring.datasource.url="+url, "--spring.datasource.username="+user,
                "--spring.datasource.password="+password, "--spring.flyway.default-schema="+schema,
                "--app.google.client-id=test-client", "--app.google.client-secret=test-secret",
                "--app.google.redirect-uri=http://localhost:3000", "--app.deliverables.storage-root="+root,
                "--logging.level.root=WARN", "--spring.main.banner-mode=off"};
        try {
            try(ConfigurableApplicationContext first = new SpringApplicationBuilder(FairplayApplication.class).run(args)) {
                first.getBean(FileCleanupService.class).reservePreparedFileCleanup(key);
                first.getBean(LocalFileStore.class).write(key, "준비 파일".getBytes());
                first.getBean(JdbcTemplate.class).update("UPDATE file_cleanup_jobs SET not_before=now()-interval '1 second'");
                assertThat(Files.exists(root.resolve(key))).isTrue();
            }
            try(ConfigurableApplicationContext restarted = new SpringApplicationBuilder(FairplayApplication.class).run(args)) {
                JdbcTemplate jdbc = restarted.getBean(JdbcTemplate.class);
                await().atMost(15, TimeUnit.SECONDS).untilAsserted(() -> {
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM file_cleanup_jobs", Integer.class)).isZero();
                    assertThat(Files.exists(root.resolve(key))).isFalse();
                });
            }
        } finally {
            try (var c=DriverManager.getConnection(baseUrl,user,password); var sql=c.createStatement()) { sql.execute("DROP SCHEMA "+schema+" CASCADE"); }
            try(var paths=Files.walk(root)) { for(var p:paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p); }
        }
    }
}
