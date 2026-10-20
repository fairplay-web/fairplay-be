package com.fairplay.taskcomment.repository;

import com.fairplay.taskcomment.entity.TaskComment;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TaskCommentRepository extends JpaRepository<TaskComment, Long> {
    List<TaskComment> findByTaskIdOrderByCreatedAtAscIdAsc(Long taskId, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select comment from TaskComment comment where comment.id = :id")
    Optional<TaskComment> findByIdForUpdate(@Param("id") Long id);

    @Query("select comment.taskId from TaskComment comment where comment.id = :id")
    Optional<Long> findTaskIdById(@Param("id") Long id);
}
