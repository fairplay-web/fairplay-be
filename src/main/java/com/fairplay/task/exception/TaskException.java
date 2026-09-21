package com.fairplay.task.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public class TaskException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    private TaskException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static TaskException forbidden() {
        return new TaskException(HttpStatus.FORBIDDEN, "FORBIDDEN", "팀원만 작업을 관리할 수 있습니다.");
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
