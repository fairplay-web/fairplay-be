package com.fairplay.auth.oauth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fairplay.auth.config.GoogleOAuthProperties;
import com.fairplay.auth.exception.AuthException;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class GoogleOAuthClient {
    private final RestClient restClient;
    private final JwtDecoder decoder;
    private final GoogleOAuthProperties properties;
    private final ObjectMapper objectMapper;

    public GoogleOAuthClient(@Qualifier("googleRestClient") RestClient restClient,
            @Qualifier("googleIdTokenDecoder") JwtDecoder decoder,
            GoogleOAuthProperties properties, ObjectMapper objectMapper) {
        this.restClient = restClient;
        this.decoder = decoder;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public GoogleIdentity authenticate(String code) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("code", code);
        form.add("client_id", properties.clientId());
        form.add("client_secret", properties.clientSecret());
        form.add("redirect_uri", properties.redirectUri());
        form.add("grant_type", "authorization_code");
        try {
            JsonNode response = restClient.post().uri("https://oauth2.googleapis.com/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form)
                    .retrieve()
                    .onStatus(status -> status.isError(), (request, error) -> {
                        if (error.getStatusCode().value() == 400) {
                            JsonNode body;
                            try {
                                body = objectMapper.readTree(error.getBody());
                            } catch (IOException malformedResponse) {
                                throw upstreamFailure();
                            }
                            if (body != null && "invalid_grant".equals(body.path("error").asText())) {
                                throw invalidIdentity();
                            }
                        }
                        if (error.getStatusCode().is5xxServerError() || error.getStatusCode().value() == 429) {
                            throw unavailable();
                        }
                        throw upstreamFailure();
                    }).body(JsonNode.class);
            if (response == null || !response.path("id_token").isTextual()
                    || response.path("id_token").asText().isBlank()) {
                throw upstreamFailure();
            }
            Jwt token = decoder.decode(response.get("id_token").asText());
            String name = token.getClaimAsString("name");
            return new GoogleIdentity(token.getSubject(), token.getClaimAsString("email"),
                    name == null ? "" : name);
        } catch (BadJwtException exception) {
            throw invalidIdentity();
        } catch (JwtException | ResourceAccessException exception) {
            throw unavailable();
        } catch (RestClientException exception) {
            throw upstreamFailure();
        }
    }

    private static AuthException invalidIdentity() {
        return new AuthException(HttpStatus.UNAUTHORIZED, "GOOGLE_AUTH_FAILED", "Google 로그인을 다시 시도해주세요.");
    }

    private static AuthException unavailable() {
        return new AuthException(HttpStatus.SERVICE_UNAVAILABLE, "GOOGLE_UNAVAILABLE", "잠시 후 다시 시도해주세요.");
    }

    private static AuthException upstreamFailure() {
        return new AuthException(HttpStatus.BAD_GATEWAY, "GOOGLE_UPSTREAM_ERROR", "Google 로그인 연동에 실패했습니다.");
    }
}
