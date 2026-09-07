package com.fairplay.auth.oauth;

import java.util.List;
import java.util.Set;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

public class GoogleClaimsValidator implements OAuth2TokenValidator<Jwt> {
    private static final Set<String> ISSUERS = Set.of("accounts.google.com", "https://accounts.google.com");
    private final String clientId;

    public GoogleClaimsValidator(String clientId) {
        this.clientId = clientId;
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt token) {
        List<String> audience = token.getAudience();
        Object authorizedParty = token.getClaims().get("azp");
        Object issuer = token.getClaims().get("iss");
        boolean valid = issuer instanceof String && ISSUERS.contains(issuer)
                && token.getExpiresAt() != null
                && audience != null && audience.contains(clientId)
                && (authorizedParty == null ? audience.size() == 1 : clientId.equals(authorizedParty))
                && validText(token.getClaims().get("sub"), 255)
                && validText(token.getClaims().get("email"), 320)
                && Boolean.TRUE.equals(token.getClaims().get("email_verified"))
                && (token.getClaims().get("name") == null || validText(token.getClaims().get("name"), 255));
        return valid ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Invalid Google identity", null));
    }

    private boolean validText(Object value, int maxLength) {
        return value instanceof String text && !text.isBlank() && text.length() <= maxLength;
    }
}
