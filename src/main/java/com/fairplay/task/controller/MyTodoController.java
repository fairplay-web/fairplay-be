package com.fairplay.task.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.task.dto.response.MyTodoResponse;
import com.fairplay.task.service.MyTodoService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.security.Principal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class MyTodoController {
    private final MyTodoService todos;

    @GetMapping("/api/me/todos")
    public List<MyTodoResponse> list(Principal principal,
            @PositiveOrZero @RequestParam(defaultValue = "0") int page,
            @Positive @Max(100) @RequestParam(defaultValue = "20") int size) {
        return todos.list(CurrentUser.id(principal), page, size);
    }
}
