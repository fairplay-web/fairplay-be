package com.fairplay.task.repository;

import com.fairplay.task.entity.TaskAssignment;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TaskAssignmentRepository extends JpaRepository<TaskAssignment, Long> {

    List<TaskAssignment> findByTaskIdInOrderByIdAsc(Collection<Long> taskIds);

    List<TaskAssignment> findByTaskIdInAndUserId(Collection<Long> taskIds, UUID userId);

    List<TaskAssignment> findByTaskIdOrderByIdAsc(Long taskId);

    Optional<TaskAssignment> findByTaskIdAndUserId(Long taskId, UUID userId);

    @Query(value = """
            SELECT EXISTS (
                SELECT 1 FROM task_assignments assignment JOIN tasks task ON task.id = assignment.task_id
                WHERE task.team_id IN (:teamIds) AND assignment.user_id = :userId
            )
            """, nativeQuery = true)
    boolean existsByTeamIdsAndUserId(@Param("teamIds") Collection<Long> teamIds, @Param("userId") UUID userId);
}
