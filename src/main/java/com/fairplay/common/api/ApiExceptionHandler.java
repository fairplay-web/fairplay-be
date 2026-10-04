package com.fairplay.common.api;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ApiError> handleFileTooLarge(MaxUploadSizeExceededException exception) {
        return ResponseEntity.status(413).body(new ApiError("FILE_TOO_LARGE", "파일은 10 MiB, 전체 업로드 요청은 12 MiB 이하여야 합니다."));
    }

    @ExceptionHandler({MultipartException.class, MissingServletRequestPartException.class, HttpMediaTypeNotSupportedException.class})
    ResponseEntity<ApiError> handleInvalidMultipart(Exception exception) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_REQUEST", "업로드 요청 형식을 확인해주세요."));
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ApiError> handleApi(ApiException exception) {
        return ResponseEntity.status(exception.getStatus())
                .body(new ApiError(exception.getCode(), exception.getMessage()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class, HandlerMethodValidationException.class,
            MissingServletRequestParameterException.class})
    ResponseEntity<ApiError> handleInvalidRequest(Exception exception) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_REQUEST", "요청 형식을 확인해주세요."));
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    ResponseEntity<ApiError> handleVersionConflict(OptimisticLockingFailureException exception) {
        return ResponseEntity.status(409).body(new ApiError("VERSION_CONFLICT", "최신 정보를 조회한 후 다시 시도해주세요."));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ApiError> handleMembershipConflict(DataIntegrityViolationException exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException violation) {
                String code = switch (String.valueOf(violation.getConstraintName())) {
                    case "uk_space_membership_space_user" -> "ALREADY_SPACE_MEMBER";
                    case "uk_team_membership_team_user" -> "APPLICATION_CONFLICT";
                    case "uk_team_membership_approved_space_user" -> "ALREADY_TEAM_MEMBER";
                    default -> null;
                };
                if (code != null) {
                    return ResponseEntity.status(409).body(new ApiError(code, "이미 참여하거나 처리된 요청입니다."));
                }
            }
        }
        // Unknown integrity errors must remain server errors, rather than masquerading as user conflicts.
        throw exception;
    }
}
