package com.fairplay.rag.dto;

import com.fairplay.deliverable.entity.DeliverableType;
import java.util.List;

public record RagQuestionResponse(long teamId, boolean answerable, String reason, String clarification,
                                  List<Part> parts, List<Reference> references, List<String> limitations) {
    public static RagQuestionResponse unavailable(long teamId, String reason) {
        return new RagQuestionResponse(teamId, false, reason, null, List.of(), List.of(), List.of());
    }
    public static RagQuestionResponse clarify(long teamId, String question) {
        return new RagQuestionResponse(teamId, false, "CLARIFICATION_REQUIRED", question, List.of(), List.of(), List.of());
    }
    public record Part(String text, List<String> referenceIds) {}
    public record Reference(String id, long deliverableId, long deliverableVersion, String title,
                            DeliverableType type, String format, String sourceUrl, String originalUrl,
                            List<String> headingPath, int startLine, int endLine, Integer pageNumber, String quote) {
        public Reference withFormat(String format) {
            return new Reference(id, deliverableId, deliverableVersion, title, type, format, sourceUrl, originalUrl,
                    headingPath, startLine, endLine, pageNumber, quote);
        }
    }
}
