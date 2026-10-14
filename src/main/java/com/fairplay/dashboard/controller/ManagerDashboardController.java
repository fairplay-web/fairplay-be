package com.fairplay.dashboard.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.dashboard.dto.ManagerDashboardResponse;
import com.fairplay.dashboard.service.ManagerDashboardService;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/spaces")
@RequiredArgsConstructor
public class ManagerDashboardController {
    private final ManagerDashboardService dashboardService;

    @GetMapping("/{spaceId}/manager-dashboard")
    public ManagerDashboardResponse getDashboard(Principal principal, @Positive @PathVariable Long spaceId,
                                                 @Positive @RequestParam(required = false) Long teamId) {
        return dashboardService.getDashboard(CurrentUser.id(principal), spaceId, teamId);
    }
}
