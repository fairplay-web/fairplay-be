package com.fairplay.space.exception;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class SpaceException extends ApiException {
    public static SpaceException memberNotFound() {
        return new SpaceException(HttpStatus.NOT_FOUND, "SPACE_MEMBER_NOT_FOUND", "스페이스 참여자를 찾을 수 없습니다.");
    }

    public static SpaceException managerRemovalNotAllowed() {
        return new SpaceException(HttpStatus.CONFLICT, "SPACE_MANAGER_REMOVAL_NOT_ALLOWED", "스페이스 관리자는 제거할 수 없습니다.");
    }

    public static SpaceException teamLeaderRemovalNotAllowed() {
        return new SpaceException(HttpStatus.CONFLICT, "TEAM_LEADER_REMOVAL_NOT_ALLOWED", "현재 팀 리더는 제거할 수 없습니다.");
    }

    public static SpaceException memberHasDependencies() {
        return new SpaceException(HttpStatus.CONFLICT, "SPACE_MEMBER_HAS_DEPENDENCIES", "담당 작업과 본인 미연결 산출물을 먼저 정리해주세요.");
    }

    public static SpaceException teamBuildingNotConfigured() {
        return new SpaceException(HttpStatus.CONFLICT, "TEAM_BUILDING_NOT_CONFIGURED", "팀빌딩 기간이 설정되지 않았습니다.");
    }

    public static SpaceException teamBuildingClosed() {
        return new SpaceException(HttpStatus.CONFLICT, "TEAM_BUILDING_CLOSED", "팀빌딩 기간에만 팀을 생성하거나 가입할 수 있습니다.");
    }

    public static SpaceException membershipLocked() {
        return new SpaceException(HttpStatus.CONFLICT, "MEMBERSHIP_LOCKED", "스페이스의 팀 구성이 동결되었습니다.");
    }

    public static SpaceException versionConflict() {
        return new SpaceException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "최신 스페이스 정보를 조회한 후 다시 시도해주세요.");
    }

    private SpaceException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static SpaceException spaceNotFound() {
        return new SpaceException(HttpStatus.NOT_FOUND, "SPACE_NOT_FOUND", "스페이스를 찾을 수 없습니다.");
    }

    public static SpaceException joinCodeNotFound() {
        return new SpaceException(HttpStatus.NOT_FOUND, "JOIN_CODE_NOT_FOUND", "활성 참여 코드를 찾을 수 없습니다.");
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
