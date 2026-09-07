package com.fairplay.auth.controller;

import com.fairplay.auth.dto.GoogleLoginRequest;
import com.fairplay.auth.dto.UserResponse;
import com.fairplay.auth.oauth.GoogleOAuthClient;
import com.fairplay.auth.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AuthController {
    private final GoogleOAuthClient google;
    private final AuthService auth;
    private final SessionAuthenticationStrategy sessionStrategy;
    private final SecurityContextRepository contextRepository;

    public AuthController(GoogleOAuthClient google, AuthService auth,
            SessionAuthenticationStrategy sessionStrategy, SecurityContextRepository contextRepository) {
        this.google = google;
        this.auth = auth;
        this.sessionStrategy = sessionStrategy;
        this.contextRepository = contextRepository;
    }

    @PostMapping("/auth/google")
    public UserResponse google(@Valid @RequestBody GoogleLoginRequest body,
                               HttpServletRequest request, HttpServletResponse response) {
        UserResponse user = auth.login(google.authenticate(body.code()));
        // Persist only the local user ID and authorities, never the Google tokens or JPA entity.
        var authentication = UsernamePasswordAuthenticationToken.authenticated(
                user.id().toString(), null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
        sessionStrategy.onAuthentication(authentication, request, response);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        contextRepository.saveContext(context, request, response);
        return user;
    }
}
