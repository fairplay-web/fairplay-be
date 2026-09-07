package com.fairplay.auth.service;

import com.fairplay.auth.dto.UserResponse;
import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.repository.UserRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {
    private final UserRepository users;

    public AuthService(UserRepository users) {
        this.users = users;
    }

    @Transactional
    public UserResponse login(GoogleIdentity identity) {
        users.upsertGoogleUser(UUID.randomUUID(), identity.subject(), identity.email(), identity.name());
        return UserResponse.from(users.findByGoogleSubject(identity.subject()).orElseThrow());
    }
}
