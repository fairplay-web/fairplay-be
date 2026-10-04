package com.fairplay.approval.controller;

import com.fairplay.approval.dto.ApprovalResponse;
import com.fairplay.approval.dto.ApproveCompletionResponse;
import com.fairplay.approval.dto.CompletionRequestResponse;
import com.fairplay.approval.dto.RejectCompletionRequest;
import com.fairplay.approval.dto.RejectCompletionResponse;
import com.fairplay.approval.dto.RequestCompletionRequest;
import com.fairplay.approval.entity.ApprovalStatus;
import com.fairplay.approval.service.ApprovalService;
import com.fairplay.auth.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ApprovalController {
    private final ApprovalService approvals;

    @PostMapping("/tasks/{taskId}/completion-requests")
    public ResponseEntity<CompletionRequestResponse> requestCompletion(Principal principal, @Positive @PathVariable Long taskId,
                                                                      @Valid @RequestBody RequestCompletionRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(approvals.requestCompletion(CurrentUser.id(principal), taskId, request.expectedVersion()));
    }

    @PostMapping("/approvals/{approvalId}/approve")
    public ApproveCompletionResponse approve(Principal principal, @Positive @PathVariable Long approvalId) {
        return approvals.approve(CurrentUser.id(principal), approvalId);
    }

    @PostMapping("/approvals/{approvalId}/reject")
    public RejectCompletionResponse reject(Principal principal, @Positive @PathVariable Long approvalId,
                                           @Valid @RequestBody RejectCompletionRequest request) {
        return approvals.reject(CurrentUser.id(principal), approvalId, request.reason());
    }

    @GetMapping("/teams/{teamId}/approvals")
    public List<ApprovalResponse> getReviewRequests(Principal principal, @Positive @PathVariable Long teamId,
                                                    @RequestParam(defaultValue = "PENDING") ApprovalStatus status) {
        return approvals.getReviewRequests(CurrentUser.id(principal), teamId, status);
    }

    @GetMapping("/tasks/{taskId}/approvals")
    public List<ApprovalResponse> getHistory(Principal principal, @Positive @PathVariable Long taskId) {
        return approvals.getHistory(CurrentUser.id(principal), taskId);
    }
}
