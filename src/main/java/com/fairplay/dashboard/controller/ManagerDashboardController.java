package com.fairplay.dashboard.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.dashboard.dto.ManagerDashboardMemberResponse;
import com.fairplay.dashboard.dto.ManagerDashboardResponse;
import com.fairplay.dashboard.service.ManagerDashboardMemberQueryService;
import com.fairplay.dashboard.service.ManagerDashboardService;
import com.fairplay.space.service.SpaceMembershipRemovalService;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/spaces")
@RequiredArgsConstructor
public class ManagerDashboardController {
    private final ManagerDashboardService managerDashboardService;
    private final ManagerDashboardMemberQueryService managerDashboardMemberQueryService;
    private final SpaceMembershipRemovalService spaceMembershipRemovalService;

    @GetMapping("/{spaceId}/manager-dashboard")
    public ManagerDashboardResponse getDashboard(Principal principal, @Positive @PathVariable Long spaceId,
                                                 @Positive @RequestParam(required = false) Long teamId) {
        return managerDashboardService.getDashboard(CurrentUser.id(principal), spaceId, teamId);
    }

    @GetMapping("/{spaceId}/manager-dashboard/members")
    public List<ManagerDashboardMemberResponse> getMembers(Principal principal, @Positive @PathVariable Long spaceId) {
        return managerDashboardMemberQueryService.getMembers(CurrentUser.id(principal), spaceId);
    }

    @DeleteMapping("/{spaceId}/manager-dashboard/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeMember(Principal principal, @Positive @PathVariable Long spaceId,
                             @PathVariable("userId") UUID targetUserId) {
        spaceMembershipRemovalService.removeMember(CurrentUser.id(principal), spaceId, targetUserId);
    }
}
