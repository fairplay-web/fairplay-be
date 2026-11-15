package com.fairplay.teamhome.service;

import com.fairplay.common.api.ApiException;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import com.fairplay.teamhome.dto.HomePreferencesResponse;
import com.fairplay.teamhome.dto.UpdateHomePreferencesRequest;
import com.fairplay.teamhome.entity.HomePreferences;
import com.fairplay.teamhome.repository.HomePreferencesRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class HomePreferencesService {
    private final HomePreferencesRepository homePreferencesRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final TeamRepository teamRepository;
    private final TeamLifecycleGuard teamLifecycleGuard;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public HomePreferencesResponse get(UUID userId, Long teamId) {
        requireTeam(teamId);
        TeamMembership membership = teamMembershipRepository.findByTeamIdAndUserId(teamId, userId)
                .orElseThrow(ApiException::forbidden);
        requireApproved(membership);
        return response(teamId, homePreferencesRepository.findById(membership.getId())
                .orElseGet(() -> new HomePreferences(membership.getId())));
    }

    public HomePreferencesResponse update(UUID userId, Long teamId, UpdateHomePreferencesRequest request) {
        teamLifecycleGuard.acquireSharedTeamLock(teamId);
        requireTeam(teamId);
        // The existing membership serializes the first insert too; different fields are never overwritten.
        TeamMembership membership = teamMembershipRepository.findByTeamIdAndUserIdForUpdate(teamId, userId)
                .orElseThrow(ApiException::forbidden);
        requireApproved(membership);
        HomePreferences current = homePreferencesRepository.findById(membership.getId())
                .orElseGet(() -> new HomePreferences(membership.getId()));
        current.revise(request);
        return response(teamId, homePreferencesRepository.save(current));
    }

    private void requireTeam(Long teamId) {
        if (!teamRepository.existsById(teamId)) throw TeamException.teamNotFound();
    }

    private void requireApproved(TeamMembership membership) {
        if (membership.getStatus() != TeamMembershipStatus.APPROVED) throw ApiException.forbidden();
    }

    private HomePreferencesResponse response(Long teamId, HomePreferences current) {
        return new HomePreferencesResponse(teamId, current.getWidgets(), current.getMemo());
    }
}
