package com.fairplay.task.dto.response;

import com.fairplay.evaluation.dto.response.MyPeerEvaluationSummaryResponse;
import com.fairplay.task.repository.MyTodoRepository.TodoRow;
import java.time.LocalDateTime;

public record MyTodoResponse(MyTodoType type, Long id, Long spaceId, String spaceName, Long teamId,
        String teamName, String title, LocalDateTime dueAt, boolean isOverdue,
        MyTaskSummaryResponse task, MyPeerEvaluationSummaryResponse evaluation) {
    public static MyTodoResponse from(TodoRow row, LocalDateTime asOf) {
        MyTodoType type = row.type();
        Long id = row.id();
        LocalDateTime dueAt = row.dueAt();
        var task = type == MyTodoType.TASK ? MyTaskSummaryResponse.from(row.task(), asOf) : null;
        var evaluation = type == MyTodoType.PEER_EVALUATION
                ? new MyPeerEvaluationSummaryResponse(id, row.roundType(), row.opensAt(), dueAt)
                : null;
        return new MyTodoResponse(type, id, row.spaceId(), row.spaceName(),
                row.teamId(), row.teamName(), row.title(),
                dueAt, dueAt.isBefore(asOf), task, evaluation);
    }
}
