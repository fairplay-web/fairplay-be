package com.fairplay.dashboard.repository;

import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.report.entity.ReportStatus;
import com.fairplay.team.entity.Team;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface ManagerDashboardRepository extends Repository<Team, Long> {
    interface SpaceTotals {
        int getTotalTeamCount();
        int getUnassignedCount();
    }

    interface TeamTotals {
        Long getTeamId();
        String getTeamName();
        UUID getLeaderId();
        String getLeaderName();
        int getApprovedMemberCount();
        int getPendingApplications();
        int getTotalTaskCount();
        int getTodoTaskCount();
        int getInProgressTaskCount();
        int getPendingApprovalCount();
        int getDoneTaskCount();
        BigDecimal getTotalWeight();
        BigDecimal getDoneWeight();
        int getOverdueTaskCount();
        int getStaleTaskCount();
        int getDeliverableCount();
        Long getReportId();
        ReportStatus getReportStatus();
    }

    interface MemberTotals {
        UUID getUserId();
        String getName();
        int getAssignedTaskCount();
        int getTodoTaskCount();
        int getInProgressTaskCount();
        int getPendingApprovalCount();
        int getDoneTaskCount();
        int getOverdueTaskCount();
        BigDecimal getApprovedWorkWeight();
        int getMissingContributionDescriptionCount();
    }

    interface RoundTeamTotals {
        Long getRoundId();
        EvaluationRoundType getType();
        EvaluationRoundStatus getStatus();
        Long getTeamId();
        int getRequiredCount();
        int getSubmittedCount();
    }

    @Query(value = """
            SELECT (SELECT COUNT(*) FROM teams WHERE space_id = :spaceId) AS "totalTeamCount",
                COUNT(*) AS "unassignedCount"
            FROM space_memberships membership
            WHERE membership.space_id = :spaceId AND membership.role = 'USER'
                AND NOT EXISTS (
                    SELECT 1 FROM team_memberships approved
                    WHERE approved.space_id = :spaceId AND approved.user_id = membership.user_id
                        AND approved.status = 'APPROVED'
                )
            """, nativeQuery = true)
    SpaceTotals summarizeSpace(@Param("spaceId") Long spaceId);

    @Query(value = """
            WITH selected_teams AS (
                SELECT id, name, leader_id FROM teams
                WHERE space_id = :spaceId AND (CAST(:teamId AS bigint) IS NULL OR id = :teamId)
            ), membership_totals AS (
                SELECT membership.team_id,
                    COUNT(*) FILTER (WHERE membership.status = 'APPROVED') AS approved_count,
                    COUNT(*) FILTER (WHERE membership.status = 'PENDING') AS pending_count
                FROM team_memberships membership JOIN selected_teams team ON team.id = membership.team_id
                GROUP BY membership.team_id
            ), task_totals AS (
                SELECT task.team_id, COUNT(*) AS total_count,
                    COUNT(*) FILTER (WHERE task.status = 'TODO') AS todo_count,
                    COUNT(*) FILTER (WHERE task.status = 'IN_PROGRESS') AS in_progress_count,
                    COUNT(*) FILTER (WHERE task.status = 'PENDING_APPROVAL') AS pending_count,
                    COUNT(*) FILTER (WHERE task.status = 'DONE') AS done_count,
                    SUM(CAST(task.weight AS numeric)) AS total_weight,
                    SUM(CAST(task.weight AS numeric)) FILTER (WHERE task.status = 'DONE') AS done_weight,
                    COUNT(*) FILTER (WHERE task.status <> 'DONE' AND task.due_at < :asOf) AS overdue_count,
                    COUNT(*) FILTER (WHERE task.status = 'IN_PROGRESS'
                        AND task.last_activity_at <= :staleBefore) AS stale_count
                FROM tasks task JOIN selected_teams team ON team.id = task.team_id
                GROUP BY task.team_id
            ), deliverable_totals AS (
                SELECT deliverable.team_id, COUNT(*) AS total_count
                FROM deliverables deliverable JOIN selected_teams team ON team.id = deliverable.team_id
                GROUP BY deliverable.team_id
            )
            SELECT team.id AS "teamId", team.name AS "teamName",
                team.leader_id AS "leaderId", leader.name AS "leaderName",
                COALESCE(membership.approved_count, 0) AS "approvedMemberCount",
                COALESCE(membership.pending_count, 0) AS "pendingApplications",
                COALESCE(task.total_count, 0) AS "totalTaskCount",
                COALESCE(task.todo_count, 0) AS "todoTaskCount",
                COALESCE(task.in_progress_count, 0) AS "inProgressTaskCount",
                COALESCE(task.pending_count, 0) AS "pendingApprovalCount",
                COALESCE(task.done_count, 0) AS "doneTaskCount",
                COALESCE(task.total_weight, 0) AS "totalWeight",
                COALESCE(task.done_weight, 0) AS "doneWeight",
                COALESCE(task.overdue_count, 0) AS "overdueTaskCount",
                COALESCE(task.stale_count, 0) AS "staleTaskCount",
                COALESCE(deliverable.total_count, 0) AS "deliverableCount",
                report.id AS "reportId", report.status AS "reportStatus"
            FROM selected_teams team JOIN users leader ON leader.id = team.leader_id
            LEFT JOIN membership_totals membership ON membership.team_id = team.id
            LEFT JOIN task_totals task ON task.team_id = team.id
            LEFT JOIN deliverable_totals deliverable ON deliverable.team_id = team.id
            LEFT JOIN contribution_reports report ON report.team_id = team.id
            ORDER BY team.id
            """, nativeQuery = true)
    List<TeamTotals> summarizeTeams(@Param("spaceId") Long spaceId, @Param("teamId") Long teamId,
                                   @Param("asOf") OffsetDateTime asOf, @Param("staleBefore") OffsetDateTime staleBefore);

    @Query(value = """
            WITH selected_assignments AS (
                SELECT assignment.*
                FROM task_assignments assignment JOIN tasks task ON task.id = assignment.task_id
                WHERE task.team_id = :teamId
            ), assignment_counts AS (
                SELECT task_id, COUNT(*) AS assignee_count
                FROM selected_assignments GROUP BY task_id
            )
            SELECT membership.user_id AS "userId", member.name AS "name",
                COUNT(task.id) AS "assignedTaskCount",
                COUNT(task.id) FILTER (WHERE task.status = 'TODO') AS "todoTaskCount",
                COUNT(task.id) FILTER (WHERE task.status = 'IN_PROGRESS') AS "inProgressTaskCount",
                COUNT(task.id) FILTER (WHERE task.status = 'PENDING_APPROVAL') AS "pendingApprovalCount",
                COUNT(task.id) FILTER (WHERE task.status = 'DONE') AS "doneTaskCount",
                COUNT(task.id) FILTER (WHERE task.status IN ('TODO', 'IN_PROGRESS')
                    AND task.due_at < :asOf) AS "overdueTaskCount",
                COALESCE(SUM(CAST(task.weight AS numeric) * assignment.allocation_percent / 100)
                    FILTER (WHERE task.status = 'DONE'), 0) AS "approvedWorkWeight",
                COUNT(task.id) FILTER (WHERE task.status IN ('TODO', 'IN_PROGRESS')
                    AND assigned.assignee_count > 1 AND assignment.contribution_description IS NULL)
                    AS "missingContributionDescriptionCount"
            FROM team_memberships membership JOIN users member ON member.id = membership.user_id
            LEFT JOIN selected_assignments assignment ON assignment.user_id = membership.user_id
            LEFT JOIN tasks task ON task.id = assignment.task_id
            LEFT JOIN assignment_counts assigned ON assigned.task_id = task.id
            WHERE membership.team_id = :teamId AND membership.status = 'APPROVED'
            GROUP BY membership.user_id, member.name ORDER BY membership.user_id
            """, nativeQuery = true)
    List<MemberTotals> summarizeMembers(@Param("teamId") Long teamId, @Param("asOf") OffsetDateTime asOf);

    @Query(value = """
            WITH selected_teams AS (
                SELECT id FROM teams
                WHERE space_id = :spaceId AND (CAST(:teamId AS bigint) IS NULL OR id = :teamId)
            ), participant_totals AS (
                SELECT participant.round_id, participant.team_id, COUNT(*) AS required_count,
                    COUNT(participant.submitted_at) AS submitted_count
                FROM evaluation_round_participants participant
                JOIN evaluation_rounds round ON round.id = participant.round_id
                JOIN selected_teams team ON team.id = participant.team_id
                WHERE round.space_id = :spaceId GROUP BY participant.round_id, participant.team_id
            )
            SELECT round.id AS "roundId", round.type AS "type",
                CASE WHEN round.status = 'OPEN' AND round.closes_at <= :asOf THEN 'CLOSED'
                    ELSE round.status END AS "status", team.id AS "teamId",
                CASE WHEN round.status = 'DRAFT' THEN 0 ELSE COALESCE(participant.required_count, 0) END AS "requiredCount",
                CASE WHEN round.status = 'DRAFT' THEN 0 ELSE COALESCE(participant.submitted_count, 0) END AS "submittedCount"
            FROM evaluation_rounds round LEFT JOIN selected_teams team ON TRUE
            LEFT JOIN participant_totals participant ON participant.round_id = round.id AND participant.team_id = team.id
            WHERE round.space_id = :spaceId
            ORDER BY CASE round.type WHEN 'MID' THEN 0 ELSE 1 END, team.id
            """, nativeQuery = true)
    List<RoundTeamTotals> summarizeRoundSubmissions(@Param("spaceId") Long spaceId, @Param("teamId") Long teamId,
                                                   @Param("asOf") OffsetDateTime asOf);
}
