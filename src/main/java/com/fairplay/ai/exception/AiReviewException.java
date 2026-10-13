package com.fairplay.ai.exception;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class AiReviewException extends ApiException {
    private AiReviewException(HttpStatus status, String code, String message) { super(status, code, message); }
    public static AiReviewException notFound() { return new AiReviewException(HttpStatus.NOT_FOUND, "AI_REVIEW_NOT_FOUND", "AI 검토 기록이 없습니다."); }
    public static AiReviewException unavailable() { return new AiReviewException(HttpStatus.SERVICE_UNAVAILABLE, "AI_REVIEW_UNAVAILABLE", "AI 검토를 사용할 수 없습니다."); }
    public static AiReviewException inProgress() { return new AiReviewException(HttpStatus.CONFLICT, "AI_REVIEW_IN_PROGRESS", "기존 검토가 종료된 후 다시 요청해주세요."); }
    public static AiReviewException rateLimited() { return new AiReviewException(HttpStatus.TOO_MANY_REQUESTS, "AI_REVIEW_RATE_LIMITED", "새 검토는 작업당 1분에 한 번 요청할 수 있습니다."); }
    public static AiReviewException inputRequired() { return new AiReviewException(HttpStatus.BAD_REQUEST, "AI_REVIEW_INPUT_REQUIRED", "작업에 연결된 산출물이 필요합니다."); }
    public static AiReviewException inputTooLarge() { return new AiReviewException(HttpStatus.BAD_REQUEST, "AI_REVIEW_INPUT_TOO_LARGE", "검토 입력 개수 또는 전체 용량을 초과했습니다."); }
    public static AiReviewException unsupportedFormat() { return new AiReviewException(HttpStatus.BAD_REQUEST, "UNSUPPORTED_REVIEW_FORMAT", "연결 산출물 중 검토 지원이 확인되지 않은 형식이 있습니다."); }
}
