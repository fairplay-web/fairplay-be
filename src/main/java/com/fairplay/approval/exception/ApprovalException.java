package com.fairplay.approval.exception;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class ApprovalException extends ApiException {
    private ApprovalException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static ApprovalException notFound() {
        return new ApprovalException(HttpStatus.NOT_FOUND, "APPROVAL_NOT_FOUND", "완료 요청을 찾을 수 없습니다.");
    }

    public static ApprovalException invalidTaskState() {
        return new ApprovalException(HttpStatus.CONFLICT, "INVALID_TASK_STATE", "진행 중인 작업만 완료 요청할 수 있습니다.");
    }

    public static ApprovalException reviewerUnavailable() {
        return new ApprovalException(HttpStatus.CONFLICT, "REVIEWER_UNAVAILABLE", "적격한 승인자를 선택한 후 다시 요청해주세요.");
    }

    public static ApprovalException reviewerIsRequester() {
        return new ApprovalException(HttpStatus.CONFLICT, "REVIEWER_IS_REQUESTER", "선택한 승인자와 완료 요청자는 달라야 합니다.");
    }

    public static ApprovalException contributionRequired() {
        return new ApprovalException(HttpStatus.CONFLICT, "CONTRIBUTION_DESCRIPTION_REQUIRED", "공동 담당자 전원의 수행 설명이 필요합니다.");
    }

    public static ApprovalException deliverableRequired() {
        return new ApprovalException(HttpStatus.CONFLICT, "DELIVERABLE_REQUIRED", "작업에 연결된 산출물이 필요합니다.");
    }

    public static ApprovalException alreadyDecided() {
        return new ApprovalException(HttpStatus.CONFLICT, "APPROVAL_ALREADY_DECIDED", "이미 반대 결정으로 처리된 요청입니다.");
    }

    public static ApprovalException invalidApprovalState() {
        return new ApprovalException(HttpStatus.CONFLICT, "INVALID_APPROVAL_STATE", "작업 상태가 완료 요청과 일치하지 않습니다.");
    }
}
