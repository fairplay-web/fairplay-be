package com.fairplay.space.exception;

import com.fairplay.auth.exception.ApiError;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class SpaceExceptionHandler {

    @ExceptionHandler(SpaceException.class)
    ResponseEntity<ApiError> handleSpace(SpaceException exception) {
        return ResponseEntity.status(exception.getStatus())
                .body(new ApiError(exception.getCode(), exception.getMessage()));
    }
}
