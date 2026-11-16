package com.fairplay.deliverable.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.deliverable.dto.DeliverableResponse;
import com.fairplay.deliverable.dto.DeliverableSearchRequest;
import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.exception.DeliverableException;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.deliverable.repository.DeliverableSearchSpecification;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.rag.exception.RagException;
import com.fairplay.task.exception.TaskException;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.entity.Team;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamRepository;
import java.io.InputStream;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DeliverableQueryService {
    private final DeliverableRepository deliverableRepository;
    private final MembershipAccess membershipAccess;
    private final TaskRepository taskRepository;
    private final TeamRepository teamRepository;
    private final LocalFileStore localFileStore;

    public List<DeliverableResponse> getDeliverables(UUID currentUserId, Long teamId, Long taskId, int page, int size) {
        return getDeliverables(currentUserId, teamId, taskId, page, size, DeliverableSearchRequest.defaults());
    }

    public List<DeliverableResponse> getDeliverables(UUID currentUserId, Long teamId, Long taskId, int page, int size,
            DeliverableSearchRequest search) {
        Team team = getExistingTeam(teamId);
        membershipAccess.requireTeamReadAccess(team, currentUserId);
        if (taskId != null) {
            var task = taskRepository.findById(taskId).orElseThrow(TaskException::notFound);
            if (!teamId.equals(task.getTeamId())) {
                throw DeliverableException.teamMismatch();
            }
            if (search.isUnlinkedOnly()) {
                throw DeliverableException.invalidRequest();
            }
        }
        var deliverablePage = deliverableRepository.findAll(DeliverableSearchSpecification.matching(teamId, taskId, search),
                PageRequest.of(page, size, search.sortOrder()));
        return deliverablePage.stream().map(DeliverableResponse::from).toList();
    }

    public DeliverableResponse getDeliverable(UUID currentUserId, Long deliverableId, Long expectedVersion) {
        return DeliverableResponse.from(findReadableDeliverable(currentUserId, deliverableId, expectedVersion));
    }

    public Download downloadDeliverableFile(UUID currentUserId, Long deliverableId) {
        return downloadDeliverableFile(currentUserId, deliverableId, null);
    }

    public Download downloadDeliverableFile(UUID currentUserId, Long deliverableId, Long expectedVersion) {
        Deliverable deliverable = findReadableDeliverable(currentUserId, deliverableId, expectedVersion);
        if (deliverable.getType() != DeliverableType.FILE) {
            throw DeliverableException.invalidType();
        }
        return new Download(localFileStore.open(deliverable.getFileKey()), deliverable.getOriginalFilename(),
                deliverable.getContentType(), deliverable.getSizeBytes());
    }

    private Deliverable findReadableDeliverable(UUID currentUserId, Long deliverableId, Long expectedVersion) {
        Deliverable deliverable = deliverableRepository.findById(deliverableId)
                .orElseThrow(DeliverableException::notFound);
        membershipAccess.requireTeamReadAccess(getExistingTeam(deliverable.getTeamId()), currentUserId);
        if (expectedVersion != null && !expectedVersion.equals(deliverable.getVersion())) {
            throw RagException.sourceChanged();
        }
        return deliverable;
    }

    private Team getExistingTeam(Long teamId) {
        return teamRepository.findById(teamId).orElseThrow(TeamException::teamNotFound);
    }

    public record Download(InputStream stream, String filename, String contentType, long sizeBytes) {}
}
