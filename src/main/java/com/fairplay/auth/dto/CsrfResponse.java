package com.fairplay.auth.dto;

public record CsrfResponse(String headerName, String token) {
}
