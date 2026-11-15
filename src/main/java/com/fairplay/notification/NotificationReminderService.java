package com.fairplay.notification;

import java.time.Clock;
import java.time.LocalDateTime;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class NotificationReminderService {
    private final JdbcTemplate jdbcTemplate;
    private final NotificationEvents notificationEvents;
    private final Clock clock;

    @Transactional(readOnly = true)
    public List<Long> candidates() {
        LocalDateTime now = LocalDateTime.now(clock);
        return jdbcTemplate.queryForList("SELECT id FROM evaluation_rounds WHERE status='OPEN' AND closes_at>? AND closes_at<=? ORDER BY id",
                Long.class, now, now.plusHours(24));
    }

    @Transactional
    public void enqueue(long roundId) {
        var rounds = jdbcTemplate.queryForList("SELECT space_id,closes_at,reminder_schedule_id,status FROM evaluation_rounds WHERE id=? FOR UPDATE", roundId);
        if (rounds.isEmpty()) return;
        var round = rounds.getFirst();
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime closesAt = ((Timestamp) round.get("closes_at")).toLocalDateTime();
        if (!"OPEN".equals(round.get("status")) || !closesAt.isAfter(now) || closesAt.isAfter(now.plusHours(24))) return;
        jdbcTemplate.query("""
                SELECT participant.user_id,participant.team_id FROM evaluation_round_participants participant
                JOIN space_memberships member ON member.space_id=? AND member.user_id=participant.user_id
                WHERE participant.round_id=? AND participant.submitted_at IS NULL
                """, row -> {
                    notificationEvents.reminder(row.getObject("user_id", UUID.class), roundId,
                            ((Number) round.get("space_id")).longValue(), row.getLong("team_id"),
                            (UUID) round.get("reminder_schedule_id"));
                }, round.get("space_id"), roundId);
    }
}
