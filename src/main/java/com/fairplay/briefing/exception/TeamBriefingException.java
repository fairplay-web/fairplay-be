package com.fairplay.briefing.exception;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class TeamBriefingException extends ApiException {
    private TeamBriefingException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static TeamBriefingException expired() {
        return new TeamBriefingException(
                HttpStatus.GONE, "TEAM_BRIEFING_EXPIRED", "브리핑을 다시 조회해주세요.");
    }

    public static TeamBriefingException scopeMismatch() {
        return new TeamBriefingException(
                HttpStatus.CONFLICT, "TEAM_BRIEFING_SCOPE_MISMATCH", "다른 팀의 브리핑입니다.");
    }
}
