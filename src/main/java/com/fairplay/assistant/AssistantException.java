package com.fairplay.assistant;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class AssistantException extends ApiException {
    private AssistantException(HttpStatus status, String code, String message) { super(status, code, message); }
    public static AssistantException expired() {
        return new AssistantException(HttpStatus.GONE, "ASSISTANT_BRIEFING_EXPIRED", "브리핑을 다시 조회해주세요.");
    }
    public static AssistantException scopeMismatch() {
        return new AssistantException(HttpStatus.CONFLICT, "ASSISTANT_BRIEFING_SCOPE_MISMATCH", "브리핑의 조회 범위가 달라졌습니다.");
    }
}
