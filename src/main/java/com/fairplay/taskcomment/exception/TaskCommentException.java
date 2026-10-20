package com.fairplay.taskcomment.exception;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class TaskCommentException extends ApiException {
    private TaskCommentException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static TaskCommentException notFound() {
        return new TaskCommentException(HttpStatus.NOT_FOUND, "COMMENT_NOT_FOUND", "댓글을 찾을 수 없습니다.");
    }
}
