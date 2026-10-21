package com.fairplay.taskcomment.dto.response;

import com.fairplay.taskcomment.entity.TaskComment;
import java.time.LocalDateTime;
import java.util.UUID;

public record TaskCommentResponse(
        Long id,
        Long taskId,
        UUID authorId,
        String authorName,
        String content,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
    public static TaskCommentResponse from(TaskComment comment, String authorName) {
        return new TaskCommentResponse(comment.getId(), comment.getTaskId(), comment.getAuthorId(), authorName,
                comment.getContent(), comment.getCreatedAt(), comment.getUpdatedAt());
    }
}
