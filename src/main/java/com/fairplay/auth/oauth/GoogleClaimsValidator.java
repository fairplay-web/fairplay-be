package com.fairplay.auth.oauth;

import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

@RequiredArgsConstructor
public class GoogleClaimsValidator implements OAuth2TokenValidator<Jwt> {
    private static final Set<String> ISSUERS = Set.of("accounts.google.com", "https://accounts.google.com");
    private final String clientId;

    @Override
    public OAuth2TokenValidatorResult validate(Jwt token) {
        List<String> audience = token.getAudience();
        Object authorizedParty = token.getClaims().get("azp");
        Object issuer = token.getClaims().get("iss");
        boolean isValidIdentity = issuer instanceof String && ISSUERS.contains(issuer)
                && token.getExpiresAt() != null
                && hasValidAudience(audience, authorizedParty)
                && hasValidProfile(token);
        return isValidIdentity ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Invalid Google identity", null));
    }

    private boolean hasValidAudience(List<String> audience, Object authorizedParty) {
        return audience != null && audience.contains(clientId)
                && (authorizedParty == null ? audience.size() == 1 : clientId.equals(authorizedParty));
    }

    private boolean hasValidProfile(Jwt token) {
        return isValidText(token.getClaims().get("sub"), 255)
                && isValidText(token.getClaims().get("email"), 320)
                && Boolean.TRUE.equals(token.getClaims().get("email_verified"))
                && (token.getClaims().get("name") == null || isValidText(token.getClaims().get("name"), 255));
    }

    private boolean isValidText(Object value, int maxLength) {
        return value instanceof String text && !text.isBlank() && text.length() <= maxLength;
    }
}
