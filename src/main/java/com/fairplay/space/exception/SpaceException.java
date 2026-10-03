package com.fairplay.space.exception;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class SpaceException extends ApiException {
    private SpaceException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static SpaceException spaceNotFound() {
        return new SpaceException(HttpStatus.NOT_FOUND, "SPACE_NOT_FOUND", "스페이스를 찾을 수 없습니다.");
    }

    public static SpaceException joinCodeNotFound() {
        return new SpaceException(HttpStatus.NOT_FOUND, "JOIN_CODE_NOT_FOUND", "활성 참여 코드를 찾을 수 없습니다.");
    }

    public static SpaceException joinCodeAlreadyExists() {
        return new SpaceException(HttpStatus.CONFLICT, "JOIN_CODE_ALREADY_EXISTS", "이미 발급된 참여 코드가 있습니다.");
    }

    public static SpaceException invalidJoinCode() {
        return new SpaceException(HttpStatus.BAD_REQUEST, "INVALID_JOIN_CODE", "유효하지 않은 참여 코드입니다.");
    }

    public static SpaceException joinCodeExpired() {
        return new SpaceException(HttpStatus.CONFLICT, "JOIN_CODE_EXPIRED", "만료된 참여 코드입니다.");
    }

    public static SpaceException alreadySpaceMember() {
        return new SpaceException(HttpStatus.CONFLICT, "ALREADY_SPACE_MEMBER", "이미 가입한 스페이스입니다.");
    }

    public static SpaceException invalidPeriod() {
        return new SpaceException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "시작 시각은 종료 시각보다 빨라야 합니다.");
    }
}
