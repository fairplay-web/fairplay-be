package com.fairplay.assistant;

import com.fairplay.assistant.AssistantContext.Scope;
import com.fairplay.assistant.AssistantContext.View;
import com.fairplay.common.api.ApiException;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AssistantAccess {
    private final SpaceRepository spaces;
    private final SpaceMembershipRepository spaceMembers;
    private final TeamRepository teams;
    private final TeamMembershipRepository teamMembers;

    public AssistantContext resolve(UUID userId, long spaceId, View requestedView, Scope requestedScope, Long requestedTeamId) {
        if (!spaces.existsById(spaceId)) throw SpaceException.spaceNotFound();
        var membership = spaceMembers.findBySpaceIdAndUserId(spaceId, userId).orElseThrow(ApiException::forbidden);
        boolean manager = membership.getRole() == SpaceMemberRole.MANAGER;
        View view = requestedView == null ? (manager ? View.MANAGER : View.MEMBER) : requestedView;
        if (view == View.MANAGER && !manager) throw ApiException.forbidden();
        Long ownTeamId = teamMembers.findBySpaceIdAndUserIdOrderByTeamIdAsc(spaceId, userId).stream()
                .filter(member -> member.getStatus() == TeamMembershipStatus.APPROVED)
                .map(member -> member.getTeamId()).findFirst().orElse(null);
        Scope scope = requestedScope == null
                ? (view == View.MANAGER || ownTeamId == null ? Scope.SPACE : Scope.MY) : requestedScope;
        Long teamId = requestedTeamId;
        if (teamId != null) {
            var team = teams.findById(teamId).orElseThrow(TeamException::teamNotFound);
            if (!team.getSpaceId().equals(spaceId)) throw ApiException.forbidden();
        }
        if (view == View.MANAGER) {
            if (scope == Scope.MY || (scope == Scope.SPACE && teamId != null)
                    || (scope == Scope.TEAM && teamId == null)) throw ApiException.invalidRequest();
        } else {
            if (teamId != null && !teamId.equals(ownTeamId)) throw ApiException.forbidden();
            if (scope == Scope.SPACE) {
                if (ownTeamId != null || teamId != null) throw ApiException.invalidRequest();
            } else {
                teamId = ownTeamId;
                if (scope == Scope.TEAM && teamId == null) throw ApiException.forbidden();
            }
        }
        return new AssistantContext(userId, spaceId, view, scope, teamId);
    }
}
