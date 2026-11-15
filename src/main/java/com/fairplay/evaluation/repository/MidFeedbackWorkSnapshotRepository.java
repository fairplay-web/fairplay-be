package com.fairplay.evaluation.repository;

import com.fairplay.evaluation.dto.response.MidFeedbackWorkSummary;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class MidFeedbackWorkSnapshotRepository {
    private final JdbcTemplate jdbcTemplate;

    public void saveTeam(long roundId, long teamId, LocalDateTime cutoff) {
        jdbcTemplate.update("""
                WITH latest AS (
                    SELECT DISTINCT ON (task_id) task_id, status, due_at, weight, allocations
                    FROM task_work_history
                    WHERE team_id = ? AND recorded_at < ?
                    ORDER BY task_id, recorded_at DESC, id DESC
                ), team_total AS (
                    SELECT SUM(weight) AS completed_weight FROM latest WHERE status = 'DONE'
                ), member_totals AS (
                    SELECT allocation.key::uuid AS user_id,
                           COUNT(*) FILTER (WHERE status = 'DONE') AS completed,
                           COUNT(*) FILTER (WHERE status IN ('IN_PROGRESS', 'REVISING')) AS in_progress,
                           COUNT(*) FILTER (WHERE status <> 'DONE' AND due_at < ?) AS overdue,
                           SUM(weight * allocation.value::numeric) FILTER (WHERE status = 'DONE') AS completed_units
                    FROM latest CROSS JOIN LATERAL jsonb_each_text(allocations) allocation
                    WHERE status IS NOT NULL
                    GROUP BY allocation.key
                )
                INSERT INTO mid_feedback_work_snapshots
                    (round_id, team_id, user_id, completed_task_count, in_progress_task_count,
                     overdue_task_count, completed_work_share_percent)
                SELECT participant.round_id, participant.team_id, participant.user_id,
                       COALESCE(member.completed, 0), COALESCE(member.in_progress, 0), COALESCE(member.overdue, 0),
                       ROUND(COALESCE(member.completed_units, 0) / NULLIF(total.completed_weight, 0), 4)
                FROM evaluation_round_participants participant
                CROSS JOIN team_total total
                LEFT JOIN member_totals member ON member.user_id = participant.user_id
                WHERE participant.round_id = ? AND participant.team_id = ?
                """, teamId, cutoff, cutoff, roundId, teamId);
    }

    public Map<UUID, MidFeedbackWorkSummary> findTeam(long roundId, long teamId) {
        return jdbcTemplate.query("""
                SELECT user_id, completed_task_count, in_progress_task_count,
                       overdue_task_count, completed_work_share_percent
                FROM mid_feedback_work_snapshots WHERE round_id = ? AND team_id = ?
                """, result -> {
            Map<UUID, MidFeedbackWorkSummary> summaries = new HashMap<>();
            while (result.next()) {
                summaries.put(result.getObject("user_id", UUID.class), new MidFeedbackWorkSummary(
                        result.getLong("completed_task_count"), result.getLong("in_progress_task_count"),
                        result.getLong("overdue_task_count"), result.getBigDecimal("completed_work_share_percent")));
            }
            return summaries;
        }, roundId, teamId);
    }
}
