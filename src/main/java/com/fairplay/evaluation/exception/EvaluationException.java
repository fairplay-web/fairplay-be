package com.fairplay.evaluation.exception;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class EvaluationException extends ApiException {
    private EvaluationException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static EvaluationException roundNotFound() {
        return new EvaluationException(HttpStatus.NOT_FOUND, "ROUND_NOT_FOUND", "평가 회차를 찾을 수 없습니다.");
    }

    public static EvaluationException roundConflict() {
        return new EvaluationException(HttpStatus.CONFLICT, "ROUND_CONFLICT", "같은 종류의 평가 회차가 이미 있습니다.");
    }

    public static EvaluationException invalidWindow() {
        return new EvaluationException(HttpStatus.BAD_REQUEST, "INVALID_ROUND_WINDOW", "평가 시작과 마감 시각을 확인해주세요.");
    }

    public static EvaluationException scheduleConflict() {
        return new EvaluationException(HttpStatus.CONFLICT, "EVALUATION_SCHEDULE_CONFLICT", "평가 일정이 기존 일정과 충돌합니다.");
    }

    public static EvaluationException invalidRoundState() {
        return new EvaluationException(HttpStatus.CONFLICT, "INVALID_ROUND_STATE", "현재 상태에서는 평가 회차를 변경할 수 없습니다.");
    }

    public static EvaluationException roundOutsideWindow() {
        return new EvaluationException(HttpStatus.CONFLICT, "ROUND_OUTSIDE_WINDOW", "평가 회차 기간이 아닙니다.");
    }

    public static EvaluationException roundClosed() {
        return new EvaluationException(HttpStatus.CONFLICT, "ROUND_CLOSED", "마감된 평가 회차입니다.");
    }

    public static EvaluationException roundNotClosed() {
        return new EvaluationException(HttpStatus.CONFLICT, "ROUND_NOT_CLOSED", "평가 회차가 마감된 후에 조회할 수 있습니다.");
    }

    public static EvaluationException participantsEmpty() {
        return new EvaluationException(HttpStatus.CONFLICT, "ROUND_PARTICIPANTS_EMPTY", "평가할 팀이 없습니다.");
    }

    public static EvaluationException teamBuildingOpen() {
        return new EvaluationException(HttpStatus.CONFLICT, "TEAM_BUILDING_OPEN", "팀빌딩 기간이 종료되지 않았습니다.");
    }

    public static EvaluationException teamTooSmall() {
        return new EvaluationException(HttpStatus.CONFLICT, "TEAM_TOO_SMALL", "각 팀은 승인된 팀원이 2명 이상이어야 합니다.");
    }

    public static EvaluationException midNotClosed() {
        return new EvaluationException(HttpStatus.CONFLICT, "MID_ROUND_NOT_CLOSED", "중간 평가가 마감되어야 합니다.");
    }

    public static EvaluationException invalidPeerTarget() {
        return new EvaluationException(HttpStatus.FORBIDDEN, "INVALID_PEER_TARGET", "같은 팀의 다른 팀원만 평가할 수 있습니다.");
    }

    public static EvaluationException alreadySubmitted() {
        return new EvaluationException(HttpStatus.CONFLICT, "PEER_ALREADY_SUBMITTED", "이미 최종 제출한 평가입니다.");
    }

    public static EvaluationException responsesIncomplete() {
        return new EvaluationException(HttpStatus.CONFLICT, "PEER_RESPONSES_INCOMPLETE", "모든 팀원 평가를 저장해야 합니다.");
    }

    public static EvaluationException invalidScores() {
        return new EvaluationException(HttpStatus.BAD_REQUEST, "INVALID_PEER_SCORES", "점수와 평가 사유를 확인해주세요.");
    }

    public static EvaluationException midFeedbackNotReady() {
        return new EvaluationException(HttpStatus.CONFLICT, "MID_FEEDBACK_NOT_READY", "중간 평가 마감과 팀 전원 제출 후에 피드백을 조회할 수 있습니다.");
    }
}
