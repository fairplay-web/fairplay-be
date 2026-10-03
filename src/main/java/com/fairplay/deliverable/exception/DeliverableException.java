package com.fairplay.deliverable.exception;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class DeliverableException extends ApiException {
    private DeliverableException(HttpStatus status, String code, String message) { super(status, code, message); }
    public static DeliverableException invalidRequest() { return new DeliverableException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "산출물 요청 형식을 확인해주세요."); }
    public static DeliverableException notFound() { return new DeliverableException(HttpStatus.NOT_FOUND, "DELIVERABLE_NOT_FOUND", "산출물을 찾을 수 없습니다."); }
    public static DeliverableException fileNotFound() { return new DeliverableException(HttpStatus.NOT_FOUND, "DELIVERABLE_FILE_NOT_FOUND", "원본 파일을 찾을 수 없습니다."); }
    public static DeliverableException invalidType() { return new DeliverableException(HttpStatus.BAD_REQUEST, "INVALID_DELIVERABLE_TYPE", "FILE 산출물만 다운로드할 수 있습니다."); }
    public static DeliverableException invalidFile() { return new DeliverableException(HttpStatus.BAD_REQUEST, "INVALID_DELIVERABLE_FILE", "허용된 파일 형식과 내용을 확인해주세요."); }
    public static DeliverableException tooLarge() { return new DeliverableException(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "파일은 10 MiB, 전체 업로드 요청은 12 MiB 이하여야 합니다."); }
    public static DeliverableException quotaExceeded() { return new DeliverableException(HttpStatus.CONFLICT, "TEAM_STORAGE_LIMIT_EXCEEDED", "팀 원본 파일은 총 1 GiB까지 저장할 수 있습니다."); }
    public static DeliverableException teamMismatch() { return new DeliverableException(HttpStatus.BAD_REQUEST, "TASK_TEAM_MISMATCH", "같은 팀 작업만 연결하거나 조회할 수 있습니다."); }
    public static DeliverableException storageFailure() { return new DeliverableException(HttpStatus.INTERNAL_SERVER_ERROR, "FILE_STORAGE_ERROR", "파일 저장소 작업을 처리하지 못했습니다."); }
}
