package com.fairplay.announcement.exception;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class AnnouncementException extends ApiException {
    private AnnouncementException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static AnnouncementException notFound() {
        return new AnnouncementException(HttpStatus.NOT_FOUND, "ANNOUNCEMENT_NOT_FOUND", "공지사항을 찾을 수 없습니다.");
    }

    public static AnnouncementException versionConflict() {
        return new AnnouncementException(HttpStatus.CONFLICT, "ANNOUNCEMENT_VERSION_CONFLICT",
                "최신 공지사항을 조회한 후 다시 시도해주세요.");
    }
}
