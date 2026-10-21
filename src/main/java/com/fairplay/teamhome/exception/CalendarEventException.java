package com.fairplay.teamhome.exception;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class CalendarEventException extends ApiException {
    private CalendarEventException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static CalendarEventException notFound() {
        return new CalendarEventException(HttpStatus.NOT_FOUND, "CALENDAR_EVENT_NOT_FOUND", "일정을 찾을 수 없습니다.");
    }

    public static CalendarEventException versionConflict() {
        return new CalendarEventException(HttpStatus.CONFLICT, "CALENDAR_EVENT_VERSION_CONFLICT", "최신 일정을 조회한 후 다시 시도해주세요.");
    }
}
