package com.fairplay.rag.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.rag.dto.RagSource;
import com.fairplay.rag.exception.RagException;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.repository.SpaceMembershipRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class RagAccess {
    private final TeamRepository teams;
    private final MembershipAccess membershipAccess;
    private final DeliverableRepository deliverables;
    private final SpaceMembershipRepository spaceMembers;

    @Transactional(readOnly = true)
    public void requireReadAccess(UUID userId, long teamId) {
        var team = teams.findById(teamId).orElseThrow(TeamException::teamNotFound);
        if (!spaceMembers.existsBySpaceIdAndUserIdAndRole(team.getSpaceId(), userId, SpaceMemberRole.MANAGER)) {
            membershipAccess.requireApprovedTeamMember(teamId, userId);
        }
    }

    @Transactional(readOnly = true)
    public void recheck(UUID userId, long teamId, Collection<RagSource> sources) {
        requireReadAccess(userId, teamId);
        var sourceIds = sources.stream().map(RagSource::deliverableId).distinct().toList();
        var originals =
                deliverables.findSourceVersionsByIdIn(sourceIds).stream()
                        .collect(Collectors.toMap(source -> source.getId(), source -> source));
        for (RagSource source : sources) {
            var original = originals.get(source.deliverableId());
            if (original == null
                    || original.getTeamId() != teamId
                    || original.getVersion() != source.deliverableVersion()) {
                throw RagException.sourceChanged();
            }
        }
    }

    @Transactional(readOnly = true)
    public void recheckSource(UUID userId, long teamId, long deliverableId, long expectedVersion) {
        requireReadAccess(userId, teamId);
        requireCurrentSource(teamId, deliverableId, expectedVersion);
    }

    private void requireCurrentSource(long teamId, long deliverableId, long expectedVersion) {
        var original =
                deliverables.findById(deliverableId).orElseThrow(RagException::sourceChanged);
        if (original.getTeamId() != teamId || original.getVersion() != expectedVersion)
            throw RagException.sourceChanged();
    }
}
