package com.fairplay.rag.service;

import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.exception.DeliverableException;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.rag.dto.RagSourceResponse;
import com.fairplay.rag.exception.RagException;
import com.fairplay.rag.repository.RagChunkRepository;
import com.fairplay.rag.service.RagDocumentReader.DocumentFailure;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RagSourceService {
    private final RagAccess ragAccess;
    private final DeliverableRepository deliverableRepository;
    private final RagDocumentReader ragDocumentReader;
    private final RagChunkRepository ragChunkRepository;

    public RagSourceResponse getSource(
            UUID userId, long teamId, long deliverableId, long expectedVersion, Integer pageNumber) {
        ragAccess.requireReadAccess(userId, teamId);
        var source =
                deliverableRepository
                        .findById(deliverableId)
                        .filter(original -> original.getTeamId() == teamId)
                        .orElseThrow(DeliverableException::notFound);
        if (source.getVersion() != expectedVersion) throw RagException.sourceChanged();
        if (!RagDocumentReader.supports(source)) throw RagException.sourceUnsupported();

        // 파일 읽기 중에는 DB 잠금을 잡지 않고 반환 직전에 현재 권한과 버전을 다시 읽는다.
        String content;
        Integer responsePage = null;
        try {
            if (RagDocumentReader.isPdf(source)) {
                var page = ragChunkRepository.findPdfPage(deliverableId, expectedVersion, pageNumber)
                        .orElseThrow(() -> pageNumber == null
                                ? RagException.sourceUnreadable(null) : RagException.sourcePageNotFound());
                content = page.content();
                responsePage = page.number();
            } else {
                if (pageNumber != null) throw ApiException.invalidRequest();
                content = RagDocumentReader.isDocx(source)
                        ? ragChunkRepository.findDocxText(deliverableId, expectedVersion)
                                .orElseThrow(() -> RagException.sourceUnreadable(null))
                        : ragDocumentReader.readNormalizedText(source);
            }
        } catch (DocumentFailure failure) {
            ragAccess.recheckSource(userId, teamId, deliverableId, expectedVersion);
            if (failure.getCause() instanceof ApiException fileFailure) throw fileFailure;
            throw switch (failure.code()) {
                case DOCUMENT_LIMIT_EXCEEDED -> RagException.sourceTooLarge();
                default -> RagException.sourceUnreadable(failure);
            };
        } catch (ApiException failure) {
            ragAccess.recheckSource(userId, teamId, deliverableId, expectedVersion);
            throw failure;
        }
        ragAccess.recheckSource(userId, teamId, deliverableId, expectedVersion);
        return new RagSourceResponse(
                teamId,
                deliverableId,
                expectedVersion,
                source.getTitle(),
                source.getType(),
                content,
                responsePage);
    }
}
