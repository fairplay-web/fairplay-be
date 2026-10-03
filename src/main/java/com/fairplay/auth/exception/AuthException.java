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
}
