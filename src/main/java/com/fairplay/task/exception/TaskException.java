package com.fairplay.task.exception;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class TaskException extends ApiException {
    public static TaskException insufficientTeamMembers() {
        return new TaskException(HttpStatus.CONFLICT, "INSUFFICIENT_TEAM_MEMBERS",
                "승인된 팀원이 2명 이상이어야 작업을 생성할 수 있습니다.");
    }

    public static TaskException versionConflict() {
        return new TaskException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "최신 작업 정보를 조회한 후 다시 시도해주세요.");
    }

    public static TaskException locked() {
        return new TaskException(HttpStatus.CONFLICT, "TASK_LOCKED", "승인 대기 중이거나 완료된 작업은 변경할 수 없습니다.");
    }

    public static TaskException invalidReviewer() {
        return new TaskException(HttpStatus.BAD_REQUEST, "INVALID_REVIEWER", "같은 팀의 승인된 비담당자만 지정할 수 있습니다.");
    }

    public static TaskException defaultReviewerAvailable() {
        return new TaskException(HttpStatus.CONFLICT, "DEFAULT_REVIEWER_AVAILABLE", "리더 또는 부리더가 검토할 수 있습니다.");
    }

    public static TaskException reviewerUnavailable() {
        return new TaskException(HttpStatus.CONFLICT, "REVIEWER_UNAVAILABLE", "검토 가능한 비담당 팀원이 없습니다.");
    }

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
