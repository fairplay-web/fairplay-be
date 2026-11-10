package com.fairplay.assistant;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskAssignment;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.task.repository.TaskRepository;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import com.fairplay.task.service.TaskService;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.taskcomment.service.TaskCommentService;
import com.fairplay.taskcomment.dto.request.CreateTaskCommentRequest;
import com.fairplay.deliverable.service.DeliverableService;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.announcement.service.AnnouncementService;
import com.fairplay.announcement.dto.request.CreateAnnouncementRequest;
import com.fairplay.announcement.dto.request.UpdateAnnouncementRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.http.MediaType;
import java.util.concurrent.*;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class AssistantBriefingIntegrationTest extends PostgresIntegrationTest {
    protected static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 10, 12, 0);
    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthService auth;
    @Autowired SpaceService spaces;
    @Autowired TeamService teams;
    @Autowired SpaceMembershipRepository spaceMembers;
    @Autowired TeamMembershipRepository teamMembers;
    @Autowired TaskRepository tasks;
    @Autowired TaskAssignmentRepository assignments;
    @MockitoBean Clock clock;
    @Autowired TaskService taskService;
    @Autowired TaskCommentService comments;
    @Autowired DeliverableService deliverables;
    @Autowired AnnouncementService announcements;
    @Autowired AssistantEvents events;
    @Autowired AssistantEventPublisher publisher;
    @Autowired PlatformTransactionManager transactionManager;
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
        var space = spaces.createSpace(manager, "Assistant", null, NOW.minusDays(30), NOW.plusDays(30));
        spaceId = space.getId();
        spaces.updateTeamBuildingPeriod(manager, spaceId, NOW.minusDays(1), NOW.plusDays(1), 0L);
        for (UUID id : List.of(leader, colleague, unassigned)) {
            spaceMembers.save(new SpaceMembership(spaceId, id, SpaceMemberRole.USER, NOW.minusDays(1)));
        }
        teamId = teams.createTeam(leader, spaceId, "첫 팀").id();
        teamMembers.save(new TeamMembership(teamId, spaceId, colleague, TeamMembershipStatus.APPROVED, NOW));
    }

    @Test @DisplayName("작업 생성·상태·댓글·자료·공지를 대상별로 묶고 관리자에게 댓글 파생 정보를 제공하지 않는다")
    void groupedBusinessChangesAndCommentPrivacy() throws Exception {
        long id = createdTask();
        publisher.publishCommittedEvents();
        acknowledge(manager, briefing(manager).path("briefingToken").asString());
        acknowledge(leader, briefing(leader).path("briefingToken").asString());
        taskService.updateTask(leader, id, new UpdateTaskRequest(0L, null, null, null, null, null, TaskStatus.IN_PROGRESS, null));
        taskService.updateTask(leader, id, new UpdateTaskRequest(1L, null, null, null, null, null, TaskStatus.TODO, null));
        advance(1);
        comments.create(colleague, id, new CreateTaskCommentRequest("확인 부탁드립니다"));
        var material = deliverables.create(leader, teamId, new CreateDeliverableRequest(null, "자료", null, "본문"));
        var notice = announcements.create(manager, spaceId, json.treeToValue(json.readTree("{\"title\":\"공지\",\"content\":\"안내\"}"), CreateAnnouncementRequest.class));
        publisher.publishCommittedEvents();
        var member = briefing(leader);
        assertThat(member.path("changes").path("totalCount").asLong()).isEqualTo(3);
        var task = find(member.path("changes").path("items"), "TASK", id);
        assertThat(task.path("changeTypes").toString()).contains("STATUS_CHANGED", "COMMENT_ADDED");
        assertThat(task.path("fromStatus").asString()).isEqualTo("TODO");
        assertThat(task.path("toStatus").asString()).isEqualTo("TODO");
        assertThat(task.path("newCommentCount").asLong()).isEqualTo(1);
        assertThat(task.path("actors").size()).isEqualTo(2);
        var managed = briefing(manager);
        var managedTask = find(managed.path("changes").path("items"), "TASK", id);
        assertThat(managedTask.has("newCommentCount")).isFalse();
        assertThat(managedTask.path("actors").size()).isEqualTo(1);
        assertThat(managedTask.path("actors").get(0).path("userId").asString()).isEqualTo(leader.toString());
        assertThat(managedTask.path("lastChangedAt").asString()).isEqualTo(NOW.toString() + ":00");
        assertThat(managed.toString()).doesNotContain("COMMENT_ADDED", "확인 부탁드립니다");
        acknowledge(manager, managed.path("briefingToken").asString());
        advance(2);
        comments.create(colleague, id, new CreateTaskCommentRequest("댓글만 추가"));
        publisher.publishCommittedEvents();
        assertThat(briefing(manager).path("changes").path("totalCount").asLong()).isZero();
        announcements.update(manager, spaceId, notice.id(), new UpdateAnnouncementRequest(0L, "공지", "안내", false));
        publisher.publishCommittedEvents();
        assertThat(briefing(manager).path("changes").path("totalCount").asLong()).isZero();
    }

    @Test @DisplayName("전체 변경 페이지는 브리핑 구간에 고정되며 새 변경은 다음 브리핑에 남고 삭제 대상은 제외한다")
    void fixedPagesAndDeletion() throws Exception {
        for (int i=0; i<8; i++) createdTask();
        publisher.publishCommittedEvents();
        var initial = briefing(leader);
        String token = initial.path("briefingToken").asString();
        assertThat(initial.path("changes").path("items").size()).isEqualTo(5);
        var page = changePage(leader, token, null, 3);
        String cursor = page.path("nextCursor").asString();
        long newId = createdTask();
        publisher.publishCommittedEvents();
        var next = changePage(leader, token, cursor, 100);
        assertThat(next.path("totalCount").asLong()).isEqualTo(8);
        assertThat(next.path("items").size()).isEqualTo(5);
        assertThat(next.toString()).doesNotContain("\"targetId\":" + newId + ",");
        String anotherToken = briefing(leader).path("briefingToken").asString();
        mvc.perform(request(leader, "changes").param("briefingToken", anotherToken).param("cursor", cursor))
                .andExpect(status().isBadRequest());
        long removed = next.path("items").get(0).path("targetId").asLong();
        jdbc.update("DELETE FROM tasks WHERE id=?", removed);
        assertThat(changePage(leader, token, null, 100).path("totalCount").asLong()).isEqualTo(7);
        acknowledge(leader, token);
        assertThat(briefing(leader).path("changes").path("items").get(0).path("targetId").asLong()).isEqualTo(newId);
    }

    @Test @DisplayName("확인 순서가 역전돼도 기준이 후퇴하지 않으며 MY·TEAM의 변경 확인 기록을 공유한다")
    void monotonicAcknowledgementAndScopes() throws Exception {
        createdTask();
        publisher.publishCommittedEvents();
        String old = briefing(leader).path("briefingToken").asString();
        advance(10);
        createdTask();
        publisher.publishCommittedEvents();
        String newer = read(request(leader, "briefing").param("scope", "TEAM")).path("briefingToken").asString();
        var saved = acknowledge(leader, newer);
        assertThat(saved.path("scope").asString()).isEqualTo("TEAM");
        assertThat(acknowledge(leader, old).path("acknowledgedThroughAt")).isEqualTo(saved.path("acknowledgedThroughAt"));
        assertThat(acknowledge(leader, newer).path("acknowledgedThroughAt")).isEqualTo(saved.path("acknowledgedThroughAt"));
        assertThat(briefing(leader).path("changes").path("totalCount").asLong()).isZero();
        assertThat(briefing(leader).path("isFirstVisit").asBoolean()).isFalse();
        assertThat(briefing(manager).path("isFirstVisit").asBoolean()).isTrue();
    }

    @Test @DisplayName("발생 시각이 과거인 늦은 커밋은 앞선 확인 기준에 삼켜지지 않고 다음 브리핑에 나타난다")
    void lateCommitIsNotSkipped() throws Exception {
        long id = task("늦은 작업", "TODO", NOW.plusDays(2), 1, Map.of(leader,100));
        var recorded = new CountDownLatch(1);
        var commit = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var pending = executor.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                events.teamChange(leader, teamId, "TASK", id, "늦은 작업", "CREATED", null, null, null, NOW.minusHours(1));
                recorded.countDown();
                try { if (!commit.await(10, TimeUnit.SECONDS)) throw new AssertionError("커밋 대기 시간 초과"); }
                catch (InterruptedException failure) { throw new IllegalStateException(failure); }
            }));
            assertThat(recorded.await(5, TimeUnit.SECONDS)).isTrue();
            createdTask();
            publisher.publishCommittedEvents();
            var before = briefing(leader);
            assertThat(before.toString()).doesNotContain("늦은 작업");
            acknowledge(leader, before.path("briefingToken").asString());
            commit.countDown();
            pending.get(5, TimeUnit.SECONDS);
        } finally { commit.countDown(); }
        publisher.publishCommittedEvents();
        assertThat(briefing(leader).path("changes").path("items").get(0).path("title").asString()).isEqualTo("늦은 작업");
    }

    @Test @DisplayName("첫 방문은 7일이고 팀 미소속은 공지만 보며 토큰은 사용자·스페이스·만료에 연결한다")
    void firstVisitUnassignedAndTokenContracts() throws Exception {
        createdTask();
        var notice = announcements.create(manager, spaceId, json.treeToValue(json.readTree("{\"title\":\"새 공지\",\"content\":\"안내\"}"), CreateAnnouncementRequest.class));
        new TransactionTemplate(transactionManager).executeWithoutResult(tx ->
                events.announcement(manager, spaceId, notice.id(), "오래된 공지", "UPDATED", NOW.minusDays(8)));
        publisher.publishCommittedEvents();
        var first = briefing(unassigned);
        assertThat(first.path("scope").asString()).isEqualTo("SPACE");
        assertThat(first.path("badgeCount").asLong()).isZero();
        assertThat(first.path("changes").path("totalCount").asLong()).isEqualTo(1);
        assertThat(first.path("changes").path("items").get(0).path("title").asString()).isEqualTo("새 공지");
        String token = first.path("briefingToken").asString();
        mvc.perform(request(leader, "changes").param("briefingToken", token)).andExpect(status().isForbidden());
        mvc.perform(post("/api/spaces/{id}/assistant/acknowledgements", spaceId)
                        .with(authentication(UsernamePasswordAuthenticationToken.authenticated(unassigned.toString(), null, List.of())))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("briefingToken", token))))
                .andExpect(status().isForbidden());
        advance(15 * 60);
        mvc.perform(request(unassigned, "changes").param("briefingToken", token)).andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("ASSISTANT_BRIEFING_EXPIRED"));
    }

    @Test @DisplayName("팀 범위의 확인할 작업과 본인 배지를 구분하고 미제출 평가는 마감 전 24시간에만 제공한다")
    void attentionAndPendingEvaluations() throws Exception {
        task("나 지연", "TODO", NOW.minusSeconds(1), 1, Map.of(leader,100));
        task("동료 지연", "TODO", NOW.minusHours(1), 1, Map.of(colleague,100));
        task("나 임박", "TODO", NOW.plusHours(24), 1, Map.of(leader,100));
        long round = jdbc.queryForObject("""
                INSERT INTO evaluation_rounds(space_id,type,status,opens_at,closes_at,opened_at)
                VALUES (?,'MID','OPEN',?,?,?) RETURNING id
                """, Long.class, spaceId, NOW.minusHours(1), NOW.plusHours(2), NOW.minusHours(1));
        jdbc.update("INSERT INTO evaluation_round_participants(round_id,user_id,team_id) VALUES (?,?,?)", round, leader, teamId);
        var result = read(request(leader, "briefing").param("scope", "TEAM"));
        assertThat(result.path("attention").path("overdueTaskCount").asLong()).isEqualTo(2);
        assertThat(result.path("badgeCount").asLong()).isEqualTo(3);
        assertThat(result.path("attention").path("pendingEvaluations").get(0).path("roundId").asLong()).isEqualTo(round);
        var managed = briefing(manager);
        assertThat(managed.path("badgeCount").asLong()).isEqualTo(1);
        assertThat(managed.path("attention").path("pendingEvaluations").size()).isZero();
        acknowledge(leader, result.path("briefingToken").asString());
        assertThat(briefing(leader).path("badgeCount").asLong()).isEqualTo(3);
        advance(2*60*60);
        assertThat(briefing(leader).path("attention").path("pendingEvaluations").size()).isZero();
    }

    @Test @DisplayName("팀 가입으로 범위가 바뀌거나 조회 자격을 잃으면 기존 브리핑을 사용할 수 없다")
    void currentPermissionAndScopeContract() throws Exception {
        String noticeToken = briefing(unassigned).path("briefingToken").asString();
        teamMembers.save(new TeamMembership(teamId, spaceId, unassigned, TeamMembershipStatus.APPROVED, NOW));
        mvc.perform(request(unassigned, "changes").param("briefingToken", noticeToken))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ASSISTANT_BRIEFING_SCOPE_MISMATCH"));
        String memberToken = briefing(leader).path("briefingToken").asString();
        jdbc.update("DELETE FROM team_memberships WHERE team_id=? AND user_id=?", teamId, leader);
        mvc.perform(request(leader, "changes").param("briefingToken", memberToken)).andExpect(status().isForbidden());
        String managerToken = briefing(manager).path("briefingToken").asString();
        jdbc.update("UPDATE space_memberships SET role='USER' WHERE space_id=? AND user_id=?", spaceId, manager);
        mvc.perform(request(manager, "changes").param("briefingToken", managerToken)).andExpect(status().isForbidden());
    }

    @Test @DisplayName("취소된 변경은 공개하지 않으며 삭제된 댓글은 새 댓글 건수와 변경자에서 제외한다")
    void rollbackAndDeletedComments() throws Exception {
        long id = createdTask();
        publisher.publishCommittedEvents();
        acknowledge(leader, briefing(leader).path("briefingToken").asString());
        new TransactionTemplate(transactionManager).executeWithoutResult(transaction -> {
            events.teamChange(colleague, teamId, "TASK", id, "롤백 대상", "STATUS_CHANGED", "TODO", "IN_PROGRESS", null, NOW);
            transaction.setRollbackOnly();
        });
        var comment = comments.create(colleague, id, new CreateTaskCommentRequest("삭제 예정"));
        comments.delete(colleague, comment.id());
        publisher.publishCommittedEvents();
        assertThat(briefing(leader).path("changes").path("totalCount").asLong()).isZero();
    }

    private long createdTask() {
        return taskService.createTask(leader, teamId, new CreateTaskRequest("생성 작업", "수행할 내용", 1, NOW, NOW.plusDays(2),
                List.of(new TaskAssigneeRequest(leader,100)))).id();
    }

    private void advance(long seconds) {
        when(clock.instant()).thenReturn(NOW.plusSeconds(seconds).atZone(ZoneId.of("Asia/Seoul")).toInstant());
    }

    private JsonNode briefing(UUID user) throws Exception { return read(request(user, "briefing")); }

    private JsonNode acknowledge(UUID user, String token) throws Exception {
        return read(post("/api/spaces/{id}/assistant/acknowledgements", spaceId)
                .with(authentication(UsernamePasswordAuthenticationToken.authenticated(user.toString(), null, List.of())))
                .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("briefingToken",token))));
    }

    private JsonNode changePage(UUID user, String token, String cursor, int size) throws Exception {
        var request = request(user, "changes").param("briefingToken",token).param("size",String.valueOf(size));
        if(cursor != null) request.param("cursor",cursor);
        return read(request);
    }

    private JsonNode find(JsonNode items, String type, long id) {
        for(var item : items) if(item.path("targetType").asString().equals(type) && item.path("targetId").asLong()==id) return item;
        throw new AssertionError("변경 항목을 찾을 수 없습니다.");
    }

    private long task(String title, String status, LocalDateTime dueAt, int weight, Map<UUID, Integer> allocation) {
        var task = tasks.saveAndFlush(new Task(teamId, title, "계약 확인 자료", weight, NOW.minusDays(3), dueAt, NOW.minusDays(3)));
        assignments.saveAllAndFlush(allocation.entrySet().stream()
                .map(entry -> new TaskAssignment(task.getId(), entry.getKey(), entry.getValue())).toList());
        jdbc.update("UPDATE tasks SET status=?,completed_at=? WHERE id=?", status, status.equals("DONE") ? NOW : null, task.getId());
        return task.getId();
    }

    private UUID user(String name) {
        String subject = UUID.randomUUID().toString();
        return auth.login(new GoogleIdentity(subject, subject + "@example.invalid", name)).id();
    }

    private MockHttpServletRequestBuilder request(UUID id, String endpoint) {
        return get("/api/spaces/{id}/assistant/" + endpoint, spaceId)
                .with(authentication(UsernamePasswordAuthenticationToken.authenticated(id.toString(), null, List.of())));
    }

    private JsonNode read(MockHttpServletRequestBuilder request) throws Exception {
        return json.readTree(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }
}
