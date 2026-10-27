package com.fairplay.task.service;

import com.fairplay.common.api.ApiException;
import com.fairplay.task.dto.response.MyTodoResponse;
import com.fairplay.task.repository.MyTodoRepository;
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
    private final MyTodoRepository todos;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<MyTodoResponse> list(UUID userId, int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw ApiException.invalidRequest();
        return todos.find(userId, LocalDateTime.now(clock), size, (long) page * size);
    }
}
