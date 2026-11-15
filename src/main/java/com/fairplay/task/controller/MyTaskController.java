package com.fairplay.task.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.task.dto.response.MyTaskSummaryResponse;
import com.fairplay.task.service.MyTaskService;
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
public class MyTaskController {
    private final MyTaskService myTaskService;

    @GetMapping("/api/me/tasks")
    public List<MyTaskSummaryResponse> list(Principal principal,
            @PositiveOrZero @RequestParam(defaultValue = "0") int page,
            @Positive @Max(100) @RequestParam(defaultValue = "20") int size) {
        return myTaskService.list(CurrentUser.id(principal), page, size);
    }
}
