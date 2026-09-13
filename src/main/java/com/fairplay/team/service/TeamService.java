package com.fairplay.team.service;

import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class TeamService {

    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final SpaceMembershipRepository spaceMembershipRepository;

    @Transactional(readOnly = true)
    public List<Team> getTeams(UUID userId, Long spaceId) {
        validateSpaceMember(spaceId, userId);
        return teamRepository.findBySpaceId(spaceId);
    }

    public Team createTeam(UUID userId, Long spaceId, String name) {
        validateSpaceMember(spaceId, userId);

        if (teamMembershipRepository.existsBySpaceIdAndUserIdAndStatus(
                spaceId, userId, TeamMembershipStatus.APPROVED)) {
            throw new IllegalArgumentException("이미 스페이스 내 팀에 소속되어 있습니다.");
        }

        Team savedTeam = teamRepository.save(new Team(spaceId, name, userId));
        teamMembershipRepository.save(new TeamMembership(
                savedTeam.getId(), spaceId, userId, TeamMembershipStatus.APPROVED
        ));

        return savedTeam;
    }

    private void validateSpaceMember(Long spaceId, UUID userId) {
        if (!spaceMembershipRepository.existsBySpaceIdAndUserId(spaceId, userId)) {
            throw new IllegalArgumentException("스페이스 회원만 팀 기능을 사용할 수 있습니다.");
        }
    }
}
