package com.fairplay.auth.service;

import com.fairplay.auth.dto.UserResponse;
import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.repository.UserRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AuthService {
    private final UserRepository userRepository;

    @Transactional
    public UserResponse login(GoogleIdentity identity) {
        userRepository.upsertGoogleUser(UUID.randomUUID(), identity.subject(), identity.email(), identity.name());
        return UserResponse.from(userRepository.findByGoogleSubject(identity.subject()).orElseThrow());
    }
}
