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
import com.fairplay.team.repository.TeamMembershipWorkRepository;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ManagerDashboardMemberService {
    private final SpaceRepository spaceRepository;
    private final MembershipAccess membershipAccess;
    private final ManagerDashboardMemberRepository memberRepository;
    private final TeamMembershipWorkRepository workRepository;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<ManagerDashboardMemberResponse> getMembers(UUID managerId, Long spaceId) {
        Space space = spaceRepository.findById(spaceId).orElseThrow(SpaceException::spaceNotFound);
        membershipAccess.requireSpaceManager(spaceId, managerId);
        List<Participant> participants = memberRepository.findParticipants(spaceId);
        List<Long> teamIds = participants.stream().map(Participant::getTeamId).filter(Objects::nonNull)
                .distinct().toList();
        Set<MemberTeam> dependencies = teamIds.isEmpty() ? Set.of()
                : workRepository.findTaskDependencies(teamIds).stream()
                    .map(dependency -> new MemberTeam(dependency.getTeamId(), dependency.getUserId()))
                    .collect(Collectors.toSet());
        return participants.stream().map(participant -> memberResponse(participant, managerId, space, dependencies))
                .toList();
    }

    private ManagerDashboardMemberResponse memberResponse(Participant participant, UUID managerId, Space space,
                                                          Set<MemberTeam> dependencies) {
        ManagerDashboardMemberTeamResponse team = participant.getTeamId() == null ? null
                : new ManagerDashboardMemberTeamResponse(participant.getTeamId(), participant.getTeamName(),
                    participant.getUserId().equals(participant.getLeaderId()) ? Role.LEADER : Role.MEMBER);
        boolean canRemove = participant.getRole() == SpaceMemberRole.USER
                && !managerId.equals(participant.getUserId()) && space.getMembershipLockedAt() == null
                && (team == null || team.role() != Role.LEADER)
                && !dependencies.contains(new MemberTeam(participant.getTeamId(), participant.getUserId()));
        return new ManagerDashboardMemberResponse(participant.getUserId(), participant.getName(), participant.getRole(),
                participant.getJoinedAt(), team, canRemove);
    }

    private record MemberTeam(Long teamId, UUID userId) { }
}
