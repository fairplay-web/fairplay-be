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

    public static TeamException applicationNotFound() {
        return new TeamException(HttpStatus.NOT_FOUND, "APPLICATION_NOT_FOUND", "팀 가입 신청을 찾을 수 없습니다.");
    }

    public static TeamException alreadyTeamMember() {
        return new TeamException(HttpStatus.CONFLICT, "ALREADY_TEAM_MEMBER", "이미 스페이스 내 팀에 소속되어 있습니다.");
    }

    public static TeamException applicationConflict() {
        return new TeamException(HttpStatus.CONFLICT, "APPLICATION_CONFLICT", "이미 해당 팀에 가입 신청했습니다.");
    }

    public static TeamException alreadyDecided() {
        return new TeamException(HttpStatus.CONFLICT, "APPLICATION_ALREADY_DECIDED", "이미 처리된 팀 가입 신청입니다.");
    }

    public static TeamException invalidDecision() {
        return new TeamException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "신청 상태는 승인 또는 거절로만 변경할 수 있습니다.");
    }

    public static TeamException invalidDeputy() {
        return new TeamException(HttpStatus.BAD_REQUEST, "INVALID_DEPUTY", "리더를 제외한 승인된 같은 팀원만 부리더로 지정할 수 있습니다.");
    }
}
