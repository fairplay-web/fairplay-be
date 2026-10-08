package com.fairplay.common;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TaskContractMigrationTest {
    @Test
    @DisplayName("V9은 기존 작업·배분·버전을 보존하고 활동 시각을 기존 수정 시각으로 보정한다")
    void backfillsActivityAndPreservesTaskData() throws Exception {
        String url = System.getenv("FAIRPLAY_TEST_DB_URL");
        String username = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_USERNAME", "fairplay_test");
        String password = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_PASSWORD", "");
        String schema = "migration_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = DriverManager.getConnection(url, username, password)) {
            Flyway.configure().dataSource(url, username, password).schemas(schema).defaultSchema(schema)
                    .target("8").load().migrate();
            try (var sql = connection.createStatement()) {
                sql.execute("SET search_path TO " + schema);
                sql.execute("""
                        INSERT INTO users VALUES ('11111111-1111-4111-8111-111111111111', 'subject', 'user@example.com',
                            '사용자', '2026-10-03T00:00:00Z', '2026-10-03T00:00:00Z', '2026-10-03T00:00:00Z');
                        INSERT INTO spaces (id, manager_id, name, start_at, end_at, created_at, updated_at)
                            VALUES (1, '11111111-1111-4111-8111-111111111111', '공간', '2026-10-01T00:00:00Z',
                                '2026-12-01T00:00:00Z', '2026-10-03T00:00:00Z', '2026-10-03T00:00:00Z');
                        INSERT INTO teams VALUES (1, 1, '팀', '11111111-1111-4111-8111-111111111111', NULL, '2026-10-03T00:00:00Z');
                        INSERT INTO tasks VALUES (1, 1, '작업', '설명', 3, '2026-10-10T18:00:00+09:00', 'IN_PROGRESS', 7,
                            '2026-10-02T00:00:00Z', '2026-10-03T01:00:00Z');
                        INSERT INTO task_assignments VALUES (1, 1, '11111111-1111-4111-8111-111111111111', 100);
                        """);
            }
            Flyway.configure().dataSource(url, username, password).schemas(schema).defaultSchema(schema).target("9").load().migrate();
            try (var sql = connection.createStatement()) {
                try (var row = sql.executeQuery("SELECT version, last_activity_at, updated_at, completion_reviewer_id, due_at FROM tasks")) {
                    row.next();
                    assertThat(row.getLong(1)).isEqualTo(7);
                    assertThat(row.getObject(2)).isEqualTo(row.getObject(3));
                    assertThat(row.getObject(2, OffsetDateTime.class).toInstant())
                            .isEqualTo(OffsetDateTime.parse("2026-10-03T01:00:00Z").toInstant());
                    assertThat(row.getObject(4)).isNull();
                    assertThat(row.getObject(5, OffsetDateTime.class).toInstant())
                            .isEqualTo(OffsetDateTime.parse("2026-10-10T09:00:00Z").toInstant());
                }
                try (var row = sql.executeQuery("SELECT user_id, allocation_percent FROM task_assignments")) {
                    row.next();
                    assertThat(row.getString(1)).isEqualTo("11111111-1111-4111-8111-111111111111");
                    assertThat(row.getInt(2)).isEqualTo(100);
                    assertThat(row.next()).isFalse();
                }
                assertThatThrownBy(() -> sql.executeUpdate("UPDATE tasks SET last_activity_at=NULL WHERE id=1"))
                        .isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> sql.executeUpdate(
                        "UPDATE tasks SET completion_reviewer_id='22222222-2222-4222-8222-222222222222' WHERE id=1"))
                        .isInstanceOf(SQLException.class);
            }
        } finally {
            try (Connection connection = DriverManager.getConnection(url, username, password);
                    var sql = connection.createStatement()) {
                sql.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
        }
    }
}
