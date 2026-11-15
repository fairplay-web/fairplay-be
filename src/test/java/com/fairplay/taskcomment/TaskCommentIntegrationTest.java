package com.fairplay.taskcomment;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.dto.response.TaskResponse;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.service.TaskCommandService;
import com.fairplay.task.service.TaskQueryService;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamApplicationService;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class TaskCommentIntegrationTest extends PostgresIntegrationTest {
    private static final Instant START = Instant.parse("2026-10-20T03:00:00Z");

    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamService teamService;
    @Autowired TeamApplicationService teamApplicationService;
    @Autowired TaskCommandService taskCommandService;
    @Autowired TaskQueryService taskQueryService;
    @Autowired TeamDeletionService teamDeletionService;
    @MockitoBean Clock clock;

    UUID manager;
    UUID leader;
    UUID member;
    UUID colleague;
    Long teamId;
    Map<UUID, String> displayNames = new HashMap<>();

    @BeforeEach
    void prepareTeam() {
        when(clock.instant()).thenReturn(START);
        when(clock.getZone()).thenReturn(ZoneOffset.ofHours(9));
        manager = user();
        leader = user();
        member = user();
        colleague = user();
        var space = spaceService.createSpace(manager, "댓글 계약", null, now().plusDays(10), now().plusDays(20));
        spaceService.updateTeamBuildingPeriod(manager, space.getId(), now().minusDays(1), now().plusHours(1), space.getVersion());
        for (UUID userId : List.of(leader, member, colleague)) {
            spaceMembershipRepository.save(new SpaceMembership(space.getId(), userId, SpaceMemberRole.USER));
        }
        teamId = teamService.createTeam(leader, space.getId(), "댓글 팀").id();
        for (UUID userId : List.of(member, colleague)) {
            teamApplicationService.decideApplication(leader, teamApplicationService.apply(userId, teamId).getId(), TeamMembershipStatus.APPROVED);
        }
    }

    @Test
    @DisplayName("승인 팀원은 댓글을 작성하고 생성 순서로 조회한다")
    void createsAndListsCommentsWithoutChangingTask() throws Exception {
        TaskResponse task = createTask(TaskStatus.TODO);
        long version = task.version();
        String beforeUpdatedAt = task.updatedAt().toString();
        String firstCommentId = mockMvc.perform(post("/api/tasks/{taskId}/comments", task.id()).with(as(member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"  첫 댓글\\n내용  \"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.taskId").value(task.id()))
                .andExpect(jsonPath("$.authorId").value(member.toString()))
                .andExpect(jsonPath("$.authorName").value(displayNames.get(member)))
                .andExpect(jsonPath("$.content").value("첫 댓글\n내용"))
                .andReturn().getResponse().getContentAsString();
        mockMvc.perform(post("/api/tasks/{taskId}/comments", task.id()).with(as(leader)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"두 번째 댓글\"}"))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/tasks/{taskId}/comments", task.id()).with(as(colleague)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].content").value("첫 댓글\n내용"))
                .andExpect(jsonPath("$[1].content").value("두 번째 댓글"));
        TaskResponse unchanged = taskQueryService.getTask(member, task.id()).task();
        assertThat(unchanged.version()).isEqualTo(version);
        assertThat(unchanged.updatedAt().toString()).isEqualTo(beforeUpdatedAt);
        assertThat(firstCommentId).contains("첫 댓글");
    }

    @Test
    @DisplayName("댓글은 작성자인 현재 승인 팀원만 수정·삭제하고 본문과 페이지 경계를 검증한다")
    void restrictsCommentChangesToCurrentAuthorAndValidContent() throws Exception {
        TaskResponse task = createTask(TaskStatus.IN_PROGRESS);
        long commentId = comment(member, task.id(), "원본 댓글");

        mockMvc.perform(patch("/api/task-comments/{commentId}", commentId).with(as(leader)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"리더 수정\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(delete("/api/task-comments/{commentId}", commentId).with(as(leader)).with(csrf()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(patch("/api/task-comments/{commentId}", commentId).with(as(member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"  수정 댓글  \"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content").value("수정 댓글"));
        for (String content : List.of("", " ", "가".repeat(2001))) {
            mockMvc.perform(post("/api/tasks/{taskId}/comments", task.id()).with(as(member)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(java.util.Map.of("content", content))))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mockMvc.perform(get("/api/tasks/{taskId}/comments", task.id()).param("page", "-1").with(as(member)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc.perform(get("/api/tasks/{taskId}/comments", task.id()).param("size", "101").with(as(member)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc.perform(delete("/api/task-comments/{commentId}", commentId).with(as(member)).with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(patch("/api/task-comments/{commentId}", commentId).with(as(member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"다시 수정\"}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("COMMENT_NOT_FOUND"));
    }

    @Test
    @DisplayName("댓글은 관리자만의 권한을 허용하지 않고 삭제 동의 중에는 쓰기를 막되 조회는 허용한다")
    void separatesMembershipReadAndWritePermissionsFromDeletionFreeze() throws Exception {
        TaskResponse task = createTask(TaskStatus.IN_PROGRESS);
        mockMvc.perform(post("/api/tasks/{taskId}/comments", task.id()).with(as(member))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"CSRF 없는 댓글\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
        mockMvc.perform(get("/api/tasks/{taskId}/comments", task.id()).with(as(manager)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(post("/api/tasks/{taskId}/comments", task.id()).with(as(manager)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"관리자 댓글\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        long commentId = comment(member, task.id(), "삭제 동의 전 댓글");
        teamDeletionService.createDeletionRequest(leader, teamId);
        mockMvc.perform(get("/api/tasks/{taskId}/comments", task.id()).with(as(leader)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(commentId));
        mockMvc.perform(post("/api/tasks/{taskId}/comments", task.id()).with(as(colleague)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"동결 중 댓글\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TEAM_DELETION_IN_PROGRESS"));
        mockMvc.perform(patch("/api/task-comments/{commentId}", commentId).with(as(member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"동결 중 수정\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TEAM_DELETION_IN_PROGRESS"));
        mockMvc.perform(delete("/api/task-comments/{commentId}", commentId).with(as(member)).with(csrf()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TEAM_DELETION_IN_PROGRESS"));
    }

    private TaskResponse createTask(TaskStatus status) {
        TaskResponse task = taskCommandService.createTask(member, teamId, new CreateTaskRequest("댓글 대상", "댓글 API를 확인하는 작업입니다.", 30,
                now(), now().plusDays(1), List.of(new TaskAssigneeRequest(member, 100))));
        if (status == TaskStatus.TODO) return task;
        TaskResponse inProgress = taskCommandService.updateTask(member, task.id(), new UpdateTaskRequest(task.version(), null, null,
                null, null, null, TaskStatus.IN_PROGRESS, null, null));
        if (status == TaskStatus.IN_PROGRESS) return inProgress;
        return taskCommandService.updateTask(member, task.id(), new UpdateTaskRequest(inProgress.version(), null, null,
                null, null, null, TaskStatus.REVISING, null, null));
    }

    private long comment(UUID author, long taskId, String content) throws Exception {
        return jsonMapper.readTree(mockMvc.perform(post("/api/tasks/{taskId}/comments", taskId).with(as(author)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(java.util.Map.of("content", content))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("id").asLong();
    }

    private UUID user() {
        String subject = UUID.randomUUID().toString();
        String displayName = "사용자-" + subject;
        UUID userId = authService.login(new GoogleIdentity(subject, subject + "@example.com", displayName)).id();
        displayNames.put(userId, displayName);
        return userId;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private RequestPostProcessor as(UUID userId) {
        return authentication(new UsernamePasswordAuthenticationToken(userId.toString(), null, List.of()));
    }
}
