package com.fairplay.meeting.exception;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class MeetingMinuteException extends ApiException {
    private MeetingMinuteException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static MeetingMinuteException notFound() {
        return new MeetingMinuteException(HttpStatus.NOT_FOUND, "MEETING_MINUTE_NOT_FOUND", "회의록을 찾을 수 없습니다.");
    }

    public static MeetingMinuteException versionConflict() {
        return new MeetingMinuteException(HttpStatus.CONFLICT, "MEETING_MINUTE_VERSION_CONFLICT",
                "최신 회의록을 조회한 후 다시 시도해주세요.");
    }
}
