package com.fairplay.task.repository;

import com.fairplay.task.entity.Task;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class TaskWorkHistoryRepository {
    private final JdbcTemplate jdbcTemplate;
    private final JsonMapper jsonMapper;

    public void record(Task task, Map<UUID, Integer> allocations, LocalDateTime recordedAt) {
        jdbcTemplate.update("""
                INSERT INTO task_work_history (team_id, task_id, recorded_at, status, due_at, weight, allocations)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb)
                """, task.getTeamId(), task.getId(), recordedAt.truncatedTo(ChronoUnit.MICROS),
                task.getStatus().name(), task.getDueAt(), task.getWeight(), jsonMapper.writeValueAsString(allocations));
    }

    public void recordDeletion(Task task, LocalDateTime recordedAt) {
        jdbcTemplate.update("""
                INSERT INTO task_work_history (team_id, task_id, recorded_at, allocations)
                VALUES (?, ?, ?, '{}'::jsonb)
                """, task.getTeamId(), task.getId(), recordedAt.truncatedTo(ChronoUnit.MICROS));
    }
}
