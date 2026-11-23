package com.fairplay.notification;

public enum NotificationType {
    TASK_ASSIGNED("새 작업에 배정되었습니다", "TASK"),
    TASK_COMPLETED("담당 작업이 완료되었습니다", "TASK"),
    TASK_REVISING("담당 작업이 수정 중으로 변경되었습니다", "TASK"),
    TASK_UPDATED("담당 작업이 변경되었습니다", "TASK"),
    TASK_UNASSIGNED("작업 담당에서 제외되었습니다", "TASK"),
    TASK_COMMENT_CREATED("담당 작업에 댓글이 작성되었습니다", "TASK_COMMENT"),
    TASK_DEADLINE_IN_THREE_DAYS("담당 작업의 마감이 3일 남았습니다", "TASK"),
    TASK_DEADLINE_TOMORROW("담당 작업의 마감이 내일입니다", "TASK"),
    TASK_DUE_TODAY("담당 작업의 마감이 오늘입니다", "TASK"),
    EVALUATION_ROUND_OPENED("동료 평가가 시작되었습니다", "EVALUATION_ROUND"),
    EVALUATION_DEADLINE_APPROACHING("동료 평가 마감이 임박했습니다", "EVALUATION_ROUND"),
    CONTRIBUTION_REPORT_PUBLISHED("기여도 리포트가 공개되었습니다", "CONTRIBUTION_REPORT"),
    TEAM_APPLICATION_APPROVED("팀 가입 신청이 승인되었습니다", "TEAM_APPLICATION"),
    TEAM_APPLICATION_REJECTED("팀 가입 신청이 반려되었습니다", "TEAM_APPLICATION");

    private final String title;
    private final String targetType;

    NotificationType(String title, String targetType) {
        this.title = title;
        this.targetType = targetType;
    }

    public String title() { return title; }
    public String targetType() { return targetType; }
}
