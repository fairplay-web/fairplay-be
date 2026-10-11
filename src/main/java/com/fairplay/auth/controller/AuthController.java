package com.fairplay.auth.controller;

import com.fairplay.auth.dto.GoogleLoginRequest;
import com.fairplay.auth.dto.UserResponse;
import com.fairplay.auth.oauth.GoogleOAuthClient;
import com.fairplay.auth.security.SessionAuthenticator;
import com.fairplay.auth.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {
    private final GoogleOAuthClient googleOAuthClient;
    private final AuthService authService;
    private final SessionAuthenticator sessionAuthenticator;

    @PostMapping("/google")
    public UserResponse loginWithGoogle(@Valid @RequestBody GoogleLoginRequest loginRequest,
            HttpServletRequest request, HttpServletResponse response) {
        UserResponse user = authService.login(googleOAuthClient.authenticate(loginRequest.code()));
        sessionAuthenticator.establishSession(user.id(), request, response);
        return user;
    }
}
