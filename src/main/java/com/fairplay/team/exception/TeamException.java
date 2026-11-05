package com.fairplay.team.exception;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class TeamException extends ApiException {
    private TeamException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static TeamException teamNotFound() {
        return new TeamException(HttpStatus.NOT_FOUND, "TEAM_NOT_FOUND", "팀을 찾을 수 없습니다.");
    }

    public static TeamException teamMemberNotFound() {
        return new TeamException(HttpStatus.NOT_FOUND, "TEAM_MEMBER_NOT_FOUND", "팀의 승인된 구성원을 찾을 수 없습니다.");
    }

    public static TeamException applicationNotFound() {
        return new TeamException(HttpStatus.NOT_FOUND, "APPLICATION_NOT_FOUND", "팀 가입 신청을 찾을 수 없습니다.");
    }

    public static TeamException alreadyTeamMember() {
        return new TeamException(HttpStatus.CONFLICT, "ALREADY_TEAM_MEMBER", "이미 스페이스 내 팀에 소속되어 있습니다.");
    }

    public static TeamException applicationConflict() {
        return new TeamException(HttpStatus.CONFLICT, "APPLICATION_CONFLICT", "스페이스 내 대기 중인 가입 신청이 있거나 이미 해당 팀에 소속되어 있습니다.");
    }

    public static TeamException alreadyDecided() {
        return new TeamException(HttpStatus.CONFLICT, "APPLICATION_ALREADY_DECIDED", "이미 처리된 팀 가입 신청입니다.");
    }

    public static TeamException invalidDecision() {
        return new TeamException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "신청 상태는 승인 또는 거절로만 변경할 수 있습니다.");
    }


    public static TeamException deletionRequestNotFound() {
        return new TeamException(HttpStatus.NOT_FOUND, "TEAM_DELETION_REQUEST_NOT_FOUND", "팀 삭제 요청을 찾을 수 없습니다.");
    }

    public static TeamException deletionRequestInvalidated() {
        return new TeamException(HttpStatus.CONFLICT, "TEAM_DELETION_REQUEST_INVALIDATED", "팀 구성 또는 삭제 범위가 변경되어 새 삭제 요청이 필요합니다.");
    }

    public static TeamException deletionConsentIncomplete() {
        return new TeamException(HttpStatus.CONFLICT, "TEAM_DELETION_CONSENT_INCOMPLETE", "현재 승인 팀원 전원의 동의가 필요합니다.");
    }

    public static TeamException deletionRequestCancelled() {
        return new TeamException(HttpStatus.CONFLICT, "TEAM_DELETION_REQUEST_CANCELLED", "팀원의 반대로 취소된 삭제 요청입니다. 새 삭제 요청이 필요합니다.");
    }

    public static TeamException workFrozenForDeletion() {
        return new TeamException(HttpStatus.CONFLICT, "TEAM_DELETION_IN_PROGRESS", "팀 삭제 동의 진행 중에는 작업을 변경할 수 없습니다.");
    }

    public static TeamException deletionVersionConflict() {
        return new TeamException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "최신 삭제 요청을 조회한 후 다시 시도해주세요.");
    }

    public static TeamException invalidNextLeader() {
        return new TeamException(HttpStatus.BAD_REQUEST, "INVALID_NEXT_LEADER", "리더 탈퇴 시 같은 팀의 승인된 다른 팀원을 지정해야 합니다.");
    }

    public static TeamException lastTeamDeletionNotAllowed() {
        return new TeamException(HttpStatus.CONFLICT, "LAST_TEAM_DELETION_NOT_ALLOWED",
                "팀을 새로 만들 수 없는 기간에는 스페이스의 마지막 팀을 삭제할 수 없습니다.");
    }

    public static TeamException lastMemberMustDeleteTeam() {
        return new TeamException(HttpStatus.CONFLICT, "LAST_MEMBER_MUST_DELETE_TEAM", "마지막 팀원은 팀 삭제 절차를 사용해야 합니다.");
    }

    public static TeamException invalidHandoffRecipient() {
        return new TeamException(HttpStatus.BAD_REQUEST, "INVALID_HANDOFF_RECIPIENT",
                "인계할 작업이 있을 때 같은 팀의 승인된 다른 팀원을 지정해야 합니다.");
    }

    public static TeamException handoffTasksChanged() {
        return new TeamException(HttpStatus.CONFLICT, "TEAM_LEAVE_HANDOFF_CHANGED",
                "담당 작업이 변경되었습니다. 탈퇴 영향을 다시 확인해주세요.");
    }

    public static TeamException leaveHasDependencies() {
        return new TeamException(HttpStatus.CONFLICT, "TEAM_LEAVE_HAS_DEPENDENCIES", "담당 작업을 먼저 정리해야 합니다.");
    }
}
