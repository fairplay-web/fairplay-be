package com.fairplay.task.dto.response;

import com.fairplay.task.entity.TaskStatus;
import java.time.LocalDateTime;
import java.util.List;

public record MyTaskSummaryResponse(Long taskId, Long spaceId, String spaceName, Long teamId,
        String teamName, String title, TaskStatus status, LocalDateTime startAt, LocalDateTime dueAt,
        boolean isOverdue, int myAllocationPercent, List<String> workRestrictionReasons) {
}
