package com.fairplay.evaluation.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.request.SavePeerResponseRequest;
import com.fairplay.evaluation.dto.request.UpdateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.response.EvaluationRoundResponse;
import com.fairplay.evaluation.dto.response.ManagerPeerEvaluationResponse;
import com.fairplay.evaluation.dto.response.MidFeedbackResponse;
import com.fairplay.evaluation.dto.response.PeerResponse;
import com.fairplay.evaluation.dto.response.PeerSubmissionResponse;
import com.fairplay.evaluation.dto.response.PeerTargetResponse;
import com.fairplay.evaluation.service.EvaluationRoundService;
import com.fairplay.evaluation.service.ManagerPeerEvaluationService;
import com.fairplay.evaluation.service.MidFeedbackService;
import com.fairplay.evaluation.service.PeerEvaluationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class EvaluationRoundController {
    private final EvaluationRoundService evaluationRoundService;
    private final MidFeedbackService midFeedbackService;
    private final PeerEvaluationService peerEvaluationService;
    private final ManagerPeerEvaluationService managerPeerEvaluationService;

    @GetMapping("/spaces/{spaceId}/evaluation-rounds")
    public List<EvaluationRoundResponse> list(Principal principal, @Positive @PathVariable Long spaceId) {
        return evaluationRoundService.list(CurrentUser.id(principal), spaceId);
    }

    @PostMapping("/spaces/{spaceId}/evaluation-rounds")
    public ResponseEntity<EvaluationRoundResponse> create(Principal principal, @Positive @PathVariable Long spaceId,
                                                           @Valid @RequestBody CreateEvaluationRoundRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(evaluationRoundService.create(CurrentUser.id(principal), spaceId, request));
    }

    @PatchMapping("/evaluation-rounds/{roundId}")
    public EvaluationRoundResponse update(Principal principal, @Positive @PathVariable Long roundId,
                                          @Valid @RequestBody UpdateEvaluationRoundRequest request) {
        return evaluationRoundService.update(CurrentUser.id(principal), roundId, request);
    }

    @PostMapping("/evaluation-rounds/{roundId}/open")
    public EvaluationRoundResponse open(Principal principal, @Positive @PathVariable Long roundId) {
        return evaluationRoundService.open(CurrentUser.id(principal), roundId);
    }

    @GetMapping("/evaluation-rounds/{roundId}/targets")
    public List<PeerTargetResponse> targets(Principal principal, @Positive @PathVariable Long roundId) {
        return peerEvaluationService.getTargets(CurrentUser.id(principal), roundId);
    }

    @GetMapping("/teams/{teamId}/mid-feedback")
    public MidFeedbackResponse midFeedback(Principal principal, @Positive @PathVariable Long teamId) {
        return midFeedbackService.getFeedback(CurrentUser.id(principal), teamId);
    }

    @GetMapping("/evaluation-rounds/{roundId}/responses/me")
    public List<PeerResponse> responses(Principal principal, @Positive @PathVariable Long roundId) {
        return peerEvaluationService.getMyResponses(CurrentUser.id(principal), roundId);
    }

    @GetMapping("/evaluation-rounds/{roundId}/teams/{teamId}/responses")
    public ManagerPeerEvaluationResponse managerResponses(Principal principal, @Positive @PathVariable Long roundId,
                                                          @Positive @PathVariable Long teamId) {
        return managerPeerEvaluationService.getResponses(CurrentUser.id(principal), roundId, teamId);
    }

    @PutMapping("/evaluation-rounds/{roundId}/responses/{targetId}")
    public PeerResponse save(Principal principal, @Positive @PathVariable Long roundId, @PathVariable UUID targetId,
                             @Valid @RequestBody SavePeerResponseRequest request) {
        return peerEvaluationService.saveResponse(CurrentUser.id(principal), roundId, targetId, request);
    }

    @PostMapping("/evaluation-rounds/{roundId}/submit")
    public PeerSubmissionResponse submit(Principal principal, @Positive @PathVariable Long roundId) {
        return peerEvaluationService.submit(CurrentUser.id(principal), roundId);
    }
}
