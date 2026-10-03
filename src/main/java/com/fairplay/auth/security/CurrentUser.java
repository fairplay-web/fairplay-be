package com.fairplay.auth.security;

import com.fairplay.auth.exception.AuthException;
import java.security.Principal;
import java.util.UUID;

public final class CurrentUser {
    private CurrentUser() {
    }

    public static UUID id(Principal principal) {
        if (principal == null) {
            throw AuthException.unauthorized();
        }
        try {
            return UUID.fromString(principal.getName());
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw AuthException.unauthorized();
        }
    }
}
