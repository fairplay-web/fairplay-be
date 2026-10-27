package com.fairplay.task.dto.response;

import com.fairplay.evaluation.dto.response.MyPeerEvaluationSummaryResponse;
import java.time.LocalDateTime;

public record MyTodoResponse(MyTodoType type, Long id, Long spaceId, String spaceName, Long teamId,
        String teamName, String title, LocalDateTime dueAt, boolean isOverdue,
        MyTaskSummaryResponse task, MyPeerEvaluationSummaryResponse evaluation) {
}
