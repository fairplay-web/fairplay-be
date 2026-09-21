package com.fairplay.task.controller;

import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.dto.response.TaskAssigneeResponse;
import com.fairplay.task.dto.response.TaskResponse;
import com.fairplay.task.service.TaskService;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class TaskController {

    private final TaskService taskService;

    @GetMapping("/teams/{teamId}/tasks")
    public ResponseEntity<List<TaskResponse>> getTasks(
            Principal principal,
            @PathVariable Long teamId
    ) {
        List<TaskResponse> response = taskService.getTasks(currentUserId(principal), teamId)
                .stream()
                .map(this::toResponse)
                .toList();
        return ResponseEntity.ok(response);
    }

    @PostMapping("/teams/{teamId}/tasks")
    public ResponseEntity<TaskResponse> createTask(
            Principal principal,
            @PathVariable Long teamId,
            @Valid @RequestBody CreateTaskRequest request
    ) {
        TaskResponse response = toResponse(taskService.createTask(currentUserId(principal), teamId, request));
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PatchMapping("/tasks/{taskId}")
    public ResponseEntity<TaskResponse> updateTask(
            Principal principal,
            @PathVariable Long taskId,
            @Valid @RequestBody UpdateTaskRequest request
    ) {
        return ResponseEntity.ok(toResponse(taskService.updateTask(currentUserId(principal), taskId, request)));
    }

    private TaskResponse toResponse(TaskService.TaskWithAssignments task) {
        return TaskResponse.from(task.task(), task.assignments().stream()
                .map(TaskAssigneeResponse::from)
                .toList());
    }

    private UUID currentUserId(Principal principal) {
        return UUID.fromString(principal.getName());
    }
}
