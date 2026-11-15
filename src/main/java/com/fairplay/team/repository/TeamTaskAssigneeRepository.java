package com.fairplay.team.repository;

import com.fairplay.team.entity.TeamMembership;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface TeamTaskAssigneeRepository extends Repository<TeamMembership, Long> {
    interface TeamTaskAssignee {
        Long getTeamId();
        UUID getUserId();
    }

    @Query(value = """
            SELECT DISTINCT task.team_id AS "teamId", assignment.user_id AS "userId"
            FROM task_assignments assignment JOIN tasks task ON task.id = assignment.task_id
            WHERE task.team_id IN (:teamIds)
            """, nativeQuery = true)
    List<TeamTaskAssignee> findAssigneesByTeamIds(@Param("teamIds") Collection<Long> teamIds);

    default boolean hasTaskDependencies(Long teamId, UUID userId) {
        return findAssigneesByTeamIds(List.of(teamId)).stream()
                .anyMatch(assignee -> assignee.getUserId().equals(userId));
    }
}
