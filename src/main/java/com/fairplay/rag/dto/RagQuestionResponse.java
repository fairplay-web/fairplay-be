package com.fairplay.rag.dto;

import com.fairplay.deliverable.entity.DeliverableType;

import java.util.List;

/**
 * @param answerable 질문 대상의 사실·명시 상태로 안내 가능함을 뜻하며 실제 값·현재 현황의 확정을 뜻하지 않는다.
 */
public record RagQuestionResponse(
        long teamId,
        boolean answerable,
        String reason,
        String answer,
        List<Reference> references,
        List<String> limitations) {
    public static final String NO_EVIDENCE = "등록된 자료에서 확인할 수 없습니다";

    public static RagQuestionResponse unavailable(long teamId, String reason) {
        return new RagQuestionResponse(teamId, false, reason, NO_EVIDENCE, List.of(), List.of());
    }

    public record Reference(
            String sourceId,
            long deliverableId,
            long deliverableVersion,
            String title,
            DeliverableType type,
            String sourceUrl,
            List<String> headingPath,
            int startLine,
            int endLine,
            String quote,
            Integer pageNumber) {}
}
