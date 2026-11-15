package com.fairplay.dashboard.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.dashboard.dto.MemberTaskContributionResponse;
import com.fairplay.dashboard.service.MemberContributionService;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/teams")
@RequiredArgsConstructor
public class MemberContributionController {
    private final MemberContributionService memberContributionService;

    @GetMapping("/{teamId}/members/{userId}/contributions")
    public List<MemberTaskContributionResponse> getContributions(Principal principal, @Positive @PathVariable Long teamId,
                                                                @PathVariable UUID userId) {
        return memberContributionService.getContributions(CurrentUser.id(principal), teamId, userId);
    }
}
