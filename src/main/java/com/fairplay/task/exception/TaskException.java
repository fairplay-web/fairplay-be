package com.fairplay.task.exception;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class TaskException extends ApiException {
    public static TaskException insufficientTeamMembers() {
        return new TaskException(HttpStatus.CONFLICT, "INSUFFICIENT_TEAM_MEMBERS",
                "승인된 팀원이 2명 이상이어야 작업을 진행할 수 있습니다.");
    }


    public static TaskException versionConflict() {
        return new TaskException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "최신 작업 정보를 조회한 후 다시 시도해주세요.");
    }

    public static TaskException locked() {
        return new TaskException(HttpStatus.CONFLICT, "TASK_LOCKED", "완료된 작업은 수정 중으로 전환한 뒤 변경해주세요.");
    }

    public static TaskException workPeriodClosed() {
        return new TaskException(HttpStatus.CONFLICT, "TASK_WORK_CLOSED", "최종 평가 시작 예정 시각부터 작업을 변경할 수 없습니다.");
    }


    public static TaskException scheduleLocked() {
        return new TaskException(HttpStatus.CONFLICT, "TASK_SCHEDULE_LOCKED", "시작일과 마감일은 할 일 상태에서만 변경할 수 있습니다.");
    }

    public static TaskException delayReasonRequired() {
        return new TaskException(HttpStatus.CONFLICT, "DELAY_REASON_REQUIRED", "지연 사유를 작성한 뒤 완료해주세요.");
    }

    public static TaskException delayReasonNotAllowed() {
        return new TaskException(HttpStatus.CONFLICT, "DELAY_REASON_NOT_ALLOWED", "마감이 지난 진행 중·수정 중 작업에서 지연 사유를 작성할 수 있습니다.");
    }

    private TaskException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static TaskException notFound() {
        return new TaskException(HttpStatus.NOT_FOUND, "TASK_NOT_FOUND", "작업을 찾을 수 없습니다.");
    }

    public static TaskException invalidEstimatedMinutes() {
        return new TaskException(HttpStatus.BAD_REQUEST, "INVALID_TASK_ESTIMATED_MINUTES", "예상 시간은 최소 30분이며 30분 단위로 입력해주세요.");
    }

    public static TaskException invalidAssignees() {
        return new TaskException(HttpStatus.BAD_REQUEST, "INVALID_TASK_ASSIGNEES", "담당자와 배분율을 확인해주세요.");
    }


    public static TaskException contributionRequired() {
        return new TaskException(HttpStatus.CONFLICT, "CONTRIBUTION_DESCRIPTION_REQUIRED", "담당자 전원의 수행 설명이 필요합니다.");
    }

    public static TaskException deliverableRequired() {
        return new TaskException(HttpStatus.CONFLICT, "DELIVERABLE_REQUIRED", "작업에 연결된 산출물이 필요합니다.");
    }

    public static TaskException noChanges() {
        return new TaskException(HttpStatus.BAD_REQUEST, "TASK_UPDATE_REQUIRED", "수정할 작업 정보를 입력해주세요.");
    }
}
