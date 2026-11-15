package com.fairplay.report.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.report.dto.ReportResponse;
import com.fairplay.report.dto.ReportEvidenceResponse;
import com.fairplay.report.dto.SpaceReportResponse;
import com.fairplay.report.service.SpaceReportService;
import com.fairplay.report.service.ReportEvidenceService;
import com.fairplay.report.entity.ReportWeights;
import com.fairplay.report.service.TeamReportService;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.node.NullNode;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ReportController {
    private final TeamReportService teamReportService;
    private final ReportEvidenceService reportEvidenceService;
    private final SpaceReportService spaceReportService;

    @GetMapping("/spaces/{spaceId}/reports")
    public SpaceReportResponse management(Principal principal, @Positive @PathVariable Long spaceId) {
        return spaceReportService.get(CurrentUser.id(principal), spaceId);
    }

    @PostMapping("/spaces/{spaceId}/reports")
    public SpaceReportResponse generateAll(Principal principal, @Positive @PathVariable Long spaceId,
                                         @RequestBody(required = false) ReportWeights weights) {
        return spaceReportService.generate(CurrentUser.id(principal), spaceId, weights);
    }

    @PostMapping("/spaces/{spaceId}/reports/publish")
    public SpaceReportResponse publishAll(Principal principal, @Positive @PathVariable Long spaceId) {
        return spaceReportService.publish(CurrentUser.id(principal), spaceId);
    }

    @GetMapping("/teams/{teamId}/report/evidence")
    public ReportEvidenceResponse evidence(Principal principal, @Positive @PathVariable Long teamId,
                                           @RequestParam(required = false) UUID userId) {
        return reportEvidenceService.get(CurrentUser.id(principal), teamId, userId);
    }

    @PostMapping("/teams/{teamId}/report")
    public ResponseEntity<ReportResponse> generate(Principal principal, @Positive @PathVariable Long teamId,
                                                 @RequestBody(required = false) ReportWeights weights) {
        var creation = teamReportService.generate(CurrentUser.id(principal), teamId, weights);
        return ResponseEntity.status(creation.created() ? HttpStatus.CREATED : HttpStatus.OK).body(creation.response());
    }

    @GetMapping("/teams/{teamId}/report")
    public ResponseEntity<?> get(Principal principal, @Positive @PathVariable Long teamId) {
        ReportResponse report = teamReportService.get(CurrentUser.id(principal), teamId);
        return ResponseEntity.ok(report == null ? NullNode.getInstance() : report);
    }

    @PostMapping("/reports/{reportId}/publish")
    public ReportResponse publish(Principal principal, @Positive @PathVariable Long reportId) {
        return teamReportService.publish(CurrentUser.id(principal), reportId);
    }
}
