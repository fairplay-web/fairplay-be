package com.fairplay.ai;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiEvaluationStorageMigrationTest {
    @Test @DisplayName("V19는 실행 중 예약·성공 결과·승인별 유일성을 보존하며 불필요한 저장 구조를 제거한다")
    void preservesExecutionAndResults() throws Exception {
        String url = System.getenv("FAIRPLAY_TEST_DB_URL");
        String username = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_USERNAME", "fairplay_test");
        String password = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_PASSWORD", "");
        String schema = "ai_storage_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = DriverManager.getConnection(url, username, password)) {
            Flyway.configure().dataSource(url, username, password).schemas(schema).defaultSchema(schema).target("18").load().migrate();
            try (var sql = connection.createStatement()) {
                sql.execute("SET search_path TO " + schema);
                sql.execute("""
                        INSERT INTO users VALUES
                          ('11111111-1111-4111-8111-111111111111', 'leader', 'leader@example.com', '리더', now(), now(), now()),
                          ('22222222-2222-4222-8222-222222222222', 'member', 'member@example.com', '팀원', now(), now(), now());
                        INSERT INTO spaces (id, manager_id, name, start_at, end_at, created_at, updated_at)
                          VALUES (1, '11111111-1111-4111-8111-111111111111', '공간', now(), now(), now(), now());
                        INSERT INTO teams (id, space_id, name, leader_id, created_at)
                          VALUES (1, 1, '팀', '11111111-1111-4111-8111-111111111111', now());
                        INSERT INTO tasks (id, team_id, title, description, weight, due_at, status,
                                           created_at, updated_at, last_activity_at, completion_reviewer_id)
                          SELECT id, 1, '작업', '설명', 3, now(), 'DONE', now(), now(), now(),
                                 '11111111-1111-4111-8111-111111111111'::uuid FROM generate_series(1,2) id;
                        INSERT INTO task_approvals (id, task_id, requester_id, reviewer_id, reviewer_selection_type,
                                                   task_version, status, requested_at, decided_at)
                          SELECT id, id, '22222222-2222-4222-8222-222222222222'::uuid,
                                 '11111111-1111-4111-8111-111111111111'::uuid, 'NON_ASSIGNEE', 0, 'APPROVED', now(), now()
                          FROM generate_series(1,2) id;
                        INSERT INTO task_ai_evaluations (id, task_id, approval_id, status, score, result_json, input_manifest,
                                                        model, supported_extensions, max_input_bytes, created_at, updated_at)
                          VALUES (1,1,1,'PROCESSING',null,null,'[]','reserved-model','txt',1024,now(),now()),
                                 (2,2,2,'COMPLETED',75,'{"status":"COMPLETED","score":75}','[]','reserved-model','txt',1024,now(),now());
                        INSERT INTO outbox_events (id, approval_id, idempotency_key, event_type, payload_json, status,
                                                   attempts, available_at, lease_token, lease_until, created_at, updated_at)
                          VALUES (1,1,'TASK_APPROVED:1','TASK_APPROVED','{}','PROCESSING',2,
                                  '2026-10-08T00:00:00Z','33333333-3333-4333-8333-333333333333','2026-10-08T00:03:00Z',now(),now()),
                                 (2,2,'TASK_APPROVED:2','TASK_APPROVED','{}','FINISHED',1,now(),null,null,now(),now());
                        INSERT INTO space_ai_policies VALUES (1,'reserved-model','txt',1024,now());
                        INSERT INTO ai_evaluation_attempts (evaluation_id, attempt_number, lease_token, status, created_at)
                          VALUES (1,2,'33333333-3333-4333-8333-333333333333','PROCESSING',now());
                        """);
            }
            Flyway.configure().dataSource(url, username, password).schemas(schema).defaultSchema(schema).load().migrate();
            try (var sql = connection.createStatement()) {
                try (var rows = sql.executeQuery("SELECT status, attempts, lease_token::text, available_at, lease_until FROM outbox_events WHERE id=1")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getString(1)).isEqualTo("PROCESSING");
                    assertThat(rows.getInt(2)).isEqualTo(2);
                    assertThat(rows.getString(3)).isEqualTo("33333333-3333-4333-8333-333333333333");
                    assertThat(rows.getTimestamp(4).toInstant()).isEqualTo(java.time.Instant.parse("2026-10-08T00:00:00Z"));
                    assertThat(rows.getTimestamp(5).toInstant()).isEqualTo(java.time.Instant.parse("2026-10-08T00:03:00Z"));
                }
                try (var rows = sql.executeQuery("SELECT status, score, result_json->>'status', model, max_input_bytes FROM task_ai_evaluations WHERE id=2")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getString(1)).isEqualTo("COMPLETED");
                    assertThat(rows.getBigDecimal(2)).isEqualByComparingTo("75");
                    assertThat(rows.getString(3)).isEqualTo("COMPLETED");
                    assertThat(rows.getString(4)).isEqualTo("reserved-model");
                    assertThat(rows.getLong(5)).isEqualTo(1024);
                }
                assertThatThrownBy(() -> sql.executeUpdate("""
                        INSERT INTO outbox_events (approval_id,event_type,created_at,updated_at)
                        VALUES (1,'TASK_APPROVED',now(),now())
                        """)).isInstanceOf(SQLException.class);
                try (var rows = sql.executeQuery("SELECT to_regclass('space_ai_policies'),to_regclass('ai_evaluation_attempts')")) {
                    rows.next(); assertThat(rows.getObject(1)).isNull(); assertThat(rows.getObject(2)).isNull();
                }
            }
        } finally {
            try (Connection connection = DriverManager.getConnection(url, username, password); var sql = connection.createStatement()) {
                sql.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
        }
    }
}
