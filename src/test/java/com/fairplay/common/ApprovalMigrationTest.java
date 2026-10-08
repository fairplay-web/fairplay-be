package com.fairplay.common;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApprovalMigrationTest {
    @Test @DisplayName("V11은 기존 작업·배분·산출물을 보존하고 단일 PENDING·자기 처리 금지·예약 유일성을 보장한다")
    void preservesExistingDataAndEnforcesApprovalConstraints() throws Exception {
        String url = System.getenv("FAIRPLAY_TEST_DB_URL");
        String username = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_USERNAME", "fairplay_test");
        String password = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_PASSWORD", "");
        String schema = "approval_migration_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = DriverManager.getConnection(url, username, password)) {
            Flyway.configure().dataSource(url, username, password).schemas(schema).defaultSchema(schema).target("10").load().migrate();
            try (var sql = connection.createStatement()) {
                sql.execute("SET search_path TO " + schema);
                sql.execute("""
                        INSERT INTO users VALUES
                          ('11111111-1111-4111-8111-111111111111', 'leader', 'leader@example.com', '리더', now(), now(), now()),
                          ('22222222-2222-4222-8222-222222222222', 'member', 'member@example.com', '팀원', now(), now(), now());
                        INSERT INTO spaces (id, manager_id, name, start_at, end_at, created_at, updated_at)
                          VALUES (1, '11111111-1111-4111-8111-111111111111', '공간', now(), now(), now(), now());
                        INSERT INTO teams VALUES (1, 1, '팀', '11111111-1111-4111-8111-111111111111', NULL, now());
                        INSERT INTO tasks (id, team_id, title, description, weight, due_at, status, version,
                                           created_at, updated_at, last_activity_at, completion_reviewer_id)
                          VALUES (1, 1, '기존 작업', '기존 설명', 3, now(), 'IN_PROGRESS', 7, now(), now(), now(),
                                  '11111111-1111-4111-8111-111111111111');
                        INSERT INTO task_assignments VALUES (1, 1, '22222222-2222-4222-8222-222222222222', 100);
                        INSERT INTO deliverables (id, team_id, task_id, author_id, title, category, type, text_or_url, created_at, updated_at)
                          VALUES (1, 1, 1, '22222222-2222-4222-8222-222222222222', '기존 산출물', 'DEVELOPMENT', 'TEXT', '기존 원본', now(), now());
                        """);
            }
            Flyway.configure().dataSource(url, username, password).schemas(schema).defaultSchema(schema).target("11").load().migrate();
            try (var sql = connection.createStatement()) {
                try (var rows = sql.executeQuery("SELECT version, title FROM tasks")) {
                    rows.next();
                    assertThat(rows.getLong(1)).isEqualTo(7);
                    assertThat(rows.getString(2)).isEqualTo("기존 작업");
                }
                try (var rows = sql.executeQuery("SELECT allocation_percent, contribution_description, contribution_updated_at FROM task_assignments")) {
                    rows.next();
                    assertThat(rows.getInt(1)).isEqualTo(100);
                    assertThat(rows.getObject(2)).isNull();
                    assertThat(rows.getObject(3)).isNull();
                }
                try (var rows = sql.executeQuery("SELECT text_or_url FROM deliverables")) {
                    rows.next();
                    assertThat(rows.getString(1)).isEqualTo("기존 원본");
                }
                String pending = """
                        INSERT INTO task_approvals (task_id, requester_id, reviewer_id, reviewer_selection_type, task_version, status, requested_at)
                        VALUES (1, '22222222-2222-4222-8222-222222222222', '11111111-1111-4111-8111-111111111111', 'NON_ASSIGNEE', 7, 'PENDING', now())
                        """;
                sql.executeUpdate(pending);
                assertThatThrownBy(() -> sql.executeUpdate(pending)).isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> sql.executeUpdate("UPDATE task_approvals SET reviewer_id=requester_id"))
                        .isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> sql.executeUpdate("UPDATE task_assignments SET contribution_updated_at=now()"))
                        .isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> sql.executeUpdate("UPDATE task_approvals SET status='REJECTED', reason='짧음', decided_at=now()"))
                        .isInstanceOf(SQLException.class);
                String event = """
                        INSERT INTO outbox_events (approval_id, idempotency_key, event_type, payload_json, created_at, updated_at)
                        SELECT id, 'TASK_APPROVED:' || id, 'TASK_APPROVED', '{}', now(), now() FROM task_approvals
                        """;
                sql.executeUpdate(event);
                assertThatThrownBy(() -> sql.executeUpdate(event)).isInstanceOf(SQLException.class);
                try (var rows = sql.executeQuery("SELECT column_name FROM information_schema.columns WHERE table_schema='" + schema
                        + "' AND table_name='task_approvals'")) {
                    var columns = new java.util.ArrayList<String>();
                    while (rows.next()) columns.add(rows.getString(1));
                    assertThat(columns).doesNotContain("snapshot_json", "message", "file_key", "contribution_description");
                }
            }
        } finally {
            try (Connection connection = DriverManager.getConnection(url, username, password); var sql = connection.createStatement()) {
                sql.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
        }
    }
}
