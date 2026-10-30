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

    public static AnnouncementException attachmentNotFound() {
        return new AnnouncementException(HttpStatus.NOT_FOUND, "ANNOUNCEMENT_ATTACHMENT_NOT_FOUND", "첨부파일을 찾을 수 없습니다.");
    }

    public static AnnouncementException attachmentFileNotFound() {
        return new AnnouncementException(HttpStatus.NOT_FOUND, "ANNOUNCEMENT_ATTACHMENT_FILE_NOT_FOUND", "첨부 원본을 찾을 수 없습니다.");
    }

    public static AnnouncementException invalidAttachment() {
        return new AnnouncementException(HttpStatus.BAD_REQUEST, "INVALID_ANNOUNCEMENT_ATTACHMENT", "허용된 첨부파일 형식과 내용을 확인해주세요.");
    }

    public static AnnouncementException attachmentLimitExceeded() {
        return new AnnouncementException(HttpStatus.CONFLICT, "ANNOUNCEMENT_ATTACHMENT_LIMIT_EXCEEDED", "공지에는 최대 10개 파일을 첨부할 수 있습니다.");
    }
}
