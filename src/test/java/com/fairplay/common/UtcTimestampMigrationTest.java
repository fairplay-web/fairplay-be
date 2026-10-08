package com.fairplay.common;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class UtcTimestampMigrationTest {
    @ParameterizedTest
    @ValueSource(strings = {"UTC", "America/New_York"})
    void convertsAllLegacyColumnsFromKoreaTimeAndPreservesNulls(String sessionZone) throws Exception {
        String url = System.getenv("FAIRPLAY_TEST_DB_URL");
        String username = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_USERNAME", "fairplay_test");
        String password = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_PASSWORD", "");
        String schema = "migration_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = DriverManager.getConnection(url, username, password)) {
            Flyway.configure().dataSource(url, username, password).schemas(schema).defaultSchema(schema)
                    .target("6").load().migrate();
            try (var sql = connection.createStatement()) {
                sql.execute("SET search_path TO " + schema);
                sql.execute("SET TIME ZONE '" + sessionZone + "'");
                sql.execute("""
                        INSERT INTO users VALUES ('11111111-1111-4111-8111-111111111111', 'subject', 'user@example.com',
                            '사용자', '2026-10-03T00:00:00Z', '2026-10-03T00:00:00Z', '2026-10-03T00:00:00Z');
                        INSERT INTO spaces VALUES (1, '11111111-1111-4111-8111-111111111111', '공간', NULL,
                            '2026-10-03 09:00:00', '2026-10-03 18:00:00', 'PRIVATE');
                        INSERT INTO space_memberships VALUES (1, 1, '11111111-1111-4111-8111-111111111111',
                            'MANAGER', '2026-10-03 09:00:00');
                        INSERT INTO space_join_codes VALUES (1, 1, 'ABC12345', '2026-10-03 09:00:00', '2026-10-03 18:00:00');
                        INSERT INTO teams VALUES (1, 1, '팀', '11111111-1111-4111-8111-111111111111', NULL, '2026-10-03 09:00:00');
                        INSERT INTO team_memberships VALUES (1, 1, 1, '11111111-1111-4111-8111-111111111111',
                            'PENDING', '2026-10-03 09:00:00', NULL);
                        INSERT INTO teams VALUES (2, 1, '다른 팀', '11111111-1111-4111-8111-111111111111', NULL, '2026-10-03 09:00:00');
                        INSERT INTO team_memberships VALUES (2, 2, 1, '11111111-1111-4111-8111-111111111111',
                            'APPROVED', '2026-10-03 09:00:00', '2026-10-03 09:00:00');
                        INSERT INTO tasks VALUES (1, 1, '작업', '설명', 3, '2026-10-03 18:00:00', 'TODO', 0,
                            '2026-10-03 09:00:00', '2026-10-03 09:00:00');
                        """);
            }
            Flyway.configure().dataSource(url, username, password).schemas(schema).defaultSchema(schema)
                    .initSql("SET TIME ZONE '" + sessionZone + "'").target("7").load().migrate();
            try (var sql = connection.createStatement()) {
                for (String column : new String[]{"spaces.start_at", "spaces.end_at", "space_memberships.joined_at",
                        "space_join_codes.created_at", "space_join_codes.expires_at", "teams.created_at",
                        "team_memberships.requested_at", "tasks.due_at", "tasks.created_at", "tasks.updated_at"}) {
                    String[] parts = column.split("\\.");
                    try (ResultSet row = sql.executeQuery("SELECT " + parts[1] + " FROM " + parts[0])) {
                        row.next();
                        String utcHour = column.endsWith("end_at") || column.endsWith("expires_at") || column.endsWith("due_at")
                                ? "09" : "00";
                        assertThat(row.getObject(1, OffsetDateTime.class).toInstant())
                                .as(column).isEqualTo(OffsetDateTime.parse("2026-10-03T" + utcHour + ":00:00Z").toInstant());
                    }
                }
                try (ResultSet row = sql.executeQuery("SELECT decided_at FROM team_memberships WHERE id = 1")) {
                    row.next();
                    assertThat(row.getObject(1)).isNull();
                }
                try (ResultSet row = sql.executeQuery("SELECT decided_at FROM team_memberships WHERE id = 2")) {
                    row.next();
                    assertThat(row.getObject(1, OffsetDateTime.class).toInstant())
                            .isEqualTo(OffsetDateTime.parse("2026-10-03T00:00:00Z").toInstant());
                }
                try (ResultSet row = sql.executeQuery("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = '"
                        + schema + "' AND table_name <> 'flyway_schema_history' AND data_type = 'timestamp without time zone'")) {
                    row.next();
                    assertThat(row.getInt(1)).isZero();
                }
                try (ResultSet row = sql.executeQuery("SELECT created_at FROM users")) {
                    row.next();
                    assertThat(row.getObject(1, OffsetDateTime.class).toInstant())
                            .isEqualTo(OffsetDateTime.parse("2026-10-03T00:00:00Z").toInstant());
                }
            }
        } finally {
            try (Connection connection = DriverManager.getConnection(url, username, password);
                    var sql = connection.createStatement()) {
                sql.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
        }
    }
}
