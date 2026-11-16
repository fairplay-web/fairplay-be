package com.fairplay.briefing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.briefing.service.TeamBriefingWorker;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.dto.UpdateDeliverableRequest;
import com.fairplay.deliverable.service.DeliverableCommandService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskContributionRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskAssignment;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.task.service.TaskCommandService;
import com.fairplay.task.service.TaskQueryService;
import com.fairplay.taskcomment.dto.request.CreateTaskCommentRequest;
import com.fairplay.taskcomment.service.TaskCommentService;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
class TeamBriefingIntegrationTest extends PostgresIntegrationTest {
    protected static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 10, 12, 0);
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired TaskAssignmentRepository taskAssignmentRepository;
    @MockitoBean Clock clock;
    @Autowired TaskCommandService taskCommandService;
    @Autowired TaskQueryService taskQueryService;
    @Autowired TaskCommentService taskCommentService;
    @Autowired DeliverableCommandService deliverableCommandService;
    @Autowired TeamBriefingWorker teamBriefingWorker;
    @Autowired PlatformTransactionManager platformTransactionManager;
    UUID manager, leader, colleague, unassigned;
    long spaceId, teamId;

    @BeforeEach
    void fixture() {
        when(clock.getZone()).thenReturn(ZoneId.of("Asia/Seoul"));
        when(clock.instant()).thenReturn(NOW.atZone(ZoneId.of("Asia/Seoul")).toInstant());
        manager = user("관리자");
        leader = user("리더");
        colleague = user("팀원");
        unassigned = user("미소속");
        var space =
                spaceService.createSpace(manager, "팀 브리핑", null, NOW.minusDays(30), NOW.plusDays(30));
        spaceId = space.getId();
        spaceService.updateTeamBuildingPeriod(manager, spaceId, NOW.minusDays(1), NOW.plusDays(1), 0L);
        for (UUID id : List.of(leader, colleague, unassigned)) {
            spaceMembershipRepository.save(
                    new SpaceMembership(spaceId, id, SpaceMemberRole.USER, NOW.minusDays(1)));
        }
        teamId = teamService.createTeam(leader, spaceId, "첫 팀").id();
        teamMembershipRepository.save(
                new TeamMembership(teamId, spaceId, colleague, TeamMembershipStatus.APPROVED, NOW));
    }

    @Test
    @DisplayName("팀 변화에서 중요 변경 두 건을 고르고 같은 작업의 상태·마감·댓글을 통합한다")
    void collectsAndRanksTeamChanges() throws Exception {
        long urgent = task("발표 자료", "TODO", NOW.plusHours(18), 1, Map.of(leader, 100));
        long done = task("로그인 API", "IN_PROGRESS", NOW.plusDays(2), 1, Map.of(leader, 100));
        long commentOnly = task("검토 작업", "TODO", NOW.plusDays(3), 1, Map.of(leader, 100));
        jdbcTemplate.update(
                """
INSERT INTO team_briefing_events(team_id,actor_id,target_type,target_id,title,event_type,occurred_at,event_data)
VALUES (?,?,'TASK',?,'발표 자료','TASK_REVISING',?,'{"previousStatus":"DONE","status":"REVISING"}')
""",
                teamId,
                leader,
                urgent,
                NOW.minusHours(1));
        teamBriefingWorker.publishChanges();
        String baseline = briefing(leader).path("ackToken").asString();
        acknowledge(leader, baseline);
        jdbcTemplate.update(
                """
INSERT INTO team_briefing_events(team_id,actor_id,target_type,target_id,title,event_type,occurred_at,event_data)
VALUES (?,?,'TASK',?,'발표 자료','TASK_REVISING',?,'{"previousStatus":"DONE","status":"REVISING"}')
""",
                teamId,
                leader,
                urgent,
                NOW);
        taskCommandService.updateTask(
                leader,
                urgent,
                new UpdateTaskRequest(0L, null, null, null, null, NOW.plusHours(17), null, null, null));
        jdbcTemplate.update("UPDATE tasks SET status='REVISING' WHERE id=?", urgent);
        taskCommentService.create(colleague, urgent, new CreateTaskCommentRequest("비공개 댓글 원문입니다"));
        jdbcTemplate.update("UPDATE tasks SET status='DONE',completed_at=? WHERE id=?", NOW, done);
        jdbcTemplate.update(
                """
INSERT INTO team_briefing_events(team_id,actor_id,target_type,target_id,title,event_type,occurred_at,event_data)
VALUES (?,?,'TASK',?,'로그인 API','TASK_COMPLETED',?,'{"previousStatus":"IN_PROGRESS","status":"DONE"}')
""",
                teamId,
                leader,
                done,
                NOW);
        taskCommentService.create(colleague, commentOnly, new CreateTaskCommentRequest("댓글 하나"));
        taskCommentService.create(colleague, commentOnly, new CreateTaskCommentRequest("댓글 둘"));
        deliverableCommandService.createTextDeliverable(
                leader, teamId, new CreateDeliverableRequest(null, "API 명세서", null, "본문"));
        teamBriefingWorker.publishChanges();

        var result = briefing(leader);
        assertThat(result.path("totalEventCount").asInt()).isEqualTo(4);
        assertThat(result.path("highlights").size()).isEqualTo(2);
        assertThat(result.path("additionalCount").asInt()).isEqualTo(2);
        var highlight = result.path("highlights").get(0);
        assertThat(highlight.path("targetId").asLong()).isEqualTo(urgent);
        assertThat(highlight.path("type").asString()).isEqualTo("TASK_REVISING_DUE_SOON");
        assertThat(highlight.path("description").asString()).contains("17시간");
        assertThat(result.path("highlights").get(1).path("type").asString())
                .isEqualTo("TASK_COMPLETED");
        assertThat(result.path("headline").asString()).isEqualTo("새로운 변경이 4건 있어요.");
        assertThat(highlight.path("title").asString()).isEqualTo("발표 자료");
        assertThat(highlight.path("changeDescription").asString()).isEqualTo("작업이 수정 중으로 변경됐어요.");
        assertThat(highlight.path("description").asString()).contains("마감 11/11 06:00 → 11/11 05:00", "새 댓글 1건");
        assertThat(result.path("items").toString()).contains("댓글 2건이 추가됐어요.");
        assertThat(result.path("highlights").get(1).path("description").isNull()).isTrue();
        assertThat(result.toString()).doesNotContain("비공개 댓글 원문입니다");
        acknowledge(leader, result.path("ackToken").asString());
        assertThat(briefing(leader).path("hasUpdates").asBoolean()).isFalse();
        assertThat(briefing(colleague).path("hasUpdates").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("산출물 수정 브리핑은 실제 내용이 바뀐 경우에만 기록한다")
    void recordsOnlyActualDeliverableChanges() throws Exception {
        // given
        var deliverable = deliverableCommandService.createTextDeliverable(
                leader, teamId, new CreateDeliverableRequest(null, "API 명세서", null, "본문"));
        teamBriefingWorker.publishChanges();
        acknowledge(colleague, briefing(colleague).path("ackToken").asString());

        // when
        advance(60);
        var sameTitle = jsonMapper.convertValue(
                Map.of("expectedVersion", deliverable.version(), "title", deliverable.title()),
                UpdateDeliverableRequest.class);
        var revised = deliverableCommandService.update(leader, deliverable.id(), sameTitle, null);
        teamBriefingWorker.publishChanges();

        // then
        assertThat(briefing(colleague).path("hasUpdates").asBoolean()).isFalse();

        // when
        advance(120);
        var changedTitle = jsonMapper.convertValue(
                Map.of("expectedVersion", revised.version(), "title", "개정 API 명세서"),
                UpdateDeliverableRequest.class);
        deliverableCommandService.update(leader, deliverable.id(), changedTitle, null);
        teamBriefingWorker.publishChanges();

        // then
        var item = briefing(colleague).path("items").get(0);
        assertThat(item.path("type").asString()).isEqualTo("DELIVERABLE_UPDATED");
        assertThat(item.path("targetId").asLong()).isEqualTo(deliverable.id());
    }

    @Test
    @DisplayName("실제 작업 완료와 재수정 전환을 팀 브리핑에서 확인한다")
    void recordsCompletionAndRevision() throws Exception {
        long taskId = createTask("완료 후 보완");
        taskCommandService.updateTask(
                leader,
                taskId,
                new UpdateTaskRequest(
                        taskQueryService.getTask(leader, taskId).task().version(),
                        null,
                        null,
                        null,
                        null,
                        null,
                        TaskStatus.IN_PROGRESS,
                        null, null));
        var description = new UpdateTaskContributionRequest();
        description.setExpectedVersion(taskQueryService.getTask(leader, taskId).task().version());
        description.setContributionDescription("요구한 문서를 작성하고 결과를 검증했습니다.");
        taskCommandService.updateContribution(leader, taskId, description);
        deliverableCommandService.createTextDeliverable(
                leader, teamId, new CreateDeliverableRequest(taskId, "제출 문서", null, "작업 결과"));
        teamBriefingWorker.publishChanges();
        acknowledge(leader, briefing(leader).path("ackToken").asString());
        taskCommandService.updateTask(
                leader,
                taskId,
                new UpdateTaskRequest(
                        taskQueryService.getTask(leader, taskId).task().version(),
                        null,
                        null,
                        null,
                        null,
                        null,
                        TaskStatus.DONE,
                        null, null));
        teamBriefingWorker.publishChanges();
        var completed = briefing(leader);
        assertThat(completed.path("items").get(0).path("type").asString())
                .isEqualTo("TASK_COMPLETED");
        acknowledge(leader, completed.path("ackToken").asString());
        taskCommandService.updateTask(
                leader,
                taskId,
                new UpdateTaskRequest(
                        taskQueryService.getTask(leader, taskId).task().version(),
                        null,
                        null,
                        null,
                        null,
                        null,
                        TaskStatus.REVISING,
                        null, null));
        teamBriefingWorker.publishChanges();
        assertThat(briefing(leader).path("items").get(0).path("type").asString())
                .isEqualTo("TASK_REVISING");
    }

    @Test
    @DisplayName("첫 방문은 최근 7일이며 새 지연은 한 번만 알리고 완료 작업과 오래된 지연을 반복하지 않는다")
    void firstVisitAndNewOverdue() throws Exception {
        task("오래된 지연", "TODO", NOW.minusDays(9), 1, Map.of(leader, 100));
        long newlyOverdue = task("새 지연", "TODO", NOW.minusHours(1), 1, Map.of(leader, 100));
        task("완료 작업", "DONE", NOW.minusHours(2), 1, Map.of(leader, 100));
        teamBriefingWorker.publishChanges();
        var result = briefing(leader);
        assertThat(result.path("totalEventCount").asInt()).isEqualTo(1);
        assertThat(result.path("highlights").get(0).path("type").asString())
                .isEqualTo("TASK_BECAME_OVERDUE");
        assertThat(result.path("highlights").get(0).path("targetId").asLong())
                .isEqualTo(newlyOverdue);
        assertThat(result.toString()).doesNotContain("오래된 지연", "완료 작업");
        acknowledge(leader, result.path("ackToken").asString());
        advance(60);
        teamBriefingWorker.publishChanges();
        assertThat(briefing(leader).path("hasUpdates").asBoolean()).isFalse();
        taskCommandService.updateTask(
                leader,
                newlyOverdue,
                new UpdateTaskRequest(0L, null, null, null, null, NOW.plusHours(1), null, null, null));
        teamBriefingWorker.publishChanges();
        acknowledge(leader, briefing(leader).path("ackToken").asString());
        advance(2 * 60 * 60);
        teamBriefingWorker.publishChanges();
        assertThat(briefing(leader).path("highlights").get(0).path("type").asString())
                .isEqualTo("TASK_BECAME_OVERDUE");
    }

    @Test
    @DisplayName("조회된 범위 확인은 뒤에 생성되거나 늦게 공개된 변경을 지우지 않는다")
    void preservesNewAndLatePublishedChanges() throws Exception {
        createTask("첫 작업");
        teamBriefingWorker.publishChanges();
        var first = briefing(leader);
        createTask("다음 작업");
        acknowledge(leader, first.path("ackToken").asString());
        teamBriefingWorker.publishChanges();
        var next = briefing(leader);
        assertThat(next.path("totalEventCount").asInt()).isEqualTo(1);
        assertThat(next.path("items").get(0).path("title").asString()).contains("다음 작업");
    }

    @Test
    @DisplayName("여러 창의 확인 순서와 중복 요청이 확인 기준을 후퇴시키지 않는다")
    void acknowledgesMonotonically() throws Exception {
        createTask("첫 작업");
        teamBriefingWorker.publishChanges();
        var first = briefing(leader);
        advance(30);
        createTask("두 번째");
        teamBriefingWorker.publishChanges();
        var second = briefing(leader);
        acknowledge(leader, second.path("ackToken").asString());
        acknowledge(leader, first.path("ackToken").asString());
        acknowledge(leader, second.path("ackToken").asString());
        var result = briefing(leader);
        assertThat(result.path("hasUpdates").asBoolean()).isFalse();
        assertThat(result.path("lastReadAt").asString()).isEqualTo(second.path("asOf").asString());
    }

    @Test
    @DisplayName("늦게 커밋된 과거 변경은 앞선 브리핑 확인 이후에도 다음 응답에 남는다")
    void preservesLateCommit() throws Exception {
        var recorded = new CountDownLatch(1);
        var commit = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var pending =
                    executor.submit(
                            () ->
                                    new TransactionTemplate(platformTransactionManager)
                                            .executeWithoutResult(
                                                    transaction -> {
                                                        createTask("늦은 커밋");
                                                        recorded.countDown();
                                                        try {
                                                            if (!commit.await(10, TimeUnit.SECONDS))
                                                                throw new AssertionError(
                                                                        "커밋 대기 시간 초과");
                                                        } catch (InterruptedException failure) {
                                                            throw new IllegalStateException(
                                                                    failure);
                                                        }
                                                    }));
            assertThat(recorded.await(5, TimeUnit.SECONDS)).isTrue();
            createTask("먼저 커밋");
            teamBriefingWorker.publishChanges();
            var first = briefing(leader);
            assertThat(first.toString()).doesNotContain("늦은 커밋");
            acknowledge(leader, first.path("ackToken").asString());
            commit.countDown();
            pending.get(5, TimeUnit.SECONDS);
        } finally {
            commit.countDown();
        }
        teamBriefingWorker.publishChanges();
        assertThat(briefing(leader).path("items").get(0).path("title").asString())
                .contains("늦은 커밋");
    }

    @Test
    @DisplayName("담당 정보 변경은 새로운 담당자에게 통합된 변경으로 제공한다")
    void recordsAssigneeChanges() throws Exception {
        var task = createTask("인계 작업");
        teamBriefingWorker.publishChanges();
        acknowledge(colleague, briefing(colleague).path("ackToken").asString());
        taskCommandService.updateTask(
                leader,
                task,
                new UpdateTaskRequest(
                        0L,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        List.of(new TaskAssigneeRequest(colleague, 100)), null));
        teamBriefingWorker.publishChanges();
        var result = briefing(colleague);
        assertThat(result.path("highlights").get(0).path("type").asString())
                .isEqualTo("TASK_ASSIGNEES_CHANGED");
        assertThat(result.path("totalEventCount").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("삭제된 자료·댓글과 롤백된 변경을 제공하지 않는다")
    void excludesRemovedAndRolledBackChanges() throws Exception {
        long task = createTask("작업");
        teamBriefingWorker.publishChanges();
        acknowledge(leader, briefing(leader).path("ackToken").asString());
        var material =
                deliverableCommandService.createTextDeliverable(
                        leader, teamId, new CreateDeliverableRequest(null, "자료", null, "본문"));
        deliverableCommandService.delete(leader, material.id(), material.version());
        var comment = taskCommentService.create(colleague, task, new CreateTaskCommentRequest("삭제 예정"));
        taskCommentService.delete(colleague, comment.id());
        new TransactionTemplate(platformTransactionManager)
                .executeWithoutResult(
                        transaction -> {
                            createTask("롤백 작업");
                            transaction.setRollbackOnly();
                        });
        teamBriefingWorker.publishChanges();
        assertThat(briefing(leader).path("hasUpdates").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("승인 팀원만 읽고 확인하며 토큰의 사용자·팀·만료와 CSRF를 검증한다")
    void accessAndTokenContracts() throws Exception {
        createTask("조회할 작업");
        teamBriefingWorker.publishChanges();
        for (UUID forbidden : List.of(manager, unassigned, user("외부인"))) {
            mockMvc.perform(request(forbidden, "")).andExpect(status().isForbidden());
        }
        mockMvc.perform(get("/api/teams/{id}/briefing", teamId)).andExpect(status().isUnauthorized());
        String token = briefing(leader).path("ackToken").asString();
        mockMvc.perform(ackRequest(colleague, teamId, token)).andExpect(status().isForbidden());
        mockMvc.perform(
                        post("/api/teams/{id}/briefing/acknowledge", teamId)
                                .with(
                                        authentication(
                                                UsernamePasswordAuthenticationToken.authenticated(
                                                        leader.toString(), null, List.of())))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(jsonMapper.writeValueAsString(Map.of("ackToken", token))))
                .andExpect(status().isForbidden());
        var otherSpace =
                spaceService.createSpace(leader, "다른 프로젝트", null, NOW.minusDays(1), NOW.plusDays(10));
        spaceService.updateTeamBuildingPeriod(
                leader, otherSpace.getId(), NOW.minusHours(1), NOW.plusDays(1), 0L);
        long otherTeam = teamService.createTeam(leader, otherSpace.getId(), "다른 팀").id();
        mockMvc.perform(ackRequest(leader, otherTeam, token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TEAM_BRIEFING_SCOPE_MISMATCH"));
        advance(15 * 60);
        mockMvc.perform(ackRequest(leader, teamId, token))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("TEAM_BRIEFING_EXPIRED"));
    }

    @Test
    @DisplayName("완료한 작업은 지연으로 설명하지 않고 확인하지 않은 팀원은 재방문해도 변경을 받는다")
    void currentStateAndRevisit() throws Exception {
        long task = task("완료로 바뀐 작업", "IN_PROGRESS", NOW.minusHours(1), 1, Map.of(leader, 100));
        teamBriefingWorker.publishChanges();
        jdbcTemplate.update("UPDATE tasks SET status='DONE',completed_at=? WHERE id=?", NOW, task);
        assertThat(briefing(leader).path("hasUpdates").asBoolean()).isFalse();
        createTask("다시 볼 작업");
        teamBriefingWorker.publishChanges();
        assertThat(briefing(leader).path("totalEventCount").asInt()).isEqualTo(1);
        assertThat(briefing(leader).path("totalEventCount").asInt()).isEqualTo(1);
        jdbcTemplate.update("DELETE FROM team_memberships WHERE team_id=? AND user_id=?", teamId, leader);
        mockMvc.perform(request(leader, "")).andExpect(status().isForbidden());
    }

    private long createTask(String title) {
        return taskCommandService
                .createTask(
                        leader,
                        teamId,
                        new CreateTaskRequest(
                                title,
                                "수행 내용",
                                30,
                                NOW,
                                NOW.plusDays(2),
                                List.of(new TaskAssigneeRequest(leader, 100))))
                .id();
    }

    @Test
    @DisplayName("개별 항목 확인은 다른 항목과 사용자, 조회 이후의 같은 대상 변경을 보존한다")
    void acknowledgesOnlySelectedItem() throws Exception {
        long first = createTask("개별 확인 작업");
        long second = createTask("아직 확인하지 않은 작업");
        teamBriefingWorker.publishChanges();
        var initial = briefing(leader);
        String token = initial.path("ackToken").asString();
        String itemId = "task-" + first;
        for (int repeat = 0; repeat < 2; repeat++) {
            mockMvc.perform(ackRequest(leader, teamId, token)
                    .content(jsonMapper.writeValueAsString(Map.of("ackToken", token, "itemId", itemId))))
                    .andExpect(status().isNoContent());
        }
        var remaining = briefing(leader);
        assertThat(remaining.path("totalEventCount").asInt()).isEqualTo(1);
        assertThat(remaining.path("items").get(0).path("targetId").asLong()).isEqualTo(second);
        assertThat(remaining.path("lastReadAt").isNull()).isTrue();
        assertThat(briefing(colleague).path("totalEventCount").asInt()).isEqualTo(2);
        taskCommentService.create(colleague, first, new CreateTaskCommentRequest("조회 이후의 새 댓글"));
        teamBriefingWorker.publishChanges();
        mockMvc.perform(ackRequest(leader, teamId, token)
                .content(jsonMapper.writeValueAsString(Map.of("ackToken", token, "itemId", itemId))))
                .andExpect(status().isNoContent());
        var next = briefing(leader);
        assertThat(next.path("totalEventCount").asInt()).isEqualTo(2);
        assertThat(next.path("items").toString()).contains("댓글 1건이 추가됐어요.");
        acknowledge(leader, next.path("ackToken").asString());
        assertThat(briefing(leader).path("hasUpdates").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("개별 확인도 토큰 소유자·팀·만료를 검증하고 조회 구간 밖 항목은 거부한다")
    void validatesIndividualAcknowledgement() throws Exception {
        long first = createTask("조회한 작업");
        teamBriefingWorker.publishChanges();
        String token = briefing(leader).path("ackToken").asString();
        String body = jsonMapper.writeValueAsString(Map.of("ackToken", token, "itemId", "task-" + first));
        mockMvc.perform(ackRequest(colleague, teamId, token).content(body)).andExpect(status().isForbidden());
        mockMvc.perform(ackRequest(leader, teamId, token).content(jsonMapper.writeValueAsString(
                Map.of("ackToken", token, "itemId", "task-999999"))))
                .andExpect(status().isBadRequest());
        long later = createTask("조회 이후 작업");
        teamBriefingWorker.publishChanges();
        mockMvc.perform(ackRequest(leader, teamId, token).content(jsonMapper.writeValueAsString(
                Map.of("ackToken", token, "itemId", "task-" + later))))
                .andExpect(status().isBadRequest());
        advance(16 * 60);
        mockMvc.perform(ackRequest(leader, teamId, token).content(body)).andExpect(status().isGone());
        assertThat(briefing(leader).path("totalEventCount").asInt()).isEqualTo(2);
    }

    private JsonNode briefing(UUID userId) throws Exception {
        return read(request(userId, ""));
    }

    private void acknowledge(UUID userId, String token) throws Exception {
        mockMvc.perform(ackRequest(userId, teamId, token)).andExpect(status().isNoContent());
    }

    private MockHttpServletRequestBuilder ackRequest(UUID userId, long team, String token)
            throws Exception {
        return post("/api/teams/{id}/briefing/acknowledge", team)
                .with(
                        authentication(
                                UsernamePasswordAuthenticationToken.authenticated(
                                        userId.toString(), null, List.of())))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of("ackToken", token)));
    }

    private void advance(long seconds) {
        when(clock.instant())
                .thenReturn(NOW.plusSeconds(seconds).atZone(ZoneId.of("Asia/Seoul")).toInstant());
    }

    private long task(
            String title,
            String status,
            LocalDateTime dueAt,
            int weight,
            Map<UUID, Integer> allocation) {
        var task =
                taskRepository.saveAndFlush(
                        new Task(
                                teamId,
                                title,
                                "계약 확인 자료",
                                weight,
                                NOW.minusDays(20),
                                dueAt,
                                NOW.minusDays(20)));
        taskAssignmentRepository.saveAllAndFlush(
                allocation.entrySet().stream()
                        .map(
                                entry ->
                                        new TaskAssignment(
                                                task.getId(), entry.getKey(), entry.getValue()))
                        .toList());
        jdbcTemplate.update(
                "UPDATE tasks SET status=?,completed_at=? WHERE id=?",
                status,
                status.equals("DONE") ? NOW : null,
                task.getId());
        return task.getId();
    }

    private UUID user(String name) {
        String subject = UUID.randomUUID().toString();
        return authService.login(new GoogleIdentity(subject, subject + "@example.invalid", name)).id();
    }

    private MockHttpServletRequestBuilder request(UUID id, String endpoint) {
        return get("/api/teams/{id}/briefing" + endpoint, teamId)
                .with(
                        authentication(
                                UsernamePasswordAuthenticationToken.authenticated(
                                        id.toString(), null, List.of())));
    }

    private JsonNode read(MockHttpServletRequestBuilder request) throws Exception {
        return jsonMapper.readTree(
                mockMvc.perform(request)
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsByteArray());
    }
}
