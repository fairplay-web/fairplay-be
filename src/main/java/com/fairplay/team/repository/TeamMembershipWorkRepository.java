package com.fairplay.team.repository;

import com.fairplay.team.entity.TeamMembership;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface TeamMembershipWorkRepository extends Repository<TeamMembership, Long> {
    interface WorkDependency {
        Long getTeamId();
        UUID getUserId();
    }

    @Query(value = """
            SELECT DISTINCT task.team_id AS "teamId", assignment.user_id AS "userId"
            FROM task_assignments assignment JOIN tasks task ON task.id = assignment.task_id
            WHERE task.team_id IN (:teamIds)
            """, nativeQuery = true)
    List<WorkDependency> findTaskDependencies(@Param("teamIds") Collection<Long> teamIds);

    @Query(value = """
            SELECT task.team_id AS "teamId", assignment.user_id AS "userId"
            FROM task_assignments assignment JOIN tasks task ON task.id = assignment.task_id
            WHERE task.team_id IN (:teamIds)
            UNION
            SELECT deliverable.team_id AS "teamId", deliverable.author_id AS "userId"
            FROM deliverables deliverable
            WHERE deliverable.team_id IN (:teamIds) AND deliverable.task_id IS NULL
            """, nativeQuery = true)
    List<WorkDependency> findWorkDependencies(@Param("teamIds") Collection<Long> teamIds);

    default boolean hasWorkDependencies(Long teamId, UUID userId) {
        return findWorkDependencies(List.of(teamId)).stream()
                .anyMatch(dependency -> dependency.getUserId().equals(userId));
    }
}
