package com.fairplay.team.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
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
    private final MembershipAccess access;

    @Transactional(readOnly = true)
    public List<Team> getTeams(UUID userId, Long spaceId) {
        access.requireSpaceMember(spaceId, userId);
        return teamRepository.findBySpaceId(spaceId);
    }

    public Team createTeam(UUID userId, Long spaceId, String name) {
        access.requireSpaceMember(spaceId, userId);

        if (teamMembershipRepository.existsBySpaceIdAndUserIdAndStatus(
                spaceId, userId, TeamMembershipStatus.APPROVED)) {
            throw TeamException.alreadyTeamMember();
        }

        Team savedTeam = teamRepository.save(new Team(spaceId, name, userId));
        teamMembershipRepository.save(new TeamMembership(
                savedTeam.getId(), spaceId, userId, TeamMembershipStatus.APPROVED
        ));

        return savedTeam;
    }

    public TeamMembership apply(UUID userId, Long teamId) {
        Team team = getTeam(teamId);
        access.requireSpaceMember(team.getSpaceId(), userId);

        if (teamMembershipRepository.existsByTeamIdAndUserId(teamId, userId)) {
            throw TeamException.applicationConflict();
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
        TeamMembership application = teamMembershipRepository.findById(applicationId)
                .orElseThrow(TeamException::applicationNotFound);
        Team team = getTeam(application.getTeamId());

        access.requireTeamLeader(team, leaderId);
        if (status == TeamMembershipStatus.PENDING) {
            throw TeamException.invalidDecision();
        }

        if (application.getStatus() != TeamMembershipStatus.PENDING) {
            throw TeamException.alreadyDecided();
        }

        if (status == TeamMembershipStatus.APPROVED
                && teamMembershipRepository.existsBySpaceIdAndUserIdAndStatus(
                        team.getSpaceId(), application.getUserId(), TeamMembershipStatus.APPROVED)) {
            throw TeamException.alreadyTeamMember();
        }

        application.decide(status);
        return application;
    }

    public Team assignDeputy(UUID leaderId, Long teamId, UUID deputyId) {
        Team team = getTeam(teamId);

        access.requireTeamLeader(team, leaderId);

        if (team.getLeaderId().equals(deputyId)) {
            throw TeamException.invalidDeputy();
        }

        if (!teamMembershipRepository.existsByTeamIdAndUserIdAndStatus(
                teamId, deputyId, TeamMembershipStatus.APPROVED)) {
            throw TeamException.invalidDeputy();
        }

        team.assignDeputy(deputyId);
        return team;
    }

    private Team getTeam(Long teamId) {
        return teamRepository.findById(teamId)
                .orElseThrow(TeamException::teamNotFound);
    }
}
