package com.fairplay.task.service;

import com.fairplay.common.api.ApiException;
import com.fairplay.task.dto.response.MyTaskSummaryResponse;
import com.fairplay.task.repository.MyTaskRepository;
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
public class MyTaskService {
    private final MyTaskRepository myTaskRepository;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<MyTaskSummaryResponse> list(UUID userId, int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw ApiException.invalidRequest();
        LocalDateTime asOf = LocalDateTime.now(clock);
        return myTaskRepository.findRows(userId, asOf, size, (long) page * size).stream()
                .map(row -> MyTaskSummaryMapper.toResponse(row, asOf))
                .toList();
    }
}
