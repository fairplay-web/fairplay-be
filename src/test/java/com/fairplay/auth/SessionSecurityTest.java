package com.fairplay.auth;

import com.fairplay.support.PostgresIntegrationTest;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class SessionSecurityTest extends PostgresIntegrationTest {
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;

    @Test
    void anonymousMeReturnsJsonWithoutRedirect() throws Exception {
        mockMvc.perform(get("/api/me")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(header().doesNotExist("Location"));
    }

    @Test
    void csrfCreatesHttpOnlySessionAndPermitsAnonymousLogout() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/auth/csrf")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andReturn();
        Cookie cookie = result.getResponse().getCookie("FAIRPLAY_SESSION");
        assertThat(cookie).isNotNull();
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getPath()).isEqualTo("/");
        assertThat(cookie.getAttribute("SameSite")).isEqualToIgnoringCase("Lax");
        JsonNode csrf = jsonMapper.readTree(result.getResponse().getContentAsString());
        mockMvc.perform(post("/api/auth/logout").cookie(cookie)
                        .header(csrf.get("headerName").asText(), csrf.get("token").asText()))
                .andExpect(status().isNoContent())
                .andExpect(cookie().maxAge("FAIRPLAY_SESSION", 0));
    }

    @Test
    void rejectsMissingCsrfForLoginAndLogout() throws Exception {
        for (String endpoint : new String[]{"/api/auth/google", "/api/auth/logout"}) {
            mockMvc.perform(post(endpoint)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
        }
    }

    @Test
    void corsAllowsSupportedMethodsAndOnlyConfiguredOrigins() throws Exception {
        for (String origin : new String[]{"http://localhost:3000", "https://fairplay-fe.vercel.app"}) {
            for (String method : new String[]{"GET", "POST", "PATCH", "PUT", "DELETE"}) {
                mockMvc.perform(options("/api/me").header("Origin", origin)
                                .header("Access-Control-Request-Method", method)
                                .header("Access-Control-Request-Headers", "content-type,x-csrf-token"))
                        .andExpect(status().isOk())
                        .andExpect(header().string("Access-Control-Allow-Origin", origin))
                        .andExpect(header().string("Access-Control-Allow-Credentials", "true"));
            }
        }
        mockMvc.perform(options("/api/me").header("Origin", "https://evil.example")
                        .header("Access-Control-Request-Method", "DELETE"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
        mockMvc.perform(options("/api/me").header("Origin", "http://localhost:3000")
                        .header("Access-Control-Request-Method", "TRACE"))
                .andExpect(status().isForbidden());
    }
}
