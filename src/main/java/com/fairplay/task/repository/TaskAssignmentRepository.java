package com.fairplay.task.repository;

import com.fairplay.task.entity.TaskAssignment;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TaskAssignmentRepository extends JpaRepository<TaskAssignment, Long> {

    List<TaskAssignment> findByTaskIdInOrderByIdAsc(Collection<Long> taskIds);

    List<TaskAssignment> findByTaskIdOrderByIdAsc(Long taskId);

    Optional<TaskAssignment> findByTaskIdAndUserId(Long taskId, UUID userId);
}
