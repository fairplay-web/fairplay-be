package com.fairplay.auth;

import com.fairplay.auth.dto.UserResponse;
import com.fairplay.auth.exception.AuthException;
import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.oauth.GoogleOAuthClient;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.auth.service.AuthService;
import com.fairplay.support.PostgresIntegrationTest;
import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class GoogleAuthIntegrationTest extends PostgresIntegrationTest {
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired UserRepository userRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AuthService authService;
    @Autowired JdbcIndexedSessionRepository jdbcIndexedSessionRepository;
    @MockitoBean GoogleOAuthClient googleOAuthClient;

    @BeforeEach
    void resetDatabase() {
        when(googleOAuthClient.authenticate("valid-code"))
                .thenReturn(new GoogleIdentity("subject-1", "user@example.com", "사용자"));
    }

    @Test
    void loginRotatesSessionPersistsIdentityAndLogoutRevokesIt() throws Exception {
        Csrf before = csrf(null);
        MvcResult login = login(before);
        Cookie authenticated = login.getResponse().getCookie("FAIRPLAY_SESSION");
        assertThat(authenticated.getValue()).isNotEqualTo(before.cookie().getValue());
        JsonNode user = jsonMapper.readTree(login.getResponse().getContentAsString());
        assertThat(user.has("pictureUrl")).isFalse();
        assertThat(user.has("googleSubject")).isFalse();
        assertThat(userRepository.count()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT principal_name FROM spring_session WHERE principal_name IS NOT NULL", String.class))
                .isEqualTo(user.get("id").asText());
        mockMvc.perform(get("/api/me").cookie(authenticated)).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(user.get("id").asText()));
        mockMvc.perform(get("/api/me").cookie(before.cookie())).andExpect(status().isUnauthorized());

        // The pre-login CSRF token must no longer authorize state-changing requests.
        mockMvc.perform(post("/api/auth/logout").cookie(authenticated).header("X-CSRF-TOKEN", before.token()))
                .andExpect(status().isForbidden());
        Csrf after = csrf(authenticated);
        mockMvc.perform(post("/api/auth/logout").cookie(authenticated).header("X-CSRF-TOKEN", after.token()))
                .andExpect(status().isNoContent()).andExpect(cookie().maxAge("FAIRPLAY_SESSION", 0));
        mockMvc.perform(get("/api/me").cookie(authenticated)).andExpect(status().isUnauthorized());
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM spring_session WHERE principal_name IS NOT NULL", Long.class))
                .isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM spring_session_attributes", Long.class)).isZero();
    }

    @Test
    void repeatLoginUpdatesProfileAndMeReadsLatestDatabaseState() throws Exception {
        Cookie first = login(csrf(null)).getResponse().getCookie("FAIRPLAY_SESSION");
        UUID id = userRepository.findByGoogleSubject("subject-1").orElseThrow().getId();
        when(googleOAuthClient.authenticate("valid-code"))
                .thenReturn(new GoogleIdentity("subject-1", "changed@example.com", "변경된 이름"));
        login(csrf(null));
        assertThat(userRepository.count()).isEqualTo(1);
        assertThat(userRepository.findByGoogleSubject("subject-1").orElseThrow().getId()).isEqualTo(id);
        mockMvc.perform(get("/api/me").cookie(first)).andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("changed@example.com"))
                .andExpect(jsonPath("$.name").value("변경된 이름"));
    }

    @Test
    void concurrentFirstLoginsProduceOneUser() throws Exception {
        var executor = Executors.newFixedThreadPool(8);
        try {
            List<Callable<UserResponse>> calls = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                calls.add(() -> authService.login(new GoogleIdentity("concurrent-subject", "same@example.com", "same")));
            }
            var futures = executor.invokeAll(calls, 15, TimeUnit.SECONDS);
            List<UUID> ids = new ArrayList<>();
            for (var future : futures) {
                ids.add(future.get().id());
            }
            assertThat(ids.stream().distinct().count()).isEqualTo(1);
            assertThat(userRepository.count()).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void expiredSessionIsRejectedAndCleanupRemovesAttributes() throws Exception {
        Cookie cookie = login(csrf(null)).getResponse().getCookie("FAIRPLAY_SESSION");
        assertThat(jdbcTemplate.queryForObject("SELECT max_inactive_interval FROM spring_session", Integer.class)).isEqualTo(1800);
        jdbcTemplate.update("UPDATE spring_session SET last_access_time = 0, expiry_time = 0");
        mockMvc.perform(get("/api/me").cookie(cookie)).andExpect(status().isUnauthorized());
        jdbcIndexedSessionRepository.cleanUpExpiredSessions();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM spring_session", Long.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM spring_session_attributes", Long.class)).isZero();
    }

    @Test
    void deletedUserCannotUseExistingSession() throws Exception {
        Cookie cookie = login(csrf(null)).getResponse().getCookie("FAIRPLAY_SESSION");
        userRepository.deleteAll();
        mockMvc.perform(get("/api/me").cookie(cookie)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void invalidCodeDoesNotCreateUserOrAuthenticatedSession() throws Exception {
        when(googleOAuthClient.authenticate("bad-code")).thenThrow(
                new AuthException(HttpStatus.UNAUTHORIZED, "GOOGLE_AUTH_FAILED", "Google 로그인을 다시 시도해주세요."));
        Csrf csrf = csrf(null);
        mockMvc.perform(post("/api/auth/google").cookie(csrf.cookie()).header("X-CSRF-TOKEN", csrf.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"bad-code\"}"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("GOOGLE_AUTH_FAILED"));
        assertThat(userRepository.count()).isZero();
        mockMvc.perform(get("/api/me").cookie(csrf.cookie())).andExpect(status().isUnauthorized());
    }

    @Test
    void invalidRequestDoesNotCallGoogle() throws Exception {
        Csrf csrf = csrf(null);
        for (String body : List.of("{}", "{\"code\":\" \"}", "{invalid-json")) {
            mockMvc.perform(post("/api/auth/google").cookie(csrf.cookie()).header("X-CSRF-TOKEN", csrf.token())
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        verifyNoInteractions(googleOAuthClient);
    }

    @Test
    void putAndDeleteUseTheSameSessionCsrfAndCorsContract() throws Exception {
        Cookie session = login(csrf(null)).getResponse().getCookie("FAIRPLAY_SESSION");
        Csrf token = csrf(session);
        for (org.springframework.http.HttpMethod method : List.of(
                org.springframework.http.HttpMethod.PUT, org.springframework.http.HttpMethod.DELETE)) {
            mockMvc.perform(request(method, "/api/me").cookie(session).header("Origin", "http://localhost:3000"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
            mockMvc.perform(request(method, "/api/me").cookie(session).header("X-CSRF-TOKEN", token.token())
                            .header("Origin", "http://localhost:3000"))
                    // No PUT/DELETE business endpoint is introduced in this phase. Reaching MVC proves the filters allow it.
                    .andExpect(status().isMethodNotAllowed())
                    .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:3000"))
                    .andExpect(header().string("Access-Control-Allow-Credentials", "true"));
        }
    }

    private MvcResult login(Csrf csrf) throws Exception {
        return mockMvc.perform(post("/api/auth/google").cookie(csrf.cookie()).header("X-CSRF-TOKEN", csrf.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"valid-code\"}"))
                .andExpect(status().isOk()).andReturn();
    }

    private Csrf csrf(Cookie cookie) throws Exception {
        var request = get("/api/auth/csrf");
        if (cookie != null) {
            request.cookie(cookie);
        }
        MvcResult result = mockMvc.perform(request).andExpect(status().isOk()).andReturn();
        Cookie issued = result.getResponse().getCookie("FAIRPLAY_SESSION");
        return new Csrf(issued == null ? cookie : issued,
                jsonMapper.readTree(result.getResponse().getContentAsString()).get("token").asText());
    }

    private record Csrf(Cookie cookie, String token) { }
}
