package com.fairplay.rag.exception;

import com.fairplay.common.api.ApiException;

import org.springframework.http.HttpStatus;

public class RagException extends ApiException {
    private RagException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static RagException of(String code, Throwable cause) {
        RagException exception = of(code);
        exception.initCause(cause);
        return exception;
    }

    public static RagException of(String code) {
        HttpStatus status =
                switch (code) {
                    case "RAG_SOURCE_CHANGED" -> HttpStatus.CONFLICT;
                    case "RAG_CONTEXT_TOO_LARGE" -> HttpStatus.PAYLOAD_TOO_LARGE;
                    case "RAG_IN_PROGRESS", "RAG_RATE_LIMITED", "RAG_BUSY" ->
                            HttpStatus.TOO_MANY_REQUESTS;
                    case "RAG_INVALID_RESPONSE" -> HttpStatus.BAD_GATEWAY;
                    case "RAG_TIMEOUT" -> HttpStatus.GATEWAY_TIMEOUT;
                    default -> HttpStatus.SERVICE_UNAVAILABLE;
                };
        String message =
                switch (code) {
                    case "RAG_SOURCE_CHANGED" -> "자료가 변경되었습니다. 다시 질문해주세요.";
                    case "RAG_CONTEXT_TOO_LARGE" -> "관련 자료가 입력 한도를 넘습니다.";
                    case "RAG_IN_PROGRESS" -> "이미 질문을 처리하고 있습니다.";
                    case "RAG_RATE_LIMITED" -> "잠시 후 다시 질문해주세요.";
                    case "RAG_BUSY" -> "질문 처리가 혼잡합니다. 잠시 후 다시 시도해주세요.";
                    case "RAG_INVALID_RESPONSE" -> "자료에 근거한 응답을 확인하지 못했습니다.";
                    case "RAG_TIMEOUT" -> "질문 처리 시간이 초과되었습니다.";
                    default -> "자료 질문 기능을 현재 사용할 수 없습니다.";
                };
        return new RagException(status, code, message);
    }
}
