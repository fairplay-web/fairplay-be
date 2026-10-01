package com.fairplay.space.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public class SpaceException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    private SpaceException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static SpaceException forbidden() {
        return new SpaceException(HttpStatus.FORBIDDEN, "FORBIDDEN", "스페이스 관리자만 참여 코드를 관리할 수 있습니다.");
    }

    public static SpaceException spaceNotFound() {
        return new SpaceException(HttpStatus.NOT_FOUND, "SPACE_NOT_FOUND", "스페이스를 찾을 수 없습니다.");
    }

    public static SpaceException joinCodeNotFound() {
        return new SpaceException(HttpStatus.NOT_FOUND, "JOIN_CODE_NOT_FOUND", "활성 참여 코드를 찾을 수 없습니다.");
    }
}
