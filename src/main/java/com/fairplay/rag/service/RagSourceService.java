package com.fairplay.rag.service;

import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.exception.DeliverableException;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.rag.dto.RagSourceResponse;
import com.fairplay.rag.exception.RagException;
import com.fairplay.rag.service.RagDocumentReader.DocumentFailure;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RagSourceService {
    private final RagAccess access;
    private final DeliverableRepository deliverables;
    private final RagDocumentReader reader;

    public RagSourceResponse getSource(
            UUID userId, long teamId, long deliverableId, long expectedVersion) {
        access.requireApprovedTeamMember(userId, teamId);
        var source =
                deliverables
                        .findById(deliverableId)
                        .filter(original -> original.getTeamId() == teamId)
                        .orElseThrow(DeliverableException::notFound);
        if (source.getVersion() != expectedVersion) throw RagException.sourceChanged();
        if (!RagDocumentReader.supports(source)) throw RagException.sourceUnsupported();

        // 파일 읽기 중에는 DB 잠금을 잡지 않고 반환 직전에 현재 권한과 버전을 다시 읽는다.
        String content;
        try {
            content = reader.readNormalizedText(source);
        } catch (DocumentFailure failure) {
            access.recheckSource(userId, teamId, deliverableId, expectedVersion);
            if (failure.getCause() instanceof ApiException fileFailure) throw fileFailure;
            throw switch (failure.code()) {
                case DOCUMENT_LIMIT_EXCEEDED -> RagException.sourceTooLarge();
                default -> RagException.sourceUnreadable(failure);
            };
        }
        access.recheckSource(userId, teamId, deliverableId, expectedVersion);
        return new RagSourceResponse(
                teamId,
                deliverableId,
                expectedVersion,
                source.getTitle(),
                source.getType(),
                content);
    }
}
