package com.fairplay.common;

import java.sql.Connection;
import java.sql.DriverManager;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SpaceTeamContractMigrationTest {
    @Test
    @DisplayName("V8은 기존 팀·회원·신청을 보존하고 생성 시각을 보정하며 최신 참여 코드 하나만 남긴다")
    void preservesLegacyMembershipsAndConsolidatesCodes() throws Exception {
        String url = System.getenv("FAIRPLAY_TEST_DB_URL");
        String username = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_USERNAME", "fairplay_test");
        String password = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_PASSWORD", "");
        String schema = "migration_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = DriverManager.getConnection(url, username, password)) {
            Flyway.configure().dataSource(url, username, password).schemas(schema).defaultSchema(schema)
                    .target("7").load().migrate();
            try (var sql = connection.createStatement()) {
                sql.execute("SET search_path TO " + schema);
                sql.execute("""
                        INSERT INTO users VALUES ('11111111-1111-4111-8111-111111111111', 'subject', 'user@example.com',
                            '사용자', '2026-10-03T00:00:00Z', '2026-10-03T00:00:00Z', '2026-10-03T00:00:00Z');
                        INSERT INTO spaces VALUES (1, '11111111-1111-4111-8111-111111111111', '공간', NULL,
                            '2026-10-03T00:00:00Z', '2026-12-03T00:00:00Z', 'PRIVATE');
                        INSERT INTO space_memberships VALUES (1, 1, '11111111-1111-4111-8111-111111111111',
                            'MANAGER', '2026-10-02T03:00:00Z');
                        INSERT INTO space_join_codes VALUES (1, 1, 'AABBCCDD', '2026-10-01T00:00:00Z', '2026-12-03T00:00:00Z');
                        INSERT INTO space_join_codes VALUES (2, 1, '11223344', '2026-10-02T00:00:00Z', '2026-12-03T00:00:00Z');
                        INSERT INTO space_join_codes VALUES (3, 1, '1234ABCD', '2026-10-02T00:00:00Z', '2026-12-03T00:00:00Z');
                        INSERT INTO teams VALUES (1, 1, '팀', '11111111-1111-4111-8111-111111111111', NULL, '2026-10-03T00:00:00Z');
                        INSERT INTO team_memberships VALUES (1, 1, 1, '11111111-1111-4111-8111-111111111111',
                            'APPROVED', '2026-10-03T00:00:00Z', '2026-10-03T00:00:00Z');
                        """);
            }
            Flyway.configure().dataSource(url, username, password).schemas(schema).defaultSchema(schema).load().migrate();
            try (var sql = connection.createStatement()) {
                try (var row = sql.executeQuery("SELECT team_building_opens_at, team_building_closes_at,"
                        + " membership_locked_at, version, created_at, updated_at FROM spaces")) {
                    row.next();
                    assertThat(row.getObject(1)).isNull();
                    assertThat(row.getObject(2)).isNull();
                    assertThat(row.getObject(3)).isNull();
                    assertThat(row.getLong(4)).isZero();
                    assertThat(row.getObject(5, OffsetDateTime.class).toInstant())
                            .isEqualTo(OffsetDateTime.parse("2026-10-02T03:00:00Z").toInstant());
                    assertThat(row.getObject(6)).isEqualTo(row.getObject(5));
                }
                try (var row = sql.executeQuery("SELECT code FROM space_join_codes")) {
                    row.next();
                    assertThat(row.getString(1)).isEqualTo("1234ABCD");
                    assertThat(row.next()).isFalse();
                }
                for (String table : new String[]{"space_memberships", "teams", "team_memberships"}) {
                    try (var row = sql.executeQuery("SELECT COUNT(*) FROM " + table)) {
                        row.next();
                        assertThat(row.getLong(1)).as(table).isEqualTo(1);
                    }
                }
                try (var row = sql.executeQuery("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = '"
                        + schema + "' AND table_name = 'spaces' AND column_name = 'status'")) {
                    row.next();
                    assertThat(row.getInt(1)).isZero();
                }
                assertThatThrownBy(() -> sql.executeUpdate("""
                        INSERT INTO space_join_codes (space_id, code, created_at, expires_at)
                        VALUES (1, 'AABBCCDD', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                        """)).isInstanceOf(java.sql.SQLException.class);
                assertThatThrownBy(() -> sql.executeUpdate(
                        "UPDATE spaces SET team_building_opens_at = CURRENT_TIMESTAMP WHERE id = 1"))
                        .isInstanceOf(java.sql.SQLException.class);
            }
        } finally {
            try (Connection connection = DriverManager.getConnection(url, username, password);
                    var sql = connection.createStatement()) {
                sql.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
        }
    }
}
