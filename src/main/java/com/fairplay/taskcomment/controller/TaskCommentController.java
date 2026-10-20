package com.fairplay.taskcomment.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.taskcomment.dto.request.CreateTaskCommentRequest;
import com.fairplay.taskcomment.dto.request.UpdateTaskCommentRequest;
import com.fairplay.taskcomment.dto.response.TaskCommentResponse;
import com.fairplay.taskcomment.service.TaskCommentService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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
public class TaskCommentController {
    private final TaskCommentService taskCommentService;

    @GetMapping("/tasks/{taskId}/comments")
    public List<TaskCommentResponse> getComments(Principal principal, @Positive @PathVariable Long taskId,
            @PositiveOrZero @RequestParam(defaultValue = "0") int page,
            @Min(1) @Max(100) @RequestParam(defaultValue = "20") int size) {
        return taskCommentService.getComments(CurrentUser.id(principal), taskId, page, size);
    }

    @PostMapping("/tasks/{taskId}/comments")
    public ResponseEntity<TaskCommentResponse> create(Principal principal, @Positive @PathVariable Long taskId,
            @Valid @RequestBody CreateTaskCommentRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(taskCommentService.create(CurrentUser.id(principal), taskId, request));
    }

    @PatchMapping("/task-comments/{commentId}")
    public TaskCommentResponse update(Principal principal, @Positive @PathVariable Long commentId,
            @Valid @RequestBody UpdateTaskCommentRequest request) {
        return taskCommentService.update(CurrentUser.id(principal), commentId, request);
    }

    @DeleteMapping("/task-comments/{commentId}")
    public ResponseEntity<Void> delete(Principal principal, @Positive @PathVariable Long commentId) {
        taskCommentService.delete(CurrentUser.id(principal), commentId);
        return ResponseEntity.noContent().build();
    }
}
