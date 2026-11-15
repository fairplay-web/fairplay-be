package com.fairplay.dashboard.repository;

import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface ManagerDashboardMemberRepository extends Repository<SpaceMembership, Long> {
    interface Participant {
        UUID getUserId();
        String getName();
        SpaceMemberRole getRole();
        LocalDateTime getJoinedAt();
        Long getTeamId();
        String getTeamName();
        UUID getLeaderId();
        boolean getHasTaskAssignments();
    }

    @Query(value = """
            SELECT membership.user_id AS "userId", participant.name AS "name",
                membership.role AS "role", membership.joined_at AS "joinedAt",
                team.id AS "teamId", team.name AS "teamName", team.leader_id AS "leaderId",
                EXISTS (
                    SELECT 1
                    FROM team_memberships team_membership
                    JOIN tasks task ON task.team_id = team_membership.team_id
                    JOIN task_assignments assignment ON assignment.task_id = task.id
                        AND assignment.user_id = team_membership.user_id
                    WHERE team_membership.space_id = membership.space_id
                        AND team_membership.user_id = membership.user_id
                ) AS "hasTaskAssignments"
            FROM space_memberships membership
            JOIN users participant ON participant.id = membership.user_id
            LEFT JOIN team_memberships approved ON approved.space_id = membership.space_id
                AND approved.user_id = membership.user_id AND approved.status = 'APPROVED'
            LEFT JOIN teams team ON team.id = approved.team_id AND team.space_id = membership.space_id
            WHERE membership.space_id = :spaceId
            ORDER BY CASE membership.role WHEN 'MANAGER' THEN 0 ELSE 1 END,
                membership.joined_at, membership.user_id
            """, nativeQuery = true)
    List<Participant> findParticipants(@Param("spaceId") Long spaceId);
}
