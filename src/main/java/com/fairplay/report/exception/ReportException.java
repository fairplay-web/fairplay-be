package com.fairplay.report.exception;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class ReportException extends ApiException {
    private ReportException(HttpStatus status, String code, String message) { super(status, code, message); }

    public static ReportException notFound() {
        return new ReportException(HttpStatus.NOT_FOUND, "REPORT_NOT_FOUND", "기여도 리포트를 찾을 수 없습니다.");
    }

    public static ReportException memberNotFound() {
        return new ReportException(HttpStatus.NOT_FOUND, "REPORT_MEMBER_NOT_FOUND", "리포트에 포함된 팀원을 찾을 수 없습니다.");
    }

    public static ReportException inputIncomplete() {
        return new ReportException(HttpStatus.CONFLICT, "REPORT_INPUT_INCOMPLETE", "두 회차 마감과 해당 팀의 필수 평가 제출을 확인해주세요.");
    }

    public static ReportException teamTooSmall() {
        return new ReportException(HttpStatus.CONFLICT, "TEAM_TOO_SMALL", "고정된 팀원이 2명 이상이어야 합니다.");
    }

    public static ReportException uncalculable() {
        return new ReportException(HttpStatus.CONFLICT, "REPORT_UNCALCULABLE", "기여도를 계산할 작업과 평가 입력을 확인해주세요.");
    }

    public static ReportException weightsLocked() {
        return new ReportException(HttpStatus.CONFLICT, "REPORT_WEIGHTS_LOCKED", "첫 리포트 생성 시 확정한 스페이스 공통 반영 비율은 변경할 수 없습니다.");
    }

    public static ReportException publicationBlocked() {
        return new ReportException(HttpStatus.CONFLICT, "REPORT_PUBLICATION_BLOCKED", "해당 팀의 두 회차 마감과 필수 평가 제출 후 공개할 수 있습니다.");
    }

    public static ReportException reportsNotGenerated() {
        return new ReportException(HttpStatus.CONFLICT, "REPORTS_NOT_GENERATED", "모든 팀의 리포트를 생성한 후 일괄 공개할 수 있습니다.");
    }

    public static ReportException inconsistentSpaceState() {
        return new ReportException(HttpStatus.CONFLICT, "REPORT_SPACE_STATE_INCONSISTENT", "스페이스의 리포트 상태가 일치하지 않습니다.");
    }

    public static ReportException teamsEmpty() {
        return new ReportException(HttpStatus.CONFLICT, "REPORT_TEAMS_EMPTY", "리포트를 생성·공개할 팀이 없습니다.");
    }
}
