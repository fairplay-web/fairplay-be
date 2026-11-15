package com.fairplay.dashboard.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.dashboard.dto.ManagerDashboardMemberResponse;
import com.fairplay.dashboard.dto.ManagerDashboardMemberTeamResponse;
import com.fairplay.dashboard.repository.ManagerDashboardMemberRepository;
import com.fairplay.dashboard.repository.ManagerDashboardMemberRepository.Participant;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.team.dto.response.TeamMemberResponse.Role;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ManagerDashboardMemberQueryService {
    private final SpaceRepository spaceRepository;
    private final MembershipAccess membershipAccess;
    private final ManagerDashboardMemberRepository managerDashboardMemberRepository;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<ManagerDashboardMemberResponse> getMembers(UUID managerId, Long spaceId) {
        Space space = spaceRepository.findById(spaceId).orElseThrow(SpaceException::spaceNotFound);
        membershipAccess.requireSpaceManager(spaceId, managerId);
        return managerDashboardMemberRepository.findParticipants(spaceId).stream()
                .map(participant -> memberResponse(participant, managerId, space))
                .toList();
    }

    private ManagerDashboardMemberResponse memberResponse(Participant participant, UUID managerId, Space space) {
        ManagerDashboardMemberTeamResponse team = participant.getTeamId() == null ? null
                : new ManagerDashboardMemberTeamResponse(participant.getTeamId(), participant.getTeamName(),
                    participant.getUserId().equals(participant.getLeaderId()) ? Role.LEADER : Role.MEMBER);
        boolean canRemove = participant.getRole() == SpaceMemberRole.USER
                && !managerId.equals(participant.getUserId()) && space.getMembershipLockedAt() == null
                && (team == null || team.role() != Role.LEADER)
                && !participant.getHasTaskAssignments();
        return new ManagerDashboardMemberResponse(participant.getUserId(), participant.getName(), participant.getRole(),
                participant.getJoinedAt(), team, canRemove);
    }
}
