package com.fairplay.report;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.notification.NotificationFilter;
import com.fairplay.notification.NotificationService;
import com.fairplay.notification.NotificationType;
import com.fairplay.notification.NotificationWorker;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.entity.DeliverableCategory;
import com.fairplay.deliverable.service.DeliverableService;
import com.fairplay.evaluation.dto.PeerScores;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.request.SavePeerResponseRequest;
import com.fairplay.evaluation.dto.response.EvaluationRoundResponse;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.service.EvaluationRoundClosingWorker;
import com.fairplay.evaluation.service.EvaluationRoundService;
import com.fairplay.evaluation.service.PeerEvaluationService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskContributionRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.service.TaskService;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class ReportIntegrationTest extends PostgresIntegrationTest {
    private static final LocalDateTime NOW = LocalDateTime.parse("2026-10-03T21:00:00");
    private static final String PRIVATE_REASON = "개별 평가 사유 원문은 리포트에 복사하지 않습니다.";
    private static final String PRIVATE_CONTRIBUTION = "담당자가 작성한 개인 수행 설명 원문입니다.";

    @TestConfiguration
    static class TimeConfiguration {
        @Bean @Primary MutableClock reportClock() { return new MutableClock(); }
    }

    @Autowired MockMvc mvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired MutableClock clock;
    @Autowired AuthService auth;
    @Autowired SpaceService spaces;
    @Autowired TeamService teams;
    @Autowired TaskService tasks;
    @Autowired DeliverableService deliverables;
    @Autowired EvaluationRoundService rounds;
    @Autowired PeerEvaluationService peers;
    @Autowired EvaluationRoundClosingWorker closingWorker;
    @Autowired SpaceMembershipRepository spaceMembers;
    @Autowired TeamMembershipRepository teamMembers;
    @Autowired PlatformTransactionManager transactions;
    @Autowired NotificationService notifications;
    @Autowired NotificationWorker notificationWorker;

    private record Fixture(String prefix, UUID manager, Long spaceId, Long teamId, List<UUID> members) {
        UUID leader() { return members.get(0); }
    }
    private record ReadyTask(Long taskId, UUID assignee) { }
    private record EvaluationRounds(EvaluationRoundResponse mid, EvaluationRoundResponse finalRound) { }

    @BeforeEach void resetTime() { clock.set(NOW); }

    @Test @DisplayName("기여 근거는 공개 전 관리자와 공개 후 본인에게만 제공하고 다른 대상과 스페이스 조회를 차단한다")
    void evidenceAccessContract() throws Exception {
        Fixture fixture = fixture("evidence-access", 3);
        Fixture differentSpace = fixture("evidence-other-space", 2);
        UUID owner = fixture.leader(), other = fixture.members().get(1);
        completeTask(fixture, 5, Map.of(owner, 60, other, 40));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        String evidencePath = path(fixture.teamId()) + "/evidence";
        mvc.perform(get(evidencePath)).andExpect(status().isUnauthorized());
        mvc.perform(get(evidencePath).with(as(fixture.manager()))).andExpect(status().isNotFound());
        JsonNode report = generate(fixture);
        mvc.perform(get(evidencePath).param("userId", owner.toString()).with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.userId").value(owner.toString()));
        mvc.perform(get(evidencePath).with(as(owner))).andExpect(status().isNotFound());
        mvc.perform(get(evidencePath).param("userId", other.toString()).with(as(owner))).andExpect(status().isForbidden());
        mvc.perform(get(evidencePath).param("userId", "invalid").with(as(fixture.manager()))).andExpect(status().isBadRequest());
        mvc.perform(get(evidencePath).param("userId", UUID.randomUUID().toString()).with(as(fixture.manager())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("REPORT_MEMBER_NOT_FOUND"));
        UUID outsider = user("evidence-outsider");
        mvc.perform(get(evidencePath).with(as(outsider))).andExpect(status().isForbidden());
        mvc.perform(get(evidencePath).param("userId", owner.toString()).with(as(differentSpace.manager())))
                .andExpect(status().isForbidden());
        publish(fixture, report.get("id").asLong());
        JsonNode response = json(mvc.perform(get(evidencePath).with(as(owner))).andExpect(status().isOk()).andReturn());
        assertDecimal(response.get("workSummary").get("memberUnits"), "3.00");
        assertDecimal(response.get("workSummary").get("teamUnits"), "5.00");
        assertThat(response.get("details")).isEqualTo(member(report, owner).get("details"));
        assertThat(response.toString()).doesNotContain(PRIVATE_REASON, "midScoreTotal", "finalScoreTotal", "evaluatorId");
        mvc.perform(get(evidencePath).param("userId", other.toString()).with(as(owner))).andExpect(status().isForbidden());
        jdbc.update("DELETE FROM team_memberships WHERE team_id=? AND user_id=?", fixture.teamId(), other);
        mvc.perform(get(evidencePath).with(as(other))).andExpect(status().isForbidden());
    }

    @Test @DisplayName("현재 작업과 산출물이 바뀌어도 확정 작업량과 배분은 유지하고 현재 설명과 자료 요약만 구분해 제공한다")
    void evidenceUsesSnapshotAndCurrentSummaries() throws Exception {
        Fixture fixture = fixture("evidence-snapshot", 2);
        ReadyTask completed = completeTask(fixture, 5, Map.of(fixture.leader(), 60, fixture.members().get(1), 40));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        JsonNode report = generate(fixture);
        String snapshot = jdbc.queryForObject("SELECT snapshot_json::text FROM contribution_reports WHERE team_id=?", String.class, fixture.teamId());
        jdbc.update("UPDATE tasks SET title='현재 작업명', weight=8, version=version+1 WHERE id=?", completed.taskId());
        jdbc.update("UPDATE task_assignments SET allocation_percent=50, contribution_description='현재 수행 설명으로 변경했습니다.' WHERE task_id=? AND user_id=?", completed.taskId(), fixture.leader());
        jdbc.update("UPDATE deliverables SET title='현재 산출물', version=version+1 WHERE task_id=?", completed.taskId());
        JsonNode response = json(mvc.perform(get(path(fixture.teamId()) + "/evidence").param("userId", fixture.leader().toString())
                .with(as(fixture.manager()))).andExpect(status().isOk()).andReturn());
        JsonNode task = response.get("tasks").get(0);
        assertThat(task.get("weightAtCutoff").asInt()).isEqualTo(5);
        assertThat(task.get("allocationAtCutoff").asInt()).isEqualTo(60);
        assertDecimal(task.get("assignedUnits"), "3.00");
        assertThat(task.get("current").get("title").asText()).isEqualTo("현재 작업명");
        assertThat(task.get("current").get("contributionDescription").asText()).isEqualTo("현재 수행 설명으로 변경했습니다.");
        assertThat(task.get("current").get("materials").get(0).get("title").asText()).isEqualTo("현재 산출물");
        assertThat(task.get("current").get("materials").get(0).has("text")).isFalse();
        assertThat(response.get("details")).isEqualTo(member(report, fixture.leader()).get("details"));
        assertThat(jdbc.queryForObject("SELECT snapshot_json::text FROM contribution_reports WHERE team_id=?", String.class, fixture.teamId())).isEqualTo(snapshot);
    }

    @Test @DisplayName("현재 작업이 없어도 계산에 반영된 작업과 확정값을 제거하지 않는다")
    void evidenceKeepsMissingCurrentTask() throws Exception {
        Fixture fixture = fixture("evidence-missing", 2);
        ReadyTask completed = completeTask(fixture, 3, Map.of(fixture.leader(), 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        generate(fixture);
        jdbc.update("UPDATE deliverables SET task_id=NULL WHERE task_id=?", completed.taskId());
        jdbc.update("DELETE FROM task_assignments WHERE task_id=?", completed.taskId());
        jdbc.update("DELETE FROM tasks WHERE id=?", completed.taskId());
        mvc.perform(get(path(fixture.teamId()) + "/evidence").param("userId", fixture.leader().toString()).with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tasks[0].taskId").value(completed.taskId()))
                .andExpect(jsonPath("$.tasks[0].current.availability").value("MISSING"))
                .andExpect(jsonPath("$.tasks[0].current.materials").isEmpty())
                .andExpect(jsonPath("$.workSummary.memberUnits").value(3));
    }

    @Test @DisplayName("반영된 완료 작업이 없는 팀원도 평가 기여율과 빈 작업 목록을 확인한다")
    void evidenceForMemberWithoutCompletedTasks() throws Exception {
        Fixture fixture = fixture("evidence-zero", 3);
        completeTask(fixture, 3, Map.of(fixture.leader(), 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        JsonNode report = generate(fixture);
        publish(fixture, report.get("id").asLong());
        mvc.perform(get(path(fixture.teamId()) + "/evidence").with(as(fixture.members().get(2))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tasks").isEmpty())
                .andExpect(jsonPath("$.workSummary.memberUnits").value(0))
                .andExpect(jsonPath("$.workSummary.taskRatioPercent").value(0));
    }

    @Test @DisplayName("팀 리포트를 한 번 생성해 관리자 산정 요약과 공개 후 팀원의 본인 내역을 제공한다")
    void generatesPublishesAndLimitsDetailsByViewer() throws Exception {
        Fixture fixture = fixture("main", 3);
        UUID first = fixture.members().get(0), second = fixture.members().get(1), third = fixture.members().get(2);
        completeTask(fixture, 5, Map.of(first, 60, second, 40));
        EvaluationRounds evaluation = finishRounds(fixture,
                Map.of(first, new PeerScores(5, 4, 3, 4), second, new PeerScores(3, 2, 4, 3), third, score(3)),
                Map.of(first, score(5), second, score(4), third, score(1)));
        mvc.perform(get(path(fixture.teamId())).with(as(fixture.manager()))).andExpect(status().isOk()).andExpect(content().string("null"));

        JsonNode generated = generate(fixture);

        assertThat(generated.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder(
                "id", "teamId", "status", "cutoffAt", "totalPercent", "createdAt", "publishedAt", "members", "myDetails", "weights");
        assertThat(generated.get("weights")).isEqualTo(jsonMapper.readTree("{\"taskPercent\":70,\"midPercent\":10,\"finalPercent\":20}"));
        assertThat(generated.get("status").asText()).isEqualTo("UNPUBLISHED");
        assertThat(generated.get("publishedAt").isNull()).isTrue();
        assertThat(generated.get("myDetails").isNull()).isTrue();
        assertThat(LocalDateTime.parse(generated.get("cutoffAt").asText()).toInstant(ZoneOffset.ofHours(9))).isEqualTo(evaluation.finalRound().closesAt().toInstant(ZoneOffset.ofHours(9)));
        assertDecimal(member(generated, first).get("contributionPercent"), "56.0");
        assertDecimal(member(generated, second).get("contributionPercent"), "39.0");
        assertDecimal(member(generated, third).get("contributionPercent"), "5.0");
        JsonNode details = member(generated, first).get("details");
        assertDecimal(details.get("taskRatioPercent"), "60.0000");
        assertDecimal(details.get("midRatioPercent"), "40.0000");
        assertDecimal(details.get("finalRatioPercent"), "50.0000");
        assertDecimal(details.get("taskContributionPercent"), "42.0000");
        assertDecimal(details.get("midContributionPercent"), "4.0000");
        assertDecimal(details.get("finalContributionPercent"), "10.0000");
        assertDecimal(member(generated, third).get("details").get("taskRatioPercent"), "0.0000");
        for (UUID userId : fixture.members()) mvc.perform(get(path(fixture.teamId())).with(as(userId)))
                .andExpect(status().isOk()).andExpect(content().string("null"));

        String snapshot = jdbc.queryForObject("SELECT snapshot_json::text FROM contribution_reports WHERE team_id=?", String.class, fixture.teamId());
        assertThat(snapshot).doesNotContain(PRIVATE_REASON, PRIVATE_CONTRIBUTION, "evaluatorId", "reason", "text");
        auth.login(new GoogleIdentity(fixture.prefix() + "-member0", "changed@example.com", "변경된 표시 이름"));
        clock.set(clock.now().plusMinutes(1));
        JsonNode reused = json(mvc.perform(post(path(fixture.teamId())).with(as(fixture.manager())).with(csrf().asHeader()))
                .andExpect(status().isOk()).andReturn());
        assertThat(reused).isEqualTo(generated);

        JsonNode published = publish(fixture, generated.get("id").asLong());
        notificationWorker.deliverPending();
        for (UUID userId : fixture.members()) {
            assertThat(notifications.list(userId, NotificationFilter.ALL, false, 100, null).items())
                    .filteredOn(item -> item.type() == NotificationType.CONTRIBUTION_REPORT_PUBLISHED)
                    .singleElement().satisfies(item -> {
                        assertThat(item.target().id()).isEqualTo(generated.get("id").asLong());
                        assertThat(item.accessible()).isTrue();
                    });
        }
        assertThat(published.get("status").asText()).isEqualTo("PUBLISHED");
        assertThat(member(published, first).get("name").asText()).isEqualTo(fixture.prefix() + "-member0");
        assertThat(published.get("publishedAt").isTextual()).isTrue();
        for (UUID userId : fixture.members()) {
            JsonNode viewed = json(mvc.perform(get(path(fixture.teamId())).with(as(userId))).andExpect(status().isOk()).andReturn());
            assertThat(viewed.get("members")).allSatisfy(row -> {
                assertThat(row.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder("userId", "name", "contributionPercent");
            });
            assertThat(viewed.get("myDetails")).isEqualTo(member(published, userId).get("details"));
            assertThat(viewed.toString()).doesNotContain(PRIVATE_REASON, PRIVATE_CONTRIBUTION, "evaluatorId", "scores");
        }
        clock.set(clock.now().plusDays(1));
        assertThat(publish(fixture, generated.get("id").asLong())).isEqualTo(published);
        notificationWorker.deliverPending();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM personal_notifications WHERE type='CONTRIBUTION_REPORT_PUBLISHED'",
                Integer.class)).isEqualTo(fixture.members().size());
        assertThat(json(mvc.perform(post(path(fixture.teamId())).with(as(fixture.manager())).with(csrf().asHeader()))
                .andExpect(status().isOk()).andReturn())).isEqualTo(published);
        assertThat(jdbc.queryForObject("SELECT snapshot_json::text FROM contribution_reports WHERE team_id=?", String.class, fixture.teamId())).isEqualTo(snapshot);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM activity_logs WHERE target_type='CONTRIBUTION_REPORT'", Integer.class)).isEqualTo(2);
    }

    @Test @DisplayName("리포트 생성과 공개 결과가 대시보드의 동일 팀 ID·상태에 반영된다")
    void connectsReportLifecycleToManagerDashboard() throws Exception {
        // given
        Fixture fixture = fixture("dashboard", 2);
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        String endpoint = "/api/spaces/" + fixture.spaceId() + "/manager-dashboard";
        JsonNode before = json(mvc.perform(get(endpoint).with(as(fixture.manager()))).andExpect(status().isOk()).andReturn());
        assertThat(before.get("teams").get(0).get("reportId").isNull()).isTrue();
        assertThat(before.get("teams").get(0).get("reportStatus").isNull()).isTrue();

        // when / then
        JsonNode generated = generate(fixture);
        JsonNode unpublished = json(mvc.perform(get(endpoint).with(as(fixture.manager()))).andExpect(status().isOk()).andReturn());
        assertThat(unpublished.get("teams").get(0).get("reportId")).isEqualTo(generated.get("id"));
        assertThat(unpublished.get("teams").get(0).get("reportStatus")).isEqualTo(generated.get("status"));
        JsonNode published = publish(fixture, generated.get("id").asLong());
        for (String suffix : List.of("", "?teamId=" + fixture.teamId())) {
            JsonNode result = json(mvc.perform(get(endpoint + suffix).with(as(fixture.manager()))).andExpect(status().isOk()).andReturn());
            assertThat(result.get("teams").get(0).get("reportId")).isEqualTo(published.get("id"));
            assertThat(result.get("teams").get(0).get("reportStatus")).isEqualTo(published.get("status"));
        }
    }

    @Test @DisplayName("리포트 생성·조회·공개는 추가 본문·쿼리를 무시하고 경로·세션·서버 계산 결과를 사용한다")
    void ignoresExtraInputWithoutChangingReportTargetOrScope() throws Exception {
        Fixture fixture = fixture("extra-input", 2);
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        String query = "?teamId=99999999&reportId=99999999&userId=" + fixture.leader() + "&expectedVersion=invalid";
        String body = "{\"taskPercent\":70,\"midPercent\":10,\"finalPercent\":20,\"teamId\":99999999,\"reportId\":99999999,\"status\":\"PUBLISHED\",\"members\":[]}";

        JsonNode generated = json(mvc.perform(post(path(fixture.teamId()) + query).with(as(fixture.manager()))
                        .with(csrf().asHeader()).contentType("application/json").content(body))
                .andExpect(status().isCreated()).andReturn());

        assertThat(generated.get("teamId").asLong()).isEqualTo(fixture.teamId());
        assertThat(generated.get("status").asText()).isEqualTo("UNPUBLISHED");
        assertThat(generated.get("members")).hasSize(2);
        assertDecimal(generated.get("totalPercent"), "100.0");
        mvc.perform(get(path(fixture.teamId()) + query).with(as(fixture.leader())).content(body))
                .andExpect(status().isOk()).andExpect(content().string("null"));
        assertThat(json(mvc.perform(get(path(fixture.teamId()) + query).with(as(fixture.manager())).content(body))
                .andExpect(status().isOk()).andReturn())).isEqualTo(generated);
        mvc.perform(post(publishPath(generated.get("id").asLong()) + query).with(as(fixture.leader()))
                        .with(csrf().asHeader()).content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));

        JsonNode published = json(mvc.perform(post(publishPath(generated.get("id").asLong()) + query)
                        .with(as(fixture.manager())).with(csrf().asHeader()).contentType("application/json").content("ignored payload"))
                .andExpect(status().isOk()).andReturn());

        assertThat(published.get("id")).isEqualTo(generated.get("id"));
        assertThat(published.get("status").asText()).isEqualTo("PUBLISHED");
        JsonNode viewed = json(mvc.perform(get(path(fixture.teamId()) + query).with(as(fixture.leader())).content(body))
                .andExpect(status().isOk()).andReturn());
        assertThat(viewed.get("members")).allSatisfy(row ->
                assertThat(row.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder("userId", "name", "contributionPercent"));
        assertThat(viewed.get("myDetails")).isEqualTo(member(published, fixture.leader()).get("details"));
    }

    @Test @DisplayName("세션·CSRF·식별자를 검사하고 팀원·다른 팀·다른 스페이스 관리자의 변경을 차단한다")
    void enforcesAccessAndRequestContracts() throws Exception {
        Fixture fixture = fixture("access", 2);
        UUID outsider = user("outsider");
        UUID otherManager = user("other-manager");
        spaces.createSpace(otherManager, "다른 스페이스", null, NOW, NOW.plusDays(10));
        mvc.perform(get(path(fixture.teamId()))).andExpect(status().isUnauthorized());
        mvc.perform(post(path(fixture.teamId())).with(as(fixture.manager()))).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
        for (UUID actor : List.of(fixture.leader(), outsider, otherManager)) {
            mvc.perform(post(path(fixture.teamId())).with(as(actor)).with(csrf().asHeader()))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        for (UUID actor : List.of(outsider, otherManager)) mvc.perform(get(path(fixture.teamId())).with(as(actor)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        for (String id : List.of("0", "-1", "invalid")) {
            mvc.perform(get("/api/teams/" + id + "/report").with(as(fixture.manager()))).andExpect(status().isBadRequest());
            mvc.perform(post("/api/reports/" + id + "/publish").with(as(fixture.manager())).with(csrf().asHeader())).andExpect(status().isBadRequest());
        }
        mvc.perform(get(path(Long.MAX_VALUE)).with(as(fixture.manager()))).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
        mvc.perform(post("/api/reports/" + Long.MAX_VALUE + "/publish").with(as(fixture.manager())).with(csrf().asHeader()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("REPORT_NOT_FOUND"));
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        JsonNode report = generate(fixture);
        for (UUID actor : List.of(fixture.leader(), outsider, otherManager)) {
            mvc.perform(post(publishPath(report.get("id").asLong())).with(as(actor)).with(csrf().asHeader()))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        assertThat(jdbc.queryForObject("SELECT status FROM contribution_reports WHERE team_id=?", String.class, fixture.teamId())).isEqualTo("UNPUBLISHED");
    }

    @Test @DisplayName("MID·FINAL 회차가 없거나 아직 DB에 마감되지 않으면 리포트를 만들지 않는다")
    void requiresStoredClosedRounds() throws Exception {
        Fixture fixture = fixture("rounds", 2);
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        expectGenerationError(fixture, "REPORT_INPUT_INCOMPLETE");
        EvaluationRounds evaluation = openRounds(fixture, uniformScores(fixture, 3));
        submit(fixture, evaluation.finalRound(), uniformScores(fixture, 3), fixture.members());
        expectGenerationError(fixture, "REPORT_INPUT_INCOMPLETE");
        clock.set(evaluation.finalRound().closesAt());
        mvc.perform(get("/api/spaces/" + fixture.spaceId() + "/evaluation-rounds").with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[1].status").value("CLOSED"));
        expectGenerationError(fixture, "REPORT_INPUT_INCOMPLETE");
        assertThat(jdbc.queryForObject("SELECT status FROM evaluation_rounds WHERE id=?", String.class, evaluation.finalRound().id())).isEqualTo("OPEN");
        closingWorker.closeExpiredRounds();
        generate(fixture);
    }

    @Test @DisplayName("해당 팀이 미제출이면 생성하지 않으며 다른 팀 미제출은 생성·공개를 막지 않는다")
    void separatesTeamSubmissionRequirements() throws Exception {
        Fixture fixture = fixture("submissions", 2);
        UUID otherLeader = user("other-leader"), otherMember = user("other-member");
        for (UUID userId : List.of(otherLeader, otherMember)) spaceMembers.save(new SpaceMembership(fixture.spaceId(), userId, SpaceMemberRole.USER));
        Long otherTeam = teams.createTeam(otherLeader, fixture.spaceId(), "다른 팀").id();
        teamMembers.save(new TeamMembership(otherTeam, fixture.spaceId(), otherMember, TeamMembershipStatus.APPROVED));
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        EvaluationRounds evaluation = openRounds(fixture, uniformScores(fixture, 3));
        submit(fixture, evaluation.finalRound(), uniformScores(fixture, 3), List.of(fixture.leader()));
        // 미제출자에게 저장된 응답이 있어도 최종 제출과 같게 취급하지 않는다.
        peers.saveResponse(fixture.members().get(1), evaluation.finalRound().id(), fixture.leader(), new SavePeerResponseRequest(score(3), null));
        clock.set(evaluation.finalRound().closesAt());
        closingWorker.closeExpiredRounds();
        expectGenerationError(fixture, "REPORT_INPUT_INCOMPLETE");

        // 다른 팀은 두 회차 모두 미제출인 상태로, 제출을 마친 팀의 공개 독립성을 검증한다.
        jdbc.update("UPDATE evaluation_round_participants SET submitted_at=? WHERE round_id=? AND team_id=? AND submitted_at IS NULL",
                evaluation.finalRound().closesAt().minusSeconds(1), evaluation.finalRound().id(), fixture.teamId());
        JsonNode report = generate(fixture);
        publish(fixture, report.get("id").asLong());
        mvc.perform(get(path(fixture.teamId())).with(as(otherLeader))).andExpect(status().isForbidden());
    }

    @Test @DisplayName("MID·FINAL 고정 구성원이 다르거나 고정 인원이 부족하면 결과를 저장하지 않는다")
    void rejectsInconsistentOrTooSmallFixedMembership() throws Exception {
        Fixture fixture = fixture("membership", 2);
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        EvaluationRounds evaluation = finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        UUID removed = fixture.members().get(1);
        jdbc.update("DELETE FROM evaluation_round_participants WHERE round_id=? AND user_id=?", evaluation.finalRound().id(), removed);
        expectGenerationError(fixture, "REPORT_INPUT_INCOMPLETE");
        jdbc.update("DELETE FROM evaluation_round_participants WHERE round_id=? AND user_id=?", evaluation.mid().id(), removed);
        expectGenerationError(fixture, "TEAM_TOO_SMALL");
    }

    @Test @DisplayName("완료 작업 원점수의 팀 합계가 0이면 균등배분하지 않고 계산 불가로 처리한다")
    void rejectsZeroTeamWork() throws Exception {
        Fixture fixture = fixture("empty-work", 2);
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        expectGenerationError(fixture, "REPORT_UNCALCULABLE");
    }

    @Test @DisplayName("완료 시각이 cutoff 이하인 DONE만 작업당 한 번 포함하고 진행·수정 중 작업은 제외한다")
    void limitsCompletedWorkToCutoff() throws Exception {
        Fixture fixture = fixture("cutoff", 3);
        ReadyTask before = completeTask(fixture, 1, Map.of(fixture.members().get(0), 100));
        ReadyTask exact = completeTask(fixture, 1, Map.of(fixture.members().get(1), 100));
        ReadyTask after = completeTask(fixture, 8, Map.of(fixture.members().get(2), 100));
        readyTask(fixture, 8, Map.of(fixture.members().get(2), 100));
        tasks.createTask(fixture.leader(), fixture.teamId(), new CreateTaskRequest("미착수", "설명", 8, (NOW.plusDays(5)).minusDays(1), NOW.plusDays(5),
                List.of(new TaskAssigneeRequest(fixture.members().get(2), 100))));
        EvaluationRounds evaluation = finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        jdbc.update("UPDATE tasks SET completed_at=? WHERE id=?", evaluation.finalRound().closesAt().minusSeconds(1), before.taskId());
        jdbc.update("UPDATE tasks SET completed_at=? WHERE id=?", evaluation.finalRound().closesAt(), exact.taskId());
        jdbc.update("UPDATE tasks SET completed_at=? WHERE id=?", evaluation.finalRound().closesAt().plusNanos(1000), after.taskId());

        JsonNode report = generate(fixture);

        assertDecimal(member(report, fixture.members().get(0)).get("contributionPercent"), "45.0");
        assertDecimal(member(report, fixture.members().get(1)).get("contributionPercent"), "45.0");
        assertDecimal(member(report, fixture.members().get(2)).get("contributionPercent"), "10.0");
        JsonNode snapshot = jsonMapper.readTree(jdbc.queryForObject("SELECT snapshot_json::text FROM contribution_reports WHERE team_id=?", String.class, fixture.teamId()));
        assertThat(snapshot.get("tasks")).hasSize(2);
    }

    @Test @DisplayName("평가자별로 다른 네 항목 점수를 같은 비중으로 합산해 MID·FINAL 비율을 계산한다")
    void aggregatesDifferentScoresFromEachEvaluator() throws Exception {
        // given
        Fixture fixture = fixture("different-evaluators", 3);
        UUID first = fixture.members().get(0), second = fixture.members().get(1), third = fixture.members().get(2);
        completeTask(fixture, 1, Map.of(first, 100));
        clock.set(NOW.plusHours(1));
        EvaluationRoundResponse mid = rounds.create(fixture.manager(), fixture.spaceId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, clock.now(), clock.now().plusHours(1)));
        EvaluationRoundResponse finalRound = rounds.create(fixture.manager(), fixture.spaceId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, mid.closesAt(), mid.closesAt().plusHours(1)));
        rounds.open(fixture.manager(), mid.id());
        submitByEvaluator(mid.id(), Map.of(
                first, Map.of(second, new PeerScores(4, 3, 2, 3), third, score(5)),
                second, Map.of(first, new PeerScores(5, 4, 3, 4), third, score(2)),
                third, Map.of(first, new PeerScores(1, 2, 3, 2), second, new PeerScores(2, 3, 4, 3))));
        clock.set(mid.closesAt());
        rounds.open(fixture.manager(), finalRound.id());
        submitByEvaluator(finalRound.id(), Map.of(
                first, Map.of(second, score(1), third, score(3)),
                second, Map.of(first, score(5), third, score(3)),
                third, Map.of(first, score(4), second, score(2))));
        clock.set(finalRound.closesAt());
        closingWorker.closeExpiredRounds();

        // when
        JsonNode report = generate(fixture);

        // then: MID 수신 합계는24:24:28, FINAL은36:12:24다.
        assertDecimal(member(report, first).get("details").get("midRatioPercent"), "31.5789");
        assertDecimal(member(report, second).get("details").get("midRatioPercent"), "31.5789");
        assertDecimal(member(report, third).get("details").get("midRatioPercent"), "36.8421");
        assertDecimal(member(report, first).get("details").get("finalRatioPercent"), "50.0000");
        assertDecimal(member(report, second).get("details").get("finalRatioPercent"), "16.6667");
        assertDecimal(member(report, third).get("details").get("finalRatioPercent"), "33.3333");
        assertDecimal(member(report, first).get("contributionPercent"), "83.2");
        assertDecimal(member(report, second).get("contributionPercent"), "6.5");
        assertDecimal(member(report, third).get("contributionPercent"), "10.3");
        assertSumAndDetails(report);
    }

    @Test @DisplayName("완료 후 수정·재완료한 작업은 최종 가중치로 한 번만 집계한다")
    void countsRecompletedTaskOnce() throws Exception {
        // given
        Fixture fixture = fixture("resubmitted", 2);
        UUID first = fixture.members().get(0), second = fixture.members().get(1);
        ReadyTask pending = readyTask(fixture, 1, Map.of(first, 100));
        changeStatus(first, pending.taskId(), TaskStatus.DONE);
        changeStatus(first, pending.taskId(), TaskStatus.REVISING);
        tasks.updateTask(first, pending.taskId(), new UpdateTaskRequest(tasks.getTask(first, pending.taskId()).task().version(),
                null, null, 3, null, null, null, null));
        changeStatus(first, pending.taskId(), TaskStatus.DONE);
        completeTask(fixture, 1, Map.of(second, 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));

        // when
        JsonNode report = generate(fixture);

        // then
        assertDecimal(member(report, first).get("details").get("taskRatioPercent"), "75.0000");
        assertDecimal(member(report, second).get("details").get("taskRatioPercent"), "25.0000");
        assertDecimal(member(report, first).get("contributionPercent"), "67.5");
        assertDecimal(member(report, second).get("contributionPercent"), "32.5");
        assertSumAndDetails(report);
    }

    @Test @DisplayName("최대 나머지부터 0.1%p를 배분하고 표시된 기여분과 보정값의 합을 일치시킨다")
    void allocatesByExactRemainder() throws Exception {
        Fixture fixture = fixture("remainder", 3);
        List<UUID> sorted = fixture.members().stream().sorted(Comparator.comparing(UUID::toString)).toList();
        for (UUID member : fixture.members()) completeTask(fixture, 1, Map.of(member, 100));
        finishRounds(fixture, Map.of(sorted.get(0), score(3), sorted.get(1), score(4), sorted.get(2), score(5)), uniformScores(fixture, 3));

        JsonNode report = generate(fixture);

        assertDecimal(member(report, sorted.get(0)).get("contributionPercent"), "32.5");
        assertDecimal(member(report, sorted.get(1)).get("contributionPercent"), "33.3");
        assertDecimal(member(report, sorted.get(2)).get("contributionPercent"), "34.2");
        assertSumAndDetails(report);
    }

    @Test @DisplayName("같은 나머지는 UUID 문자열 순으로 보정하고 구성원 배열도 같은 순서로 반환한다")
    void breaksRemainderTiesByUuidString() throws Exception {
        Fixture fixture = fixture("tie", 3);
        for (UUID member : fixture.members()) completeTask(fixture, 1, Map.of(member, 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));

        JsonNode report = generate(fixture);

        List<String> sorted = fixture.members().stream().map(UUID::toString).sorted().toList();
        assertThat(report.get("members")).extracting(row -> row.get("userId").asText()).containsExactlyElementsOf(sorted);
        assertDecimal(report.get("members").get(0).get("contributionPercent"), "33.4");
        assertDecimal(report.get("members").get(1).get("contributionPercent"), "33.3");
        assertDecimal(report.get("members").get(2).get("contributionPercent"), "33.3");
        assertDecimal(report.get("members").get(0).get("details").get("roundingAdjustmentPercent"), "0.0667");
        assertSumAndDetails(report);
    }

    @Test @DisplayName("동시 생성은 하나의 ID를 반환하고 동시 공개도 공개 시각과 감사 기록을 한 번 확정한다")
    void serializesConcurrentCreationAndPublication() throws Exception {
        Fixture fixture = fixture("concurrent", 2);
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        var executor = Executors.newFixedThreadPool(2);
        try {
            CyclicBarrier start = new CyclicBarrier(2);
            var first = executor.submit(() -> { start.await(); return mvc.perform(post(path(fixture.teamId())).with(as(fixture.manager())).with(csrf().asHeader())).andReturn(); });
            var second = executor.submit(() -> { start.await(); return mvc.perform(post(path(fixture.teamId())).with(as(fixture.manager())).with(csrf().asHeader())).andReturn(); });
            MvcResult firstResult = first.get(10, TimeUnit.SECONDS), secondResult = second.get(10, TimeUnit.SECONDS);
            assertThat(List.of(firstResult.getResponse().getStatus(), secondResult.getResponse().getStatus())).containsExactlyInAnyOrder(201, 200);
            JsonNode firstReport = json(firstResult), secondReport = json(secondResult);
            assertThat(firstReport).isEqualTo(secondReport);
            Long reportId = firstReport.get("id").asLong();
            CyclicBarrier publicationStart = new CyclicBarrier(2);
            var publishFirst = executor.submit(() -> { publicationStart.await(); return publish(fixture, reportId); });
            var publishSecond = executor.submit(() -> { publicationStart.await(); return publish(fixture, reportId); });
            assertThat(publishFirst.get(10, TimeUnit.SECONDS)).isEqualTo(publishSecond.get(10, TimeUnit.SECONDS));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM contribution_reports", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM activity_logs WHERE target_type='CONTRIBUTION_REPORT'", Integer.class)).isEqualTo(2);
        } finally { executor.shutdownNow(); }
    }

    @Test @DisplayName("마감 직전 완료 트랜잭션이 끝난 뒤 리포트 입력을 읽어 완료 작업을 누락하지 않는다")
    void waitsForCompletionCommitBeforeReadingInputs() throws Exception {
        Fixture fixture = fixture("completion-race", 2);
        completeTask(fixture, 1, Map.of(fixture.members().get(1), 100));
        ReadyTask pending = readyTask(fixture, 3, Map.of(fixture.leader(), 100));
        EvaluationRounds evaluation = openRounds(fixture, uniformScores(fixture, 3));
        submit(fixture, evaluation.finalRound(), uniformScores(fixture, 3), fixture.members());
        clock.set(evaluation.finalRound().closesAt().minusSeconds(1));
        CountDownLatch completionStored = new CountDownLatch(1), commit = new CountDownLatch(1), generationStarted = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var completion = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
                changeStatus(pending.assignee(), pending.taskId(), TaskStatus.DONE);
                completionStored.countDown();
                try { if (!commit.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("완료 커밋 대기 시간 초과"); }
                catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new IllegalStateException(failure); }
            }));
            assertThat(completionStored.await(10, TimeUnit.SECONDS)).isTrue();
            clock.set(evaluation.finalRound().closesAt());
            closingWorker.closeExpiredRounds();
            var generation = executor.submit(() -> { generationStarted.countDown(); return generate(fixture); });
            assertThat(generationStarted.await(10, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> generation.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            commit.countDown();
            completion.get(10, TimeUnit.SECONDS);
            JsonNode report = generation.get(10, TimeUnit.SECONDS);
            assertDecimal(member(report, fixture.leader()).get("details").get("taskRatioPercent"), "75.0000");
            assertDecimal(member(report, fixture.members().get(1)).get("details").get("taskRatioPercent"), "25.0000");
        } finally { commit.countDown(); executor.shutdownNow(); }
    }

    @Test @DisplayName("최초 공개는 해당 팀 필수 입력을 확인하며 실패 시 상태·시각·계산 결과를 바꾸지 않는다")
    void rejectsPublicationWithoutCompleteInputsAtomically() throws Exception {
        Fixture fixture = fixture("publication", 2);
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        EvaluationRounds evaluation = finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        JsonNode generated = generate(fixture);
        Long reportId = generated.get("id").asLong();
        jdbc.update("UPDATE evaluation_round_participants SET submitted_at=NULL WHERE round_id=? AND user_id=?", evaluation.finalRound().id(), fixture.leader());
        var before = jdbc.queryForList("SELECT * FROM contribution_reports");
        Integer activityCount = jdbc.queryForObject("SELECT COUNT(*) FROM activity_logs", Integer.class);

        mvc.perform(post(publishPath(reportId)).with(as(fixture.manager())).with(csrf().asHeader()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPORT_PUBLICATION_BLOCKED"));

        assertThat(jdbc.queryForList("SELECT * FROM contribution_reports")).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM activity_logs", Integer.class)).isEqualTo(activityCount);
        assertThat(json(mvc.perform(get(path(fixture.teamId())).with(as(fixture.manager()))).andExpect(status().isOk()).andReturn())).isEqualTo(generated);
    }

    @Test @DisplayName("관리자가 지정한 비율을 계산·공개 근거로 보존하고 생성 후에는 변경할 수 없다")
    void appliesAndPreservesSpaceReportWeights() throws Exception {
        Fixture fixture = fixture("weights", 3);
        UUID first = fixture.members().get(0), second = fixture.members().get(1), third = fixture.members().get(2);
        completeTask(fixture, 5, Map.of(first, 60, second, 40));
        finishRounds(fixture,
                Map.of(first, new PeerScores(5, 4, 3, 4), second, new PeerScores(3, 2, 4, 3), third, score(3)),
                Map.of(first, score(5), second, score(4), third, score(1)));
        mvc.perform(get("/api/spaces/{id}", fixture.spaceId()).with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reportWeights").value(nullValue()));
        String weights = "{\"taskPercent\":50,\"midPercent\":20,\"finalPercent\":30}";

        JsonNode generated = json(generateWithWeights(fixture, weights).andExpect(status().isCreated()).andReturn());

        assertThat(generated.get("weights")).isEqualTo(jsonMapper.readTree(weights));
        assertDecimal(member(generated, first).get("contributionPercent"), "53.0");
        assertDecimal(member(generated, second).get("contributionPercent"), "38.0");
        assertDecimal(member(generated, third).get("contributionPercent"), "9.0");
        assertSumAndDetails(generated);
        assertThat(member(generated, first).get("details").get("taskContributionPercent").decimalValue())
                .isEqualByComparingTo("30.0000");
        mvc.perform(get("/api/spaces/{id}", fixture.spaceId()).with(as(fixture.leader())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reportWeights.taskPercent").value(50));
        generateWithWeights(fixture, "{\"taskPercent\":70,\"midPercent\":10,\"finalPercent\":20}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPORT_WEIGHTS_LOCKED"));
        assertThat(json(mvc.perform(post(path(fixture.teamId())).with(as(fixture.manager())).with(csrf().asHeader()))
                .andExpect(status().isOk()).andReturn())).isEqualTo(generated);
        JsonNode published = publish(fixture, generated.get("id").asLong());
        assertThat(published.get("weights")).isEqualTo(generated.get("weights"));
        mvc.perform(get(path(fixture.teamId())).with(as(fixture.leader())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.weights.finalPercent").value(30));
    }

    @ParameterizedTest @ValueSource(strings = {
            "{}", "{\"taskPercent\":100,\"midPercent\":0}",
            "{\"taskPercent\":null,\"midPercent\":10,\"finalPercent\":20}",
            "{\"taskPercent\":-1,\"midPercent\":1,\"finalPercent\":100}",
            "{\"taskPercent\":101,\"midPercent\":0,\"finalPercent\":0}",
            "{\"taskPercent\":70,\"midPercent\":10,\"finalPercent\":19}",
            "{\"taskPercent\":0,\"midPercent\":0,\"finalPercent\":0}",
            "{\"taskPercent\":70.5,\"midPercent\":10,\"finalPercent\":20}",
            "{\"taskPercent\":\"70\",\"midPercent\":10,\"finalPercent\":20}"
    }) @DisplayName("반영 비율은 세 정수의 범위와 합계100을 충족해야 하며 실패하면 확정되지 않는다")
    void rejectsInvalidReportWeights(String weights) throws Exception {
        Fixture fixture = fixture("invalid-weights", 2);

        generateWithWeights(fixture, weights).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        mvc.perform(get("/api/spaces/{id}", fixture.spaceId()).with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reportWeights").value(nullValue()));
    }

    @Test @DisplayName("실패한 생성은 비율을 확정하지 않고 작업 비중0이면 완료 작업 없이도 제출한 평가로 계산한다")
    void confirmsWeightsOnlyOnSuccessAndSupportsZeroWorkWeight() throws Exception {
        Fixture fixture = fixture("zero-weights", 2);
        String weights = "{\"taskPercent\":0,\"midPercent\":0,\"finalPercent\":100}";
        generateWithWeights(fixture, weights).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REPORT_INPUT_INCOMPLETE"));
        mvc.perform(get("/api/spaces/{id}", fixture.spaceId()).with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reportWeights").value(nullValue()));
        finishRounds(fixture, uniformScores(fixture, 3),
                Map.of(fixture.leader(), score(4), fixture.members().get(1), score(1)));

        JsonNode generated = json(generateWithWeights(fixture, weights).andExpect(status().isCreated()).andReturn());

        assertDecimal(member(generated, fixture.leader()).get("contributionPercent"), "80.0");
        assertDecimal(member(generated, fixture.leader()).get("details").get("taskRatioPercent"), "0.0000");
        assertDecimal(member(generated, fixture.leader()).get("details").get("taskContributionPercent"), "0.0000");
        assertDecimal(member(generated, fixture.leader()).get("details").get("midContributionPercent"), "0.0000");
        assertSumAndDetails(generated);
    }

    @ParameterizedTest @CsvSource({"100,0,0,60.0", "0,100,0,40.0", "0,0,100,80.0"})
    @DisplayName("한 항목만100퍼센트로 선택하면 해당 항목의 팀 내 비율로 최종 기여율을 계산한다")
    void supportsEachComponentAsTheOnlyContributionSource(int taskPercent, int midPercent, int finalPercent,
                                                         String expectedPercent) throws Exception {
        Fixture fixture = fixture("single-component", 2);
        UUID first = fixture.leader(), second = fixture.members().get(1);
        completeTask(fixture, 1, Map.of(first, 60, second, 40));
        finishRounds(fixture, Map.of(first, score(2), second, score(3)),
                Map.of(first, score(4), second, score(1)));
        String weights = jsonMapper.writeValueAsString(Map.of("taskPercent", taskPercent,
                "midPercent", midPercent, "finalPercent", finalPercent));

        JsonNode generated = json(generateWithWeights(fixture, weights).andExpect(status().isCreated()).andReturn());

        assertDecimal(member(generated, first).get("contributionPercent"), expectedPercent);
        assertSumAndDetails(generated);
    }

    @Test @DisplayName("서로 다른 스페이스는 독립적인 비율을 사용하고 다른 스페이스 관리자는 비율을 확정할 수 없다")
    void isolatesPoliciesAndManagerAuthorityBySpace() throws Exception {
        Fixture first = fixture("weight-space-one", 2), second = fixture("weight-space-two", 2);
        completeTask(first, 1, Map.of(first.leader(), 100));
        completeTask(second, 1, Map.of(second.leader(), 100));
        String firstWeights = "{\"taskPercent\":80,\"midPercent\":20,\"finalPercent\":0}";
        String secondWeights = "{\"taskPercent\":0,\"midPercent\":100,\"finalPercent\":0}";
        mvc.perform(post(path(first.teamId())).with(as(second.manager())).with(csrf().asHeader())
                        .contentType("application/json").content(firstWeights))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        finishRounds(first, uniformScores(first, 3), uniformScores(first, 3));
        JsonNode firstReport = json(generateWithWeights(first, firstWeights).andExpect(status().isCreated()).andReturn());
        mvc.perform(get("/api/spaces/{id}", second.spaceId()).with(as(second.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reportWeights").value(nullValue()));
        finishRounds(second, uniformScores(second, 3), uniformScores(second, 3));
        JsonNode secondReport = json(generateWithWeights(second, secondWeights).andExpect(status().isCreated()).andReturn());
        assertThat(firstReport.get("weights")).isEqualTo(jsonMapper.readTree(firstWeights));
        assertThat(secondReport.get("weights")).isEqualTo(jsonMapper.readTree(secondWeights));
    }

    @Test @DisplayName("같은 스페이스에서 서로 다른 비율의 동시 첫 생성은 하나만 확정되고 다른 팀은 공통 비율을 따른다")
    void sharesOneConfirmedPolicyAcrossConcurrentTeamReports() throws Exception {
        Fixture first = fixture("shared-weights", 2);
        List<UUID> otherMembers = List.of(user("shared-other-leader"), user("shared-other-member"));
        otherMembers.forEach(userId -> spaceMembers.save(new SpaceMembership(first.spaceId(), userId, SpaceMemberRole.USER)));
        Long otherTeamId = teams.createTeam(otherMembers.get(0), first.spaceId(), "다른 팀").id();
        teamMembers.save(new TeamMembership(otherTeamId, first.spaceId(), otherMembers.get(1), TeamMembershipStatus.APPROVED));
        Fixture second = new Fixture("shared-other", first.manager(), first.spaceId(), otherTeamId, otherMembers);
        completeTask(first, 1, Map.of(first.leader(), 100));
        completeTask(second, 1, Map.of(second.leader(), 100));
        clock.set(NOW.plusHours(1));
        var mid = rounds.create(first.manager(), first.spaceId(), new CreateEvaluationRoundRequest(EvaluationRoundType.MID, clock.now(), clock.now().plusHours(1)));
        var finalRound = rounds.create(first.manager(), first.spaceId(), new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, mid.closesAt(), mid.closesAt().plusHours(1)));
        rounds.open(first.manager(), mid.id());
        for (Fixture team : List.of(first, second)) submit(team, mid, uniformScores(team, 3), team.members());
        clock.set(mid.closesAt());
        rounds.open(first.manager(), finalRound.id());
        for (Fixture team : List.of(first, second)) submit(team, finalRound, uniformScores(team, 3), team.members());
        clock.set(finalRound.closesAt());
        closingWorker.closeExpiredRounds();
        var executor = Executors.newFixedThreadPool(2);
        var start = new CyclicBarrier(2);
        try {
            var left = executor.submit(() -> { start.await(); return generateWithWeights(first,
                    "{\"taskPercent\":80,\"midPercent\":10,\"finalPercent\":10}").andReturn(); });
            var right = executor.submit(() -> { start.await(); return generateWithWeights(second,
                    "{\"taskPercent\":60,\"midPercent\":20,\"finalPercent\":20}").andReturn(); });
            var leftResult = left.get(10, TimeUnit.SECONDS);
            var rightResult = right.get(10, TimeUnit.SECONDS);
            assertThat(List.of(leftResult.getResponse().getStatus(), rightResult.getResponse().getStatus()))
                    .containsExactlyInAnyOrder(201, 409);
            JsonNode created = json(leftResult.getResponse().getStatus() == 201 ? leftResult : rightResult);
            JsonNode conflict = json(leftResult.getResponse().getStatus() == 409 ? leftResult : rightResult);
            assertThat(conflict.get("code").asText()).isEqualTo("REPORT_WEIGHTS_LOCKED");
            Fixture remaining = leftResult.getResponse().getStatus() == 201 ? second : first;
            JsonNode otherReport = generate(remaining);
            assertThat(otherReport.get("weights")).isEqualTo(created.get("weights"));
            assertSumAndDetails(otherReport);
        } finally { executor.shutdownNow(); }
    }

    private ResultActions generateWithWeights(Fixture fixture, String weights) throws Exception {
        return mvc.perform(post(path(fixture.teamId())).with(as(fixture.manager())).with(csrf().asHeader())
                .contentType("application/json").content(weights));
    }

    private Fixture fixture(String prefix, int memberCount) {
        UUID manager = user(prefix + "-manager");
        var space = spaces.createSpace(manager, "프로젝트", null, NOW.minusDays(1), NOW.plusDays(10));
        spaces.updateTeamBuildingPeriod(manager, space.getId(), NOW.minusHours(1), NOW.plusHours(1), space.getVersion());
        List<UUID> members = IntStream.range(0, memberCount).mapToObj(index -> user(prefix + "-member" + index)).toList();
        members.forEach(userId -> spaceMembers.save(new SpaceMembership(space.getId(), userId, SpaceMemberRole.USER)));
        Long teamId = teams.createTeam(members.get(0), space.getId(), "팀").id();
        members.stream().skip(1).forEach(userId -> teamMembers.save(new TeamMembership(teamId, space.getId(), userId, TeamMembershipStatus.APPROVED)));
        return new Fixture(prefix, manager, space.getId(), teamId, members);
    }

    private ReadyTask readyTask(Fixture fixture, int weight, Map<UUID, Integer> allocation) {
        UUID assignee = allocation.keySet().iterator().next();
        var task = tasks.createTask(fixture.leader(), fixture.teamId(), new CreateTaskRequest("결과 작성", "결과를 정리합니다.", weight,
                NOW.plusDays(4), NOW.plusDays(5), allocation.entrySet().stream()
                        .map(entry -> new TaskAssigneeRequest(entry.getKey(), entry.getValue())).toList()));
        deliverables.create(assignee, fixture.teamId(), new CreateDeliverableRequest(task.id(), "산출물", null, DeliverableCategory.OTHER, "완료 산출물 본문"));
        for (UUID userId : allocation.keySet()) {
            var request = new UpdateTaskContributionRequest();
            request.setExpectedVersion(tasks.getTask(userId, task.id()).task().version());
            request.setContributionDescription(PRIVATE_CONTRIBUTION);
            tasks.updateContribution(userId, task.id(), request);
        }
        changeStatus(assignee, task.id(), TaskStatus.IN_PROGRESS);
        return new ReadyTask(task.id(), assignee);
    }

    private ReadyTask completeTask(Fixture fixture, int weight, Map<UUID, Integer> allocation) {
        ReadyTask task = readyTask(fixture, weight, allocation);
        changeStatus(task.assignee(), task.taskId(), TaskStatus.DONE);
        return task;
    }

    private void changeStatus(UUID assignee, Long taskId, TaskStatus status) {
        tasks.updateTask(assignee, taskId, new UpdateTaskRequest(tasks.getTask(assignee, taskId).task().version(),
                null, null, null, null, null, status, null));
    }

    private EvaluationRounds openRounds(Fixture fixture, Map<UUID, PeerScores> midScores) {
        clock.set(NOW.plusHours(1));
        EvaluationRoundResponse mid = rounds.create(fixture.manager(), fixture.spaceId(), new CreateEvaluationRoundRequest(EvaluationRoundType.MID, clock.now(), clock.now().plusHours(1)));
        EvaluationRoundResponse finalRound = rounds.create(fixture.manager(), fixture.spaceId(), new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, mid.closesAt(), mid.closesAt().plusHours(1)));
        rounds.open(fixture.manager(), mid.id());
        submit(fixture, mid, midScores, fixture.members());
        clock.set(mid.closesAt());
        return new EvaluationRounds(mid, rounds.open(fixture.manager(), finalRound.id()));
    }

    private EvaluationRounds finishRounds(Fixture fixture, Map<UUID, PeerScores> midScores, Map<UUID, PeerScores> finalScores) {
        EvaluationRounds evaluation = openRounds(fixture, midScores);
        submit(fixture, evaluation.finalRound(), finalScores, fixture.members());
        clock.set(evaluation.finalRound().closesAt());
        closingWorker.closeExpiredRounds();
        return evaluation;
    }

    private void submit(Fixture fixture, EvaluationRoundResponse round, Map<UUID, PeerScores> scores, List<UUID> evaluators) {
        for (UUID evaluator : evaluators) {
            for (UUID target : fixture.members()) if (!target.equals(evaluator)) {
                PeerScores targetScores = scores.get(target);
                peers.saveResponse(evaluator, round.id(), target, new SavePeerResponseRequest(targetScores, targetScores.requiresReason() ? PRIVATE_REASON : null));
            }
            peers.submit(evaluator, round.id());
        }
    }

    private void submitByEvaluator(Long roundId, Map<UUID, Map<UUID, PeerScores>> scoresByEvaluator) {
        scoresByEvaluator.forEach((evaluatorId, scoresByTarget) -> {
            scoresByTarget.forEach((targetId, scores) -> peers.saveResponse(evaluatorId, roundId, targetId,
                    new SavePeerResponseRequest(scores, scores.requiresReason() ? PRIVATE_REASON : null)));
            peers.submit(evaluatorId, roundId);
        });
    }

    private Map<UUID, PeerScores> uniformScores(Fixture fixture, int value) {
        return fixture.members().stream().collect(Collectors.toMap(userId -> userId, userId -> score(value)));
    }
    private PeerScores score(int value) { return new PeerScores(value, value, value, value); }
    private UUID user(String subject) { return auth.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id(); }
    private String path(Long teamId) { return "/api/teams/" + teamId + "/report"; }
    private String publishPath(Long reportId) { return "/api/reports/" + reportId + "/publish"; }
    private JsonNode generate(Fixture fixture) throws Exception {
        return json(mvc.perform(post(path(fixture.teamId())).with(as(fixture.manager())).with(csrf().asHeader())).andExpect(status().isCreated()).andReturn());
    }

    @Test @DisplayName("전체 팀 리포트를 같은 비율로 생성·공개하고 반복 요청은 결과·시각·감사·알림을 보존한다")
    void bulkReportsAreAtomicAndIdempotent() throws Exception {
        List<Fixture> allTeams = twoTeams("bulk-success");
        Fixture first = allTeams.getFirst();
        for (Fixture team : allTeams) completeTask(team, 3, Map.of(team.leader(), 100));
        finishSpaceRounds(allTeams, false);
        String weights = "{\"taskPercent\":60,\"midPercent\":0,\"finalPercent\":40}";

        JsonNode generated = bulkGenerate(first, weights);
        assertThat(generated.get("totalTeamCount").asInt()).isEqualTo(2);
        assertThat(generated.get("generatedTeamCount").asInt()).isEqualTo(2);
        assertThat(generated.get("publishedTeamCount").asInt()).isZero();
        assertThat(generated.get("canPublish").asBoolean()).isTrue();
        assertThat(generated.get("weightsConfirmed").asBoolean()).isTrue();
        assertThat(generated.get("weights")).isEqualTo(jsonMapper.readTree(weights));
        assertThat(generated.get("teams")).allSatisfy(team -> {
            assertThat(team.get("reportStatus").asText()).isEqualTo("UNPUBLISHED");
            assertThat(team.get("publishedAt").isNull()).isTrue();
        });
        assertThat(bulkGenerate(first, null)).isEqualTo(generated);
        mvc.perform(post(bulkPath(first)).with(as(first.manager())).with(csrf())
                        .contentType("application/json").content("{\"taskPercent\":70,\"midPercent\":10,\"finalPercent\":20}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPORT_WEIGHTS_LOCKED"));
        for (Fixture team : allTeams) {
            mvc.perform(get(path(team.teamId())).with(as(team.leader())))
                    .andExpect(status().isOk()).andExpect(content().string("null"));
        }
        JsonNode published = bulkPublish(first);
        assertThat(published.get("publishedTeamCount").asInt()).isEqualTo(2);
        assertThat(published.get("teams")).allSatisfy(team -> assertThat(team.get("publishedAt").isTextual()).isTrue());
        clock.set(clock.now().plusDays(1));
        assertThat(bulkPublish(first)).isEqualTo(published);
        assertThat(bulkGenerate(first, weights)).isEqualTo(published);
        assertThat(management(first)).isEqualTo(published);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM activity_logs WHERE action='CONTRIBUTION_REPORT_CREATED'", Long.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM activity_logs WHERE action='CONTRIBUTION_REPORT_PUBLISHED'", Long.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM personal_notification_outbox WHERE type='CONTRIBUTION_REPORT_PUBLISHED'", Long.class)).isEqualTo(4);
        for (Fixture team : allTeams) {
            JsonNode report = json(mvc.perform(get(path(team.teamId())).with(as(team.leader())))
                    .andExpect(status().isOk()).andReturn());
            assertThat(report.get("status").asText()).isEqualTo("PUBLISHED");
            mvc.perform(get(path(team.teamId()) + "/evidence").with(as(team.leader())))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.tasks.length()").value(1));
        }
    }

    @Test @DisplayName("마지막 팀이 미제출이면 앞 팀 생성과 공통 비율·감사를 전부 롤백하고 현황에 사유를 표시한다")
    void bulkGenerationRollsBackAllTeamsWhenOneIsIncomplete() throws Exception {
        List<Fixture> allTeams = twoTeams("bulk-incomplete");
        Fixture first = allTeams.getFirst();
        for (Fixture team : allTeams) completeTask(team, 1, Map.of(team.leader(), 100));
        finishSpaceRounds(allTeams, true);

        JsonNode before = management(first);
        assertThat(before.get("canGenerate").asBoolean()).isFalse();
        assertThat(before.get("generationBlockReasons")).extracting(JsonNode::asText)
                .containsExactly("PEER_EVALUATIONS_INCOMPLETE");
        mvc.perform(post(bulkPath(first)).with(as(first.manager())).with(csrf())
                        .contentType("application/json").content("{\"taskPercent\":80,\"midPercent\":0,\"finalPercent\":20}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPORT_INPUT_INCOMPLETE"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM contribution_reports", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT report_weights IS NULL FROM spaces WHERE id=?", Boolean.class, first.spaceId())).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM activity_logs WHERE action='CONTRIBUTION_REPORT_CREATED'", Long.class)).isZero();
        assertThat(management(first)).isEqualTo(before);
        JsonNode existing = generate(first);
        mvc.perform(post(bulkPath(first)).with(as(first.manager())).with(csrf()))
                .andExpect(status().isConflict());
        assertThat(json(mvc.perform(post(path(first.teamId())).with(as(first.manager())).with(csrf()))
                .andExpect(status().isOk()).andReturn())).isEqualTo(existing);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM contribution_reports", Long.class)).isEqualTo(1);
    }

    @Test @DisplayName("일괄 공개는 미생성·조건 미달 팀이 있으면 새 공개를 전부 막고 기존 공개 상태는 보존한다")
    void bulkPublicationRequiresEveryTeamBeforePublishingAny() throws Exception {
        List<Fixture> allTeams = twoTeams("bulk-publication");
        Fixture first = allTeams.getFirst(), second = allTeams.get(1);
        for (Fixture team : allTeams) completeTask(team, 1, Map.of(team.leader(), 100));
        finishSpaceRounds(allTeams, false);
        JsonNode firstReport = generate(first);
        mvc.perform(post(bulkPath(first) + "/publish").with(as(first.manager())).with(csrf()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPORTS_NOT_GENERATED"));
        assertThat(management(first).get("publicationBlockReasons")).extracting(JsonNode::asText)
                .containsExactly("REPORT_NOT_GENERATED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM contribution_reports WHERE status='PUBLISHED'", Long.class)).isZero();
        generate(second);
        jdbc.update("UPDATE evaluation_round_participants SET submitted_at=NULL WHERE team_id=? AND user_id=?", second.teamId(), second.leader());
        mvc.perform(post(bulkPath(first) + "/publish").with(as(first.manager())).with(csrf()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPORT_PUBLICATION_BLOCKED"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM contribution_reports WHERE status='PUBLISHED'", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM personal_notification_outbox WHERE type='CONTRIBUTION_REPORT_PUBLISHED'", Long.class)).isZero();
        assertThat(management(first).get("canPublish").asBoolean()).isFalse();
        JsonNode individuallyPublished = publish(first, firstReport.get("id").asLong());
        mvc.perform(post(bulkPath(first) + "/publish").with(as(first.manager())).with(csrf()))
                .andExpect(status().isConflict());
        assertThat(publish(first, firstReport.get("id").asLong())).isEqualTo(individuallyPublished);
    }

    @Test @DisplayName("관리 현황은 미확정 기본 비율·마감 정리 대기·인원·구성 불일치·계산 불가를 읽기 전용으로 표시한다")
    void managementExplainsGenerationAndPublicationBlockReasons() throws Exception {
        List<Fixture> allTeams = twoTeams("bulk-reasons");
        Fixture first = allTeams.getFirst();
        JsonNode initial = management(first);
        assertThat(initial.get("weightsConfirmed").asBoolean()).isFalse();
        assertThat(initial.get("weights").get("taskPercent").asInt()).isEqualTo(70);
        assertThat(initial.get("generationBlockReasons")).extracting(JsonNode::asText).containsExactly("ROUNDS_NOT_CLOSED");
        finishSpaceRounds(allTeams, false);
        JsonNode noTasks = management(first);
        assertThat(noTasks.get("generationBlockReasons")).extracting(JsonNode::asText).containsExactly("REPORT_UNCALCULABLE");
        // 안내는 기본 비율 기준이다. 작업 비중0 요청은 실제 생성 시 별도로 검증한다.
        bulkGenerate(first, "{\"taskPercent\":0,\"midPercent\":50,\"finalPercent\":50}");
        jdbc.update("DELETE FROM contribution_reports");
        jdbc.update("DELETE FROM evaluation_round_participants WHERE user_id=? AND round_id IN (SELECT id FROM evaluation_rounds WHERE type='FINAL')", first.leader());
        JsonNode mismatched = management(first);
        assertThat(mismatched.get("generationBlockReasons")).extracting(JsonNode::asText)
                .contains("PARTICIPANTS_MISMATCH", "TEAM_TOO_SMALL");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM contribution_reports", Long.class)).isZero();
    }

    @Test @DisplayName("관리 현황과 일괄 생성·공개는 같은 스페이스 관리자·세션·CSRF·비율 계약을 지킨다")
    void bulkReportsEnforceHttpAndManagerContracts() throws Exception {
        Fixture fixture = fixture("bulk-auth", 2);
        Fixture other = fixture("bulk-other", 2);
        String path = bulkPath(fixture);
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        for (UUID actor : List.of(fixture.leader(), other.manager(), user("bulk-outsider"))) {
            mvc.perform(get(path).with(as(actor))).andExpect(status().isForbidden());
            for (String suffix : List.of("", "/publish")) {
                mvc.perform(post(path + suffix).with(as(actor)).with(csrf())).andExpect(status().isForbidden());
            }
        }
        for (String suffix : List.of("", "/publish")) {
            mvc.perform(post(path + suffix).with(as(fixture.manager())))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
            mvc.perform(post("/api/spaces/999999/reports" + suffix).with(as(fixture.manager())).with(csrf()))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SPACE_NOT_FOUND"));
        }
        mvc.perform(get("/api/spaces/999999/reports").with(as(fixture.manager()))).andExpect(status().isNotFound());
        for (String body : List.of("{}", "{\"taskPercent\":70,\"midPercent\":10}",
                "{\"taskPercent\":70.5,\"midPercent\":10,\"finalPercent\":20}",
                "{\"taskPercent\":\"70\",\"midPercent\":10,\"finalPercent\":20}",
                "{\"taskPercent\":101,\"midPercent\":0,\"finalPercent\":-1}",
                "{\"taskPercent\":70,\"midPercent\":10,\"finalPercent\":10}")) {
            mvc.perform(post(path).with(as(fixture.manager())).with(csrf()).contentType("application/json").content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        UUID manager = user("empty-space-manager");
        Long emptySpace = spaces.createSpace(manager, "빈 공간", null, NOW.minusDays(1), NOW.plusDays(10)).getId();
        mvc.perform(get("/api/spaces/{spaceId}/reports", emptySpace).with(as(manager)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalTeamCount").value(0))
                .andExpect(jsonPath("$.generationBlockReasons[0]").value("NO_TEAMS"));
        for (String suffix : List.of("", "/publish")) {
            mvc.perform(post("/api/spaces/" + emptySpace + "/reports" + suffix).with(as(manager)).with(csrf()))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPORT_TEAMS_EMPTY"));
        }
    }

    @Test @DisplayName("일괄·팀별 생성과 공개를 동시에 요청해도 팀마다 결과·감사·알림은 한 번만 확정한다")
    void bulkAndIndividualRequestsShareIdempotency() throws Exception {
        List<Fixture> allTeams = twoTeams("bulk-concurrent");
        Fixture first = allTeams.getFirst();
        for (Fixture team : allTeams) completeTask(team, 1, Map.of(team.leader(), 100));
        finishSpaceRounds(allTeams, false);
        var executor = Executors.newFixedThreadPool(3);
        try {
            CyclicBarrier createStart = new CyclicBarrier(3);
            var all = executor.submit(() -> { createStart.await(); return bulkGenerate(first, null); });
            var single = executor.submit(() -> {
                createStart.await();
                return json(mvc.perform(post(path(allTeams.get(1).teamId())).with(as(first.manager())).with(csrf()))
                        .andExpect(result -> assertThat(result.getResponse().getStatus()).isIn(200, 201)).andReturn());
            });
            var repeated = executor.submit(() -> { createStart.await(); return bulkGenerate(first, null); });
            JsonNode generated = all.get(15, TimeUnit.SECONDS);
            assertThat(repeated.get(15, TimeUnit.SECONDS)).isEqualTo(generated);
            JsonNode individual = single.get(15, TimeUnit.SECONDS);
            assertThat(generated.get("teams").get(1).get("reportId")).isEqualTo(individual.get("id"));
            CyclicBarrier publishStart = new CyclicBarrier(3);
            var publishAll = executor.submit(() -> { publishStart.await(); return bulkPublish(first); });
            var publishOne = executor.submit(() -> { publishStart.await(); return publish(first, individual.get("id").asLong()); });
            var publishAgain = executor.submit(() -> { publishStart.await(); return bulkPublish(first); });
            JsonNode published = publishAll.get(15, TimeUnit.SECONDS);
            assertThat(publishAgain.get(15, TimeUnit.SECONDS)).isEqualTo(published);
            assertThat(publishOne.get(15, TimeUnit.SECONDS).get("publishedAt"))
                    .isEqualTo(published.get("teams").get(1).get("publishedAt"));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM contribution_reports", Long.class)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM activity_logs WHERE action='CONTRIBUTION_REPORT_PUBLISHED'", Long.class)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM personal_notification_outbox WHERE type='CONTRIBUTION_REPORT_PUBLISHED'", Long.class)).isEqualTo(4);
        } finally { executor.shutdownNow(); }
    }

    private List<Fixture> twoTeams(String prefix) {
        Fixture first = fixture(prefix, 2);
        List<UUID> members = List.of(user(prefix + "-other0"), user(prefix + "-other1"));
        members.forEach(userId -> spaceMembers.save(new SpaceMembership(first.spaceId(), userId, SpaceMemberRole.USER)));
        Long teamId = teams.createTeam(members.getFirst(), first.spaceId(), "두 번째 팀").id();
        teamMembers.save(new TeamMembership(teamId, first.spaceId(), members.get(1), TeamMembershipStatus.APPROVED));
        return List.of(first, new Fixture(prefix + "-other", first.manager(), first.spaceId(), teamId, members));
    }

    private void finishSpaceRounds(List<Fixture> allTeams, boolean omitSecondTeamMidSubmission) {
        Fixture first = allTeams.getFirst();
        clock.set(NOW.plusHours(1));
        var mid = rounds.create(first.manager(), first.spaceId(), new CreateEvaluationRoundRequest(EvaluationRoundType.MID, clock.now(), clock.now().plusHours(1)));
        var finalRound = rounds.create(first.manager(), first.spaceId(), new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, mid.closesAt(), mid.closesAt().plusHours(1)));
        rounds.open(first.manager(), mid.id());
        for (Fixture team : allTeams) {
            if (!omitSecondTeamMidSubmission || team == first) submit(team, mid, uniformScores(team, 3), team.members());
        }
        clock.set(mid.closesAt());
        rounds.open(first.manager(), finalRound.id());
        for (Fixture team : allTeams) submit(team, finalRound, uniformScores(team, 3), team.members());
        clock.set(finalRound.closesAt());
        closingWorker.closeExpiredRounds();
    }

    private String bulkPath(Fixture fixture) { return "/api/spaces/" + fixture.spaceId() + "/reports"; }
    private JsonNode management(Fixture fixture) throws Exception {
        return json(mvc.perform(get(bulkPath(fixture)).with(as(fixture.manager()))).andExpect(status().isOk()).andReturn());
    }
    private JsonNode bulkGenerate(Fixture fixture, String weights) throws Exception {
        var request = post(bulkPath(fixture)).with(as(fixture.manager())).with(csrf());
        if (weights != null) request.contentType("application/json").content(weights);
        return json(mvc.perform(request).andExpect(status().isOk()).andReturn());
    }
    private JsonNode bulkPublish(Fixture fixture) throws Exception {
        return json(mvc.perform(post(bulkPath(fixture) + "/publish").with(as(fixture.manager())).with(csrf()))
                .andExpect(status().isOk()).andReturn());
    }
    private JsonNode publish(Fixture fixture, Long reportId) throws Exception {
        return json(mvc.perform(post(publishPath(reportId)).with(as(fixture.manager())).with(csrf().asHeader())).andExpect(status().isOk()).andReturn());
    }
    private void expectGenerationError(Fixture fixture, String code) throws Exception {
        mvc.perform(post(path(fixture.teamId())).with(as(fixture.manager())).with(csrf().asHeader()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(code));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM contribution_reports", Integer.class)).isZero();
    }
    private JsonNode json(MvcResult result) throws Exception { return jsonMapper.readTree(result.getResponse().getContentAsByteArray()); }
    private JsonNode member(JsonNode report, UUID userId) {
        for (JsonNode row : report.get("members")) if (row.get("userId").asText().equals(userId.toString())) return row;
        throw new AssertionError("리포트에 고정 구성원이 없습니다.");
    }
    private void assertDecimal(JsonNode node, String value) { assertThat(node.decimalValue()).isEqualByComparingTo(new BigDecimal(value)); }
    private void assertSumAndDetails(JsonNode report) {
        BigDecimal total = BigDecimal.ZERO;
        for (JsonNode member : report.get("members")) {
            JsonNode details = member.get("details");
            BigDecimal sum = details.get("taskContributionPercent").decimalValue().add(details.get("midContributionPercent").decimalValue())
                    .add(details.get("finalContributionPercent").decimalValue()).add(details.get("roundingAdjustmentPercent").decimalValue());
            assertThat(sum).isEqualByComparingTo(member.get("contributionPercent").decimalValue());
            assertThat(details.get("totalPercent").decimalValue()).isEqualByComparingTo(sum);
            total = total.add(member.get("contributionPercent").decimalValue());
        }
        assertThat(total).isEqualByComparingTo("100.0");
    }
    private RequestPostProcessor as(UUID userId) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(userId.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }
    static class MutableClock extends Clock {
        private final AtomicReference<Instant> current = new AtomicReference<>(NOW.toInstant(ZoneOffset.ofHours(9)));
        void set(LocalDateTime value) { current.set(value.toInstant(ZoneOffset.ofHours(9))); }
        LocalDateTime now() { return LocalDateTime.now(this); }
        @Override public ZoneId getZone() { return ZoneOffset.ofHours(9); }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        @Override public Instant instant() { return current.get(); }
    }
}
