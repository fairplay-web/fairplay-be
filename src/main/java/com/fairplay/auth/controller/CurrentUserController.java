package com.fairplay.auth.controller;

import com.fairplay.auth.dto.CsrfResponse;
import com.fairplay.auth.dto.UserResponse;
import com.fairplay.auth.exception.AuthException;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.auth.security.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class CurrentUserController {
    private final UserRepository userRepository;

    @GetMapping("/auth/csrf")
    public CsrfResponse csrf(CsrfToken csrfToken) {
        return new CsrfResponse(csrfToken.getHeaderName(), csrfToken.getToken());
    }

    @GetMapping("/me")
    public UserResponse me(Principal principal, HttpServletRequest request) {
        return userRepository.findById(CurrentUser.id(principal))
                .map(UserResponse::from)
                .orElseThrow(() -> {
                    request.getSession().invalidate();
                    return AuthException.unauthorized();
                });
    }
}
