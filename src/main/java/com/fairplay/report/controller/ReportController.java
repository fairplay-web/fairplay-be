package com.fairplay.report.controller;

import com.fasterxml.jackson.databind.node.NullNode;
import com.fairplay.auth.security.CurrentUser;
import com.fairplay.report.dto.ReportResponse;
import com.fairplay.report.service.ReportService;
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
@RequestMapping("/api")
@RequiredArgsConstructor
public class ReportController {
    private final ReportService reports;

    @PostMapping("/teams/{teamId}/report")
    public ResponseEntity<ReportResponse> generate(Principal principal, @Positive @PathVariable Long teamId) {
        var creation = reports.generate(CurrentUser.id(principal), teamId);
        return ResponseEntity.status(creation.created() ? HttpStatus.CREATED : HttpStatus.OK).body(creation.response());
    }

    @GetMapping("/teams/{teamId}/report")
    public ResponseEntity<?> get(Principal principal, @Positive @PathVariable Long teamId) {
        ReportResponse report = reports.get(CurrentUser.id(principal), teamId);
        return ResponseEntity.ok(report == null ? NullNode.getInstance() : report);
    }

    @PostMapping("/reports/{reportId}/publish")
    public ReportResponse publish(Principal principal, @Positive @PathVariable Long reportId) {
        return reports.publish(CurrentUser.id(principal), reportId);
    }
}
