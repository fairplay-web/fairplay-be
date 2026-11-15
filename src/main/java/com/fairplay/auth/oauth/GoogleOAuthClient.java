package com.fairplay.auth.oauth;

import com.fairplay.auth.config.GoogleOAuthProperties;
import com.fairplay.auth.exception.AuthException;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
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
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class GoogleOAuthClient {
    private final RestClient googleRestClient;
    private final JwtDecoder googleIdTokenDecoder;
    private final GoogleOAuthProperties googleOAuthProperties;
    private final JsonMapper jsonMapper;

    public GoogleOAuthClient(@Qualifier("googleRestClient") RestClient googleRestClient,
            @Qualifier("googleIdTokenDecoder") JwtDecoder googleIdTokenDecoder,
            GoogleOAuthProperties googleOAuthProperties, JsonMapper jsonMapper) {
        this.googleRestClient = googleRestClient;
        this.googleIdTokenDecoder = googleIdTokenDecoder;
        this.googleOAuthProperties = googleOAuthProperties;
        this.jsonMapper = jsonMapper;
    }

    public GoogleIdentity authenticate(String code) {
        MultiValueMap<String, String> tokenExchangeForm = createTokenExchangeForm(code);
        try {
            JsonNode tokenResponse = exchangeAuthorizationCode(tokenExchangeForm);
            return decodeIdentity(requireIdToken(tokenResponse));
        } catch (BadJwtException exception) {
            throw AuthException.googleAuthenticationFailed();
        } catch (JwtException | ResourceAccessException exception) {
            throw AuthException.googleUnavailable();
        } catch (RestClientException exception) {
            throw AuthException.googleUpstreamError();
        }
    }

    private MultiValueMap<String, String> createTokenExchangeForm(String code) {
        MultiValueMap<String, String> tokenExchangeForm = new LinkedMultiValueMap<>();
        tokenExchangeForm.add("code", code);
        tokenExchangeForm.add("client_id", googleOAuthProperties.clientId());
        tokenExchangeForm.add("client_secret", googleOAuthProperties.clientSecret());
        tokenExchangeForm.add("redirect_uri", googleOAuthProperties.redirectUri());
        tokenExchangeForm.add("grant_type", "authorization_code");
        return tokenExchangeForm;
    }

    private JsonNode exchangeAuthorizationCode(MultiValueMap<String, String> tokenExchangeForm) {
        return googleRestClient.post().uri("https://oauth2.googleapis.com/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(tokenExchangeForm)
                .retrieve()
                .onStatus(status -> status.isError(), (request, errorResponse) ->
                        handleTokenExchangeFailure(errorResponse))
                .body(JsonNode.class);
    }

    private void handleTokenExchangeFailure(ClientHttpResponse errorResponse) throws IOException {
        if (errorResponse.getStatusCode().value() == 400) {
            JsonNode errorBody;
            try {
                errorBody = jsonMapper.readTree(errorResponse.getBody());
            } catch (IOException | JacksonException malformedResponse) {
                throw AuthException.googleUpstreamError();
            }
            if (errorBody != null && "invalid_grant".equals(errorBody.path("error").asText())) {
                throw AuthException.googleAuthenticationFailed();
            }
        }
        if (errorResponse.getStatusCode().is5xxServerError() || errorResponse.getStatusCode().value() == 429) {
            throw AuthException.googleUnavailable();
        }
        throw AuthException.googleUpstreamError();
    }

    private String requireIdToken(JsonNode tokenResponse) {
        if (tokenResponse == null || !tokenResponse.path("id_token").isTextual()
                || tokenResponse.path("id_token").asText().isBlank()) {
            throw AuthException.googleUpstreamError();
        }
        return tokenResponse.get("id_token").asText();
    }

    private GoogleIdentity decodeIdentity(String idToken) {
        Jwt token = googleIdTokenDecoder.decode(idToken);
        String name = token.getClaimAsString("name");
        return new GoogleIdentity(token.getSubject(), token.getClaimAsString("email"), name == null ? "" : name);
    }
}
