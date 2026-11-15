package com.fairplay.announcement;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class AnnouncementIntegrationTest extends PostgresIntegrationTest {
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired JdbcTemplate jdbcTemplate;

    UUID manager;
    UUID member;
    UUID outsider;
    long spaceId;
    long otherSpaceId;

    @BeforeEach
    void setUp() {
        manager = user("manager");
        member = user("member");
        outsider = user("outsider");
        spaceId = spaceService.createSpace(manager, "공지 스페이스", null,
                LocalDateTime.parse("2026-10-01T09:00:00"),
                LocalDateTime.parse("2026-12-01T18:00:00")).getId();
        spaceMembershipRepository.save(new SpaceMembership(spaceId, member, SpaceMemberRole.USER));
        otherSpaceId = spaceService.createSpace(outsider, "다른 스페이스", null,
                LocalDateTime.parse("2026-10-01T09:00:00"),
                LocalDateTime.parse("2026-12-01T18:00:00")).getId();
    }

    @Test
    @DisplayName("관리자는 공지를 버전 검증과 감사 기록으로 생성·수정·삭제한다")
    void managerCrudUsesVersioningOrderingAndContentFreeAuditLogs() throws Exception {
        long ordinary = create(manager, "일반 공지", "일반 본문", false);
        long pinned = create(manager, "고정 공지", "절대 감사 로그에 남지 않는 비밀 본문", true);

        mockMvc.perform(get(path()).with(as(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCount").value(2))
                .andExpect(jsonPath("$.items[0].id").value(pinned))
                .andExpect(jsonPath("$.items[0].pinned").value(true))
                .andExpect(jsonPath("$.items[1].id").value(ordinary));

        mockMvc.perform(get(path(pinned)).with(as(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authorId").value(manager.toString()))
                .andExpect(jsonPath("$.authorName").value("manager"))
                .andExpect(jsonPath("$.version").value(0));

        mockMvc.perform(patch(path(pinned)).with(as(manager)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(update(1, "수정", "수정 본문", false)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ANNOUNCEMENT_VERSION_CONFLICT"));

        mockMvc.perform(patch(path(pinned)).with(as(manager)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(update(0, " 수정 공지 ", " 수정 본문 ", false)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("수정 공지"))
                .andExpect(jsonPath("$.content").value("수정 본문"))
                .andExpect(jsonPath("$.version").value(1));

        mockMvc.perform(delete(path(pinned)).param("expectedVersion", "1").with(as(manager)).with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(get(path(pinned)).with(as(member)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ANNOUNCEMENT_NOT_FOUND"));

        assertThat(jdbcTemplate.queryForList("SELECT action FROM activity_logs WHERE target_type = 'ANNOUNCEMENT' ORDER BY id", String.class))
                .containsExactly("ANNOUNCEMENT_CREATED", "ANNOUNCEMENT_CREATED", "ANNOUNCEMENT_UPDATED", "ANNOUNCEMENT_DELETED");
        assertThat(jdbcTemplate.queryForList("SELECT before_json::text || after_json::text FROM activity_logs "
                        + "WHERE target_type = 'ANNOUNCEMENT'", String.class))
                .noneMatch(snapshot -> snapshot.contains("비밀 본문") || snapshot.contains("수정 본문"));
    }

    @Test
    @DisplayName("스페이스 관리자만 공지를 변경하고 회원만 조회한다")
    void onlyManagersWriteAndSpaceMembershipIsRequired() throws Exception {
        long announcementId = create(manager, "권한 공지", "본문", false);

        mockMvc.perform(post(path()).with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(create("권한 없음", "본문", false)))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch(path(announcementId)).with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(update(0, "수정", "본문", false)))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete(path(announcementId)).param("expectedVersion", "0").with(as(member)).with(csrf()))
                .andExpect(status().isForbidden());

        mockMvc.perform(get(path()).with(as(outsider)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/spaces/{spaceId}/announcements/{announcementId}", otherSpaceId, announcementId)
                        .with(as(outsider)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/spaces/{spaceId}/announcements", 999999L).with(as(manager)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SPACE_NOT_FOUND"));
    }

    @Test
    @DisplayName("공지사항 요청은 인증·CSRF·입력 형식을 검증한다")
    void requestValidationAndSecurityFollowTheCommonContract() throws Exception {
        mockMvc.perform(get(path())).andExpect(status().isUnauthorized());
        mockMvc.perform(post(path()).with(as(manager)).contentType(MediaType.APPLICATION_JSON)
                        .content(create("CSRF", "본문", false)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(path()).with(as(manager)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(create("   ", "본문", false)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc.perform(get(path()).with(as(member)).param("page", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    private long create(UUID actor, String title, String content, boolean pinned) throws Exception {
        String body = mockMvc.perform(post(path()).with(as(actor)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(create(title, content, pinned)))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(body).get("id").asLong();
    }

    private String path() {
        return "/api/spaces/" + spaceId + "/announcements";
    }

    private String path(long announcementId) {
        return path() + "/" + announcementId;
    }

    private String create(String title, String content, boolean pinned) throws Exception {
        return jsonMapper.writeValueAsString(java.util.Map.of("title", title, "content", content, "pinned", pinned));
    }

    private String update(long expectedVersion, String title, String content, boolean pinned) throws Exception {
        return jsonMapper.writeValueAsString(java.util.Map.of("expectedVersion", expectedVersion,
                "title", title, "content", content, "pinned", pinned));
    }

    private UUID user(String name) {
        String subject = UUID.randomUUID().toString();
        return authService.login(new GoogleIdentity(subject, subject + "@example.com", name)).id();
    }

    private RequestPostProcessor as(UUID userId) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(userId.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }
}
