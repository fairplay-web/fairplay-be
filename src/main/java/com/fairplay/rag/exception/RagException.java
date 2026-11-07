package com.fairplay.rag.exception;

import com.fairplay.common.api.ApiException;

import org.springframework.http.HttpStatus;

public class RagException extends ApiException {
    private RagException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static RagException sourceChanged() {
        return new RagException(
                HttpStatus.CONFLICT, "RAG_SOURCE_CHANGED", "자료가 변경되었습니다. 다시 질문해주세요.");
    }

    public static RagException sourceUnsupported() {
        return new RagException(
                HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                "RAG_SOURCE_UNSUPPORTED",
                "원문 조회는 TEXT·TXT·MD·PDF·DOCX 자료를 지원합니다.");
    }

    public static RagException sourcePageNotFound() {
        return new RagException(HttpStatus.NOT_FOUND, "RAG_SOURCE_PAGE_NOT_FOUND",
                "요청한 PDF 페이지에서 추출한 텍스트를 찾을 수 없습니다.");
    }

    public static RagException sourceTooLarge() {
        return new RagException(
                HttpStatus.CONTENT_TOO_LARGE,
                "RAG_SOURCE_TOO_LARGE",
                "자료의 크기, 페이지 수 또는 텍스트 길이가 처리 한도를 넘었습니다.");
    }

    public static RagException sourceUnreadable(Throwable cause) {
        var exception =
                new RagException(
                        HttpStatus.UNPROCESSABLE_CONTENT,
                        "RAG_SOURCE_UNREADABLE",
                        "자료의 원문 텍스트를 읽을 수 없습니다.");
        exception.initCause(cause);
        return exception;
    }

    public static RagException contextTooLarge() {
        return new RagException(
                HttpStatus.PAYLOAD_TOO_LARGE, "RAG_CONTEXT_TOO_LARGE", "관련 자료가 입력 한도를 넘습니다.");
    }

    public static RagException inProgress() {
        return new RagException(
                HttpStatus.TOO_MANY_REQUESTS, "RAG_IN_PROGRESS", "이미 질문을 처리하고 있습니다.");
    }

    public static RagException rateLimited() {
        return new RagException(
                HttpStatus.TOO_MANY_REQUESTS, "RAG_RATE_LIMITED", "잠시 후 다시 질문해주세요.");
    }

    public static RagException busy() {
        return new RagException(
                HttpStatus.TOO_MANY_REQUESTS, "RAG_BUSY", "질문 처리가 혼잡합니다. 잠시 후 다시 시도해주세요.");
    }

    public static RagException invalidResponse() {
        return new RagException(
                HttpStatus.BAD_GATEWAY, "RAG_INVALID_RESPONSE", "자료에 근거한 응답을 확인하지 못했습니다.");
    }

    public static RagException invalidResponse(Throwable cause) {
        RagException exception = invalidResponse();
        exception.initCause(cause);
        return exception;
    }

    public static RagException timeout() {
        return new RagException(HttpStatus.GATEWAY_TIMEOUT, "RAG_TIMEOUT", "질문 처리 시간이 초과되었습니다.");
    }

    public static RagException unavailable() {
        return new RagException(
                HttpStatus.SERVICE_UNAVAILABLE, "RAG_UNAVAILABLE", "자료 질문 기능을 현재 사용할 수 없습니다.");
    }
}
