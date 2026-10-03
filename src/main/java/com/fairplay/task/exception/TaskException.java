package com.fairplay.task.exception;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class TaskException extends ApiException {
    private TaskException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static TaskException notFound() {
        return new TaskException(HttpStatus.NOT_FOUND, "TASK_NOT_FOUND", "작업을 찾을 수 없습니다.");
    }

    public static TaskException invalidWeight() {
        return new TaskException(HttpStatus.BAD_REQUEST, "INVALID_TASK_WEIGHT", "가중치는 1, 2, 3, 5, 8만 사용할 수 있습니다.");
    }

    public static TaskException invalidAssignees() {
        return new TaskException(HttpStatus.BAD_REQUEST, "INVALID_TASK_ASSIGNEES", "담당자와 배분율을 확인해주세요.");
    }

    public static TaskException invalidStatus() {
        return new TaskException(HttpStatus.BAD_REQUEST, "INVALID_TASK_STATUS", "이 단계에서는 TODO와 IN_PROGRESS 상태만 변경할 수 있습니다.");
    }

    public static TaskException noChanges() {
        return new TaskException(HttpStatus.BAD_REQUEST, "TASK_UPDATE_REQUIRED", "수정할 작업 정보를 입력해주세요.");
    }
}
