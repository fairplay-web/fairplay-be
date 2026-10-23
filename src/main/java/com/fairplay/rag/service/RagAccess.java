package com.fairplay.rag.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.rag.dto.RagSource;
import com.fairplay.rag.exception.RagException;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RagAccess {
    private final TeamRepository teams;
    private final MembershipAccess membershipAccess;
    private final DeliverableRepository deliverables;

    @Transactional(readOnly = true)
    public void requireApprovedTeamMember(UUID userId, long teamId) {
        if (!teams.existsById(teamId)) throw TeamException.teamNotFound();
        membershipAccess.requireApprovedTeamMember(teamId, userId);
    }

    @Transactional(readOnly = true)
    public void recheck(UUID userId, long teamId, Collection<RagSource> sources) {
        requireApprovedTeamMember(userId, teamId);
        for (RagSource source : sources) {
            requireCurrentSource(teamId, source.deliverableId(), source.deliverableVersion());
        }
    }

    @Transactional(readOnly = true)
    public void recheckSource(UUID userId, long teamId, long deliverableId, long expectedVersion) {
        requireApprovedTeamMember(userId, teamId);
        requireCurrentSource(teamId, deliverableId, expectedVersion);
    }

    private void requireCurrentSource(long teamId, long deliverableId, long expectedVersion) {
        var original =
                deliverables.findById(deliverableId).orElseThrow(RagException::sourceChanged);
        if (original.getTeamId() != teamId || original.getVersion() != expectedVersion)
            throw RagException.sourceChanged();
    }
}
