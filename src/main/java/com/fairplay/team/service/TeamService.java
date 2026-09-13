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

    public TeamMembership apply(UUID userId, Long teamId) {
        Team team = getTeam(teamId);
        validateSpaceMember(team.getSpaceId(), userId);

        if (teamMembershipRepository.existsByTeamIdAndUserId(teamId, userId)) {
            throw new IllegalArgumentException("이미 해당 팀에 가입 신청했습니다.");
        }

        return teamMembershipRepository.save(new TeamMembership(
                teamId, team.getSpaceId(), userId, TeamMembershipStatus.PENDING
        ));
    }

    public TeamMembership decideApplication(
            UUID leaderId,
            Long applicationId,
            TeamMembershipStatus status
    ) {
        if (status == TeamMembershipStatus.PENDING) {
            throw new IllegalArgumentException("신청 상태는 승인 또는 거절로만 변경할 수 있습니다.");
        }

        TeamMembership application = teamMembershipRepository.findById(applicationId)
                .orElseThrow(() -> new IllegalArgumentException("팀 가입 신청을 찾을 수 없습니다."));
        Team team = getTeam(application.getTeamId());

        if (!team.getLeaderId().equals(leaderId)) {
            throw new IllegalArgumentException("팀리더만 가입 신청을 처리할 수 있습니다.");
        }

        if (application.getStatus() != TeamMembershipStatus.PENDING) {
            throw new IllegalArgumentException("이미 처리된 팀 가입 신청입니다.");
        }

        if (status == TeamMembershipStatus.APPROVED
                && teamMembershipRepository.existsBySpaceIdAndUserIdAndStatus(
                        team.getSpaceId(), application.getUserId(), TeamMembershipStatus.APPROVED)) {
            throw new IllegalArgumentException("사용자가 이미 스페이스 내 다른 팀에 소속되어 있습니다.");
        }

        application.decide(status);
        return application;
    }

    public Team assignDeputy(UUID leaderId, Long teamId, UUID deputyId) {
        Team team = getTeam(teamId);

        if (!team.getLeaderId().equals(leaderId)) {
            throw new IllegalArgumentException("팀리더만 부리더를 지정할 수 있습니다.");
        }

        if (team.getLeaderId().equals(deputyId)) {
            throw new IllegalArgumentException("팀리더는 부리더로 지정할 수 없습니다.");
        }

        if (!teamMembershipRepository.existsByTeamIdAndUserIdAndStatus(
                teamId, deputyId, TeamMembershipStatus.APPROVED)) {
            throw new IllegalArgumentException("승인된 같은 팀원만 부리더로 지정할 수 있습니다.");
        }

        team.assignDeputy(deputyId);
        return team;
    }

    private Team getTeam(Long teamId) {
        return teamRepository.findById(teamId)
                .orElseThrow(() -> new IllegalArgumentException("팀을 찾을 수 없습니다."));
    }

    private void validateSpaceMember(Long spaceId, UUID userId) {
        if (!spaceMembershipRepository.existsBySpaceIdAndUserId(spaceId, userId)) {
            throw new IllegalArgumentException("스페이스 회원만 팀 기능을 사용할 수 있습니다.");
        }
    }
}
