package com.fairplay.ai.controller;

import com.fairplay.ai.dto.AiEvaluationResponse;
import com.fairplay.ai.service.AiEvaluationService;
import com.fairplay.auth.security.CurrentUser;
import com.fairplay.common.api.ApiException;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/tasks")
public class AiEvaluationController {
    private final AiEvaluationService evaluations;
    @GetMapping("/{taskId}/ai-evaluation")
    public AiEvaluationResponse get(Principal principal, @Positive @PathVariable Long taskId) {
        return evaluations.get(CurrentUser.id(principal), taskId);
    }

    @PostMapping(value = "/{taskId}/ai-evaluation/retry", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<AiEvaluationResponse> retry(Principal principal, @Positive @PathVariable Long taskId,
            @RequestBody(required = false) byte[] body) {
        if (body != null && body.length > 0) throw ApiException.invalidRequest();
        return ResponseEntity.accepted().body(evaluations.retry(CurrentUser.id(principal), taskId));
    }
}
