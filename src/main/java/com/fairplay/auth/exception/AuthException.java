package com.fairplay.auth.exception;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class AuthException extends ApiException {
    public AuthException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static AuthException unauthorized() {
        return new AuthException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "로그인이 필요합니다.");
    }

    public static AuthException googleAuthenticationFailed() {
        return new AuthException(HttpStatus.UNAUTHORIZED, "GOOGLE_AUTH_FAILED", "Google 로그인을 다시 시도해주세요.");
    }

    public static AuthException googleUnavailable() {
        return new AuthException(HttpStatus.SERVICE_UNAVAILABLE, "GOOGLE_UNAVAILABLE", "잠시 후 다시 시도해주세요.");
    }

    public static AuthException googleUpstreamError() {
        return new AuthException(HttpStatus.BAD_GATEWAY, "GOOGLE_UPSTREAM_ERROR", "Google 로그인 연동에 실패했습니다.");
    }
}
