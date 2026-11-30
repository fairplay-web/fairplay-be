package com.fairplay.task.service;

import com.fairplay.common.api.ApiException;
import com.fairplay.evaluation.dto.response.MyPeerEvaluationSummaryResponse;
import com.fairplay.task.dto.response.MyTodoPageResponse;
import com.fairplay.task.dto.response.MyTodoResponse;
import com.fairplay.task.dto.response.MyTodoType;
import com.fairplay.task.repository.MyTodoRepository;
import com.fairplay.task.repository.MyTodoRepository.TodoRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MyTodoService {
    private final MyTodoRepository myTodoRepository;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MyTodoPageResponse list(UUID userId, int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw ApiException.invalidRequest();
        LocalDateTime asOf = LocalDateTime.now(clock);
        long totalCount = myTodoRepository.count(userId, asOf);
        List<MyTodoResponse> items = myTodoRepository.findRows(userId, asOf, size, (long) page * size).stream()
                .map(row -> toResponse(row, asOf))
                .toList();
        return new MyTodoPageResponse(items, totalCount);
    }

    private MyTodoResponse toResponse(TodoRow row, LocalDateTime asOf) {
        MyTodoType type = row.type();
        Long id = row.id();
        LocalDateTime dueAt = row.dueAt();
        var task = type == MyTodoType.TASK ? MyTaskSummaryMapper.toResponse(row.task(), asOf) : null;
        var evaluation = type == MyTodoType.PEER_EVALUATION
                ? new MyPeerEvaluationSummaryResponse(id, row.roundType(), row.opensAt(), dueAt)
                : null;
        return new MyTodoResponse(type, id, row.spaceId(), row.spaceName(),
                row.teamId(), row.teamName(), row.title(),
                dueAt, dueAt.isBefore(asOf), task, evaluation);
    }
}
