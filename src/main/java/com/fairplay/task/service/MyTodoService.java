package com.fairplay.task.service;

import com.fairplay.common.api.ApiException;
import com.fairplay.task.dto.response.MyTodoPageResponse;
import com.fairplay.task.repository.MyTodoRepository;
import java.time.Clock;
import java.time.LocalDateTime;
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
        return new MyTodoPageResponse(myTodoRepository.find(userId, asOf, size, (long) page * size), totalCount);
    }
}
