package com.fairplay.notification;

import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.notification.NotificationOutboxRepository.RoundRecipient;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class NotificationReminderRepository {
    private final JdbcTemplate jdbcTemplate;

    record Round(long spaceId, LocalDateTime closesAt, UUID scheduleId, EvaluationRoundStatus status) { }

    List<Long> findCandidates(LocalDateTime asOf) {
        return jdbcTemplate.queryForList("SELECT id FROM evaluation_rounds WHERE status='OPEN' AND closes_at>? AND closes_at<=? ORDER BY id",
                Long.class, asOf, asOf.plusHours(24));
    }

    Optional<Round> findRoundForUpdate(long roundId) {
        return jdbcTemplate.query("SELECT space_id,closes_at,reminder_schedule_id,status FROM evaluation_rounds WHERE id=? FOR UPDATE",
                (row, index) -> new Round(row.getLong("space_id"), row.getObject("closes_at", LocalDateTime.class),
                        row.getObject("reminder_schedule_id", UUID.class), EvaluationRoundStatus.valueOf(row.getString("status"))), roundId)
                .stream().findFirst();
    }

    List<RoundRecipient> findUnsubmittedRecipients(long spaceId, long roundId) {
        return jdbcTemplate.query("""
                SELECT participant.user_id,participant.team_id FROM evaluation_round_participants participant
                JOIN space_memberships member ON member.space_id=? AND member.user_id=participant.user_id
                WHERE participant.round_id=? AND participant.submitted_at IS NULL
                """, (row, index) -> new RoundRecipient(row.getObject("user_id", UUID.class), row.getLong("team_id")),
                spaceId, roundId);
    }

    boolean isDeliveryCurrent(long outboxId, LocalDateTime asOf) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM personal_notification_outbox event
                    JOIN evaluation_rounds round ON round.id=event.target_id
                    JOIN evaluation_round_participants participant ON participant.round_id=round.id
                        AND participant.user_id=event.recipient_id
                    WHERE event.id=? AND round.status='OPEN' AND participant.submitted_at IS NULL
                        AND round.reminder_schedule_id=event.reminder_schedule_id
                        AND round.closes_at>? AND round.closes_at<=?)
                """, Boolean.class, outboxId, asOf, asOf.plusHours(24)));
    }
}
