package com.fairplay.task.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.dto.request.UpdateTaskContributionRequest;
import com.fairplay.task.dto.response.TaskAssigneeResponse;
import com.fairplay.task.dto.response.TaskContributionResponse;
import com.fairplay.task.dto.response.TaskDetailResponse;
import com.fairplay.task.dto.response.TaskResponse;
import com.fairplay.task.service.TaskCommandService;
import com.fairplay.task.service.TaskQueryService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.security.Principal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class TaskController {
    private final TaskCommandService taskCommandService;
    private final TaskQueryService taskQueryService;

    @PatchMapping("/tasks/{taskId}/contribution")
    public TaskContributionResponse updateContribution(Principal principal, @Positive @PathVariable Long taskId,
                                                       @Valid @RequestBody UpdateTaskContributionRequest request) {
        return taskCommandService.updateContribution(CurrentUser.id(principal), taskId, request);
    }

    @GetMapping("/teams/{teamId}/tasks")
    public ResponseEntity<List<TaskResponse>> getTasks(Principal principal, @Positive @PathVariable Long teamId) {
        return ResponseEntity.ok(taskQueryService.getTasks(CurrentUser.id(principal), teamId));
    }

    @PostMapping("/teams/{teamId}/tasks")
    public ResponseEntity<TaskResponse> createTask(Principal principal, @Positive @PathVariable Long teamId,
                                                  @Valid @RequestBody CreateTaskRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(taskCommandService.createTask(CurrentUser.id(principal), teamId, request));
    }

    @GetMapping("/teams/{teamId}/task-assignee-recommendations")
    public List<TaskAssigneeResponse> recommendAssignees(Principal principal, @Positive @PathVariable Long teamId,
                                                       @Positive @Max(100) @RequestParam int count) {
        return taskQueryService.recommendAssignees(CurrentUser.id(principal), teamId, count);
    }

    @GetMapping("/tasks/{taskId}")
    public ResponseEntity<TaskDetailResponse> getTask(Principal principal, @Positive @PathVariable Long taskId) {
        return ResponseEntity.ok(taskQueryService.getTask(CurrentUser.id(principal), taskId));
    }

    @PatchMapping("/tasks/{taskId}")
    public ResponseEntity<TaskResponse> updateTask(Principal principal, @Positive @PathVariable Long taskId,
                                                  @Valid @RequestBody UpdateTaskRequest request) {
        return ResponseEntity.ok(taskCommandService.updateTask(CurrentUser.id(principal), taskId, request));
    }

    @DeleteMapping("/tasks/{taskId}")
    public ResponseEntity<Void> deleteTask(Principal principal, @Positive @PathVariable Long taskId,
                                           @PositiveOrZero @RequestParam Long expectedVersion) {
        taskCommandService.deleteTask(CurrentUser.id(principal), taskId, expectedVersion);
        return ResponseEntity.noContent().build();
    }
}
