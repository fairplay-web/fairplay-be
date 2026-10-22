package com.fairplay.auth;

import com.fairplay.auth.config.GoogleOAuthProperties;
import com.fairplay.auth.exception.AuthException;
import com.fairplay.auth.oauth.GoogleClaimsValidator;
import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.oauth.GoogleOAuthClient;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class GoogleOAuthClientTest {
    private static final KeyPair KEY = generateKey();
    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private MockRestServiceServer server;
    private GoogleOAuthClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) KEY.getPublic()).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(Duration.ofSeconds(60)), new GoogleClaimsValidator("test-client")));
        client = new GoogleOAuthClient(builder.build(), decoder,
                new GoogleOAuthProperties("test-client", "test-secret", "http://localhost:3000"), jsonMapper);
    }

    @Test
    void exchangesCodeAndVerifiesSignedIdentity() throws Exception {
        String token = sign(validClaims().build(), KEY);
        server.expect(requestTo("https://oauth2.googleapis.com/token"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentType(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("code=one-time-code")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("redirect_uri=http%3A%2F%2Flocalhost%3A3000")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("grant_type=authorization_code")))
                .andRespond(withSuccess(jsonMapper.writeValueAsString(Map.of("id_token", token,
                        "access_token", "must-not-be-stored", "refresh_token", "must-not-be-stored")), MediaType.APPLICATION_JSON));
        assertThat(client.authenticate("one-time-code"))
                .isEqualTo(new GoogleIdentity("google-subject", "user@example.com", "사용자"));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"issuer", "audience", "expiry", "missing-expiry", "unverified", "missing-subject",
            "missing-email", "authorized-party", "multiple-audiences", "wrong-signature", "malformed"})
    void rejectsInvalidIdentity(String failure) throws Exception {
        JWTClaimsSet.Builder claims = validClaims();
        switch (failure) {
            case "issuer" -> claims.issuer("https://evil.example");
            case "audience" -> claims.audience("another-client");
            case "expiry" -> claims.expirationTime(Date.from(Instant.now().minusSeconds(120)));
            case "missing-expiry" -> claims.expirationTime(null);
            case "unverified" -> claims.claim("email_verified", false);
            case "missing-subject" -> claims.subject(null);
            case "missing-email" -> claims.claim("email", null);
            case "authorized-party" -> claims.claim("azp", "another-client");
            case "multiple-audiences" -> claims.audience(List.of("test-client", "another-client"));
            default -> { }
        }
        String token = failure.equals("malformed") ? "not-a-jwt"
                : sign(claims.build(), failure.equals("wrong-signature") ? generateKey() : KEY);
        server.expect(requestTo("https://oauth2.googleapis.com/token"))
                .andRespond(withSuccess(jsonMapper.writeValueAsString(Map.of("id_token", token)), MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.authenticate("code")).isInstanceOfSatisfying(AuthException.class,
                error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));
    }

    @Test
    void acceptsGoogleIssuerWithoutScheme() throws Exception {
        server.expect(requestTo("https://oauth2.googleapis.com/token"))
                .andRespond(withSuccess(jsonMapper.writeValueAsString(Map.of("id_token",
                        sign(validClaims().issuer("accounts.google.com").build(), KEY))), MediaType.APPLICATION_JSON));
        assertThat(client.authenticate("code").subject()).isEqualTo("google-subject");
    }

    @Test
    void invalidGrantIsUnauthorizedWithoutLeakingGoogleResponse() {
        server.expect(requestTo("https://oauth2.googleapis.com/token"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":\"invalid_grant\",\"error_description\":\"sensitive-details\"}"));
        assertThatThrownBy(() -> client.authenticate("code")).isInstanceOfSatisfying(AuthException.class, error -> {
            assertThat(error.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(error.getMessage()).doesNotContain("sensitive-details");
            assertThat(error.getCause()).isNull();
        });
    }

    @Test
    void invalidClientIsUpstreamErrorNotUserFailure() {
        server.expect(requestTo("https://oauth2.googleapis.com/token"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":\"invalid_client\"}"));
        assertThatThrownBy(() -> client.authenticate("code")).isInstanceOfSatisfying(AuthException.class,
                error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY));
    }

    @Test
    void googleOutageIsUnavailable() {
        server.expect(requestTo("https://oauth2.googleapis.com/token"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        assertThatThrownBy(() -> client.authenticate("code")).isInstanceOfSatisfying(AuthException.class,
                error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    @Test
    void missingIdTokenIsUpstreamError() {
        server.expect(requestTo("https://oauth2.googleapis.com/token"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.authenticate("code")).isInstanceOfSatisfying(AuthException.class,
                error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY));
    }

    private static JWTClaimsSet.Builder validClaims() {
        return new JWTClaimsSet.Builder().issuer("https://accounts.google.com").audience("test-client")
                .subject("google-subject").issueTime(Date.from(Instant.now()))
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .claim("email", "user@example.com").claim("email_verified", true).claim("name", "사용자");
    }

    private static String sign(JWTClaimsSet claims, KeyPair pair) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
        jwt.sign(new RSASSASigner(pair.getPrivate()));
        return jwt.serialize();
    }

    private static KeyPair generateKey() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
