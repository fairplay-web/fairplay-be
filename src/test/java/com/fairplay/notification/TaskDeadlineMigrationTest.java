package com.fairplay.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class TaskDeadlineMigrationTest {
    @Test
    @DisplayName("V41 데이터가 있는 DB에 V42를 적용해도 기존 알림·읽음·예약 상태를 보존한다")
    void preservesExistingNotificationsDuringUpgrade() throws Exception {
        String databaseUrl = System.getenv("FAIRPLAY_TEST_DB_URL");
        String databaseUsername = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_USERNAME", "fairplay_test");
        String databasePassword = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_PASSWORD", "");
        String schema = "deadline_upgrade_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(databaseUrl, databaseUsername, databasePassword)) {
            JdbcTemplate jdbcTemplate = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            jdbcTemplate.execute("CREATE SCHEMA " + schema);
            try {
                // given
                Flyway.configure().dataSource(databaseUrl, databaseUsername, databasePassword)
                        .schemas(schema).defaultSchema(schema).target("41").load().migrate();
                connection.setSchema(schema);
                UUID recipient = UUID.randomUUID();
                jdbcTemplate.update("""
                        INSERT INTO users(id,google_subject,email,name,created_at,updated_at,last_login_at)
                        VALUES(?,?,?,'기존 사용자',now(),now(),now())
                        """, recipient, recipient.toString(), recipient + "@example.com");
                jdbcTemplate.update("""
                        INSERT INTO personal_notifications(recipient_id,type,space_id,target_id,dedup_key,created_at,read_at)
                        VALUES(?,'TASK_ASSIGNED',1,1,'read',now(),now()),
                              (?,'TASK_ASSIGNED',1,2,'unread',now(),null)
                        """, recipient, recipient);
                for (String state : new String[]{"PENDING", "DELIVERED", "CANCELLED"}) {
                    jdbcTemplate.update("""
                            INSERT INTO personal_notification_outbox(recipient_id,type,space_id,target_id,dedup_key,created_at,available_at,state)
                            VALUES(?,'TASK_ASSIGNED',1,1,?,now(),now(),?)
                            """, recipient, state, state);
                }
                var notificationsBefore = jdbcTemplate.queryForList("SELECT * FROM personal_notifications ORDER BY id");
                var reservationsBefore = jdbcTemplate.queryForList("SELECT * FROM personal_notification_outbox ORDER BY id");

                // when
                Flyway upgraded = Flyway.configure().dataSource(databaseUrl, databaseUsername, databasePassword)
                        .schemas(schema).defaultSchema(schema).load();
                upgraded.migrate();
                upgraded.validate();

                // then
                assertThat(jdbcTemplate.queryForList("SELECT * FROM personal_notifications ORDER BY id")).isEqualTo(notificationsBefore);
                var reservationsAfter = jdbcTemplate.queryForList("SELECT * FROM personal_notification_outbox ORDER BY id");
                assertThat(reservationsAfter).allSatisfy(reservation -> assertThat(reservation.remove("task_due_at")).isNull());
                assertThat(reservationsAfter).isEqualTo(reservationsBefore);
            } finally {
                connection.setSchema("public");
                jdbcTemplate.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }
}
