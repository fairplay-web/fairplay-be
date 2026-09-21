package com.fairplay.task.repository;

import com.fairplay.task.entity.Task;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TaskRepository extends JpaRepository<Task, Long> {

    List<Task> findByTeamIdOrderByCreatedAtDesc(Long teamId);
}
