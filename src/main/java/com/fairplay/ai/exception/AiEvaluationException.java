package com.fairplay.ai.exception;

import com.fairplay.common.api.ApiException;
import com.fairplay.task.dto.response.CompletionBlockReason;
import org.springframework.http.HttpStatus;

public class AiEvaluationException extends ApiException {
    private AiEvaluationException(HttpStatus status, String code, String message) { super(status, code, message); }
    public static AiEvaluationException notFound() {
        return new AiEvaluationException(HttpStatus.NOT_FOUND, "AI_EVALUATION_NOT_FOUND", "AI 평가가 없습니다.");
    }
    public static AiEvaluationException invalidInput(CompletionBlockReason reason) {
        return new AiEvaluationException(HttpStatus.CONFLICT, reason.name(), "평가 가능한 산출물과 입력 한도를 확인해주세요.");
    }
}
