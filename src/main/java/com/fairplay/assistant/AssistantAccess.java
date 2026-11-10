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

    public AssistantContext resolveAuthorizedContext(UUID userId, long spaceId, View requestedView,
                                                      Scope requestedScope, Long requestedTeamId) {
        if (!spaces.existsById(spaceId)) throw SpaceException.spaceNotFound();
        var membership = spaceMembers.findBySpaceIdAndUserId(spaceId, userId).orElseThrow(ApiException::forbidden);
        boolean isManager = membership.getRole() == SpaceMemberRole.MANAGER;
        View view = requestedView == null ? (isManager ? View.MANAGER : View.MEMBER) : requestedView;
        if (view == View.MANAGER && !isManager) throw ApiException.forbidden();
        validateRequestedTeam(spaceId, requestedTeamId);
        if (view == View.MANAGER) {
            Scope scope = requestedScope == null ? Scope.SPACE : requestedScope;
            validateManagerScope(scope, requestedTeamId);
            return new AssistantContext(userId, spaceId, view, scope, requestedTeamId);
        }

        Long ownTeamId = teamMembers.findBySpaceIdAndUserIdOrderByTeamIdAsc(spaceId, userId).stream()
                .filter(member -> member.getStatus() == TeamMembershipStatus.APPROVED)
                .map(member -> member.getTeamId())
                .findFirst().orElse(null);
        if (requestedTeamId != null && !requestedTeamId.equals(ownTeamId)) throw ApiException.forbidden();

        Scope scope = requestedScope;
        if (scope == null) scope = ownTeamId == null ? Scope.SPACE : Scope.MY;
        if (scope == Scope.SPACE && ownTeamId != null) throw ApiException.invalidRequest();
        if (scope == Scope.TEAM && ownTeamId == null) throw ApiException.forbidden();
        return new AssistantContext(userId, spaceId, view, scope, ownTeamId);
    }

    private void validateRequestedTeam(long spaceId, Long requestedTeamId) {
        if (requestedTeamId == null) return;
        var team = teams.findById(requestedTeamId).orElseThrow(TeamException::teamNotFound);
        if (!team.getSpaceId().equals(spaceId)) throw ApiException.forbidden();
    }

    private void validateManagerScope(Scope scope, Long requestedTeamId) {
        if (scope == Scope.MY || (scope == Scope.SPACE && requestedTeamId != null)
                || (scope == Scope.TEAM && requestedTeamId == null)) {
            throw ApiException.invalidRequest();
        }
    }
}
