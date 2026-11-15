package com.fairplay.ai.controller;

import com.fairplay.ai.dto.AiReviewResponse;
import com.fairplay.ai.service.AiReviewService;
import com.fairplay.auth.security.CurrentUser;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/tasks/{taskId}/ai-review")
@RequiredArgsConstructor
public class AiReviewController {
    private final AiReviewService aiReviewService;

    @PostMapping
    public ResponseEntity<AiReviewResponse> request(Principal principal, @Positive @PathVariable Long taskId) {
        var submission = aiReviewService.request(CurrentUser.id(principal), taskId);
        return ResponseEntity.status(submission.created() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(submission.response());
    }

    @GetMapping
    public AiReviewResponse get(Principal principal, @Positive @PathVariable Long taskId) {
        return aiReviewService.get(CurrentUser.id(principal), taskId);
    }
}
