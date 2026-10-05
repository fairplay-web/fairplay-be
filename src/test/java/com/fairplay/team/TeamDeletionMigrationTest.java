package com.fairplay.team;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TeamDeletionMigrationTest {
    @Test
    void migrationPreservesExistingVotesAndDistinguishesUnansweredFromRejection() throws Exception {
        String url = System.getenv("FAIRPLAY_TEST_DB_URL");
        String username = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_USERNAME", "fairplay_test");
        String password = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_PASSWORD", "");
        String schema = "team_deletion_migration_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = DriverManager.getConnection(url, username, password)) {
            Flyway.configure().dataSource(url, username, password).schemas(schema).defaultSchema(schema).target("13").load().migrate();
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
                        INSERT INTO team_deletion_requests (id, team_id, requested_by, requested_at, target_membership_version, scope_hash, task_count, deliverable_count, version)
                          VALUES (1, 1, '11111111-1111-4111-8111-111111111111', now(), 0, repeat('a', 64), 0, 0, 3);
                        INSERT INTO team_deletion_consents (request_id, user_id, agreed, consented_at) VALUES
                          (1, '11111111-1111-4111-8111-111111111111', TRUE, now()),
                          (1, '22222222-2222-4222-8222-222222222222', FALSE, NULL);
                        """);
            }
            Flyway.configure().dataSource(url, username, password).schemas(schema).defaultSchema(schema).load().migrate();
            try (var sql = connection.createStatement()) {
                try (var rows = sql.executeQuery("SELECT version, cancelled FROM team_deletion_requests")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getLong("version")).isEqualTo(3L);
                    assertThat(rows.getBoolean("cancelled")).isFalse();
                }
                try (var rows = sql.executeQuery("SELECT agreed, responded, consented_at FROM team_deletion_consents ORDER BY user_id")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getBoolean("agreed")).isTrue();
                    assertThat(rows.getBoolean("responded")).isTrue();
                    assertThat(rows.getObject("consented_at")).isNotNull();
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getBoolean("agreed")).isFalse();
                    assertThat(rows.getBoolean("responded")).isFalse();
                    assertThat(rows.getObject("consented_at")).isNull();
                }
                assertThatThrownBy(() -> sql.executeUpdate("UPDATE team_deletion_consents SET responded=FALSE WHERE agreed"))
                        .isInstanceOf(SQLException.class);
                assertThat(sql.executeUpdate("UPDATE team_deletion_consents SET responded=TRUE WHERE NOT agreed")).isEqualTo(1);
            }
        } finally {
            if (!schema.matches("^team_deletion_migration_[a-f0-9]{32}$")) throw new IllegalStateException("Invalid test schema");
            try (Connection connection = DriverManager.getConnection(url, username, password); var sql = connection.createStatement()) {
                sql.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
        }
    }
}
