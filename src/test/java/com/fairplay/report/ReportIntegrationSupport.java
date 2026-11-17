package com.fairplay.report;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.service.DeliverableCommandService;
import com.fairplay.evaluation.dto.PeerScores;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.request.SavePeerResponseRequest;
import com.fairplay.evaluation.dto.response.EvaluationRoundResponse;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.service.EvaluationRoundLifecycleWorker;
import com.fairplay.evaluation.service.EvaluationRoundService;
import com.fairplay.evaluation.service.PeerEvaluationService;
import com.fairplay.notification.NotificationService;
import com.fairplay.notification.NotificationWorker;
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
import com.fairplay.task.service.TaskCommandService;
import com.fairplay.task.service.TaskQueryService;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(ReportIntegrationSupport.TimeConfiguration.class)
abstract class ReportIntegrationSupport extends PostgresIntegrationTest {
    static final LocalDateTime NOW = LocalDateTime.parse("2026-10-03T21:00:00");
    static final String PRIVATE_REASON = "개별 평가 사유 원문은 리포트에 복사하지 않습니다.";
    static final String PRIVATE_CONTRIBUTION = "담당자가 작성한 개인 수행 설명 원문입니다.";

    @TestConfiguration
    static class TimeConfiguration {
        @Bean @Primary MutableClock reportClock() { return new MutableClock(); }
    }

    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired MutableClock mutableClock;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired TaskCommandService taskCommandService;
    @Autowired TaskQueryService taskQueryService;
    @Autowired DeliverableCommandService deliverableCommandService;
    @Autowired EvaluationRoundService evaluationRoundService;
    @Autowired PeerEvaluationService peerEvaluationService;
    @Autowired EvaluationRoundLifecycleWorker evaluationRoundLifecycleWorker;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;
    @Autowired PlatformTransactionManager platformTransactionManager;
    @Autowired NotificationService notificationService;
    @Autowired NotificationWorker notificationWorker;

    record Fixture(String prefix, UUID manager, Long spaceId, Long teamId, List<UUID> members) {
        UUID leader() { return members.get(0); }
    }
    record ReadyTask(Long taskId, UUID assignee) { }
    record EvaluationRounds(EvaluationRoundResponse mid, EvaluationRoundResponse finalRound) { }

    @BeforeEach void resetTime() { mutableClock.set(NOW); }

    Fixture fixture(String prefix, int memberCount) {
        UUID manager = user(prefix + "-manager");
        var space = spaceService.createSpace(manager, "프로젝트", null, NOW.minusDays(1), NOW.plusDays(10));
        spaceService.updateTeamBuildingPeriod(manager, space.getId(), NOW.minusHours(1), NOW.plusHours(1), space.getVersion());
        List<UUID> members = IntStream.range(0, memberCount).mapToObj(index -> user(prefix + "-member" + index)).toList();
        members.forEach(userId -> spaceMembershipRepository.save(new SpaceMembership(space.getId(), userId, SpaceMemberRole.USER)));
        Long teamId = teamService.createTeam(members.get(0), space.getId(), "팀").id();
        members.stream().skip(1).forEach(userId -> teamMembershipRepository.save(new TeamMembership(teamId, space.getId(), userId, TeamMembershipStatus.APPROVED)));
        return new Fixture(prefix, manager, space.getId(), teamId, members);
    }

    ReadyTask readyTask(Fixture fixture, int weight, Map<UUID, Integer> allocation) {
        UUID assignee = allocation.keySet().iterator().next();
        var task = taskCommandService.createTask(fixture.leader(), fixture.teamId(), new CreateTaskRequest("결과 작성", "결과를 정리합니다.", weight * 30,
                NOW.plusDays(4), NOW.plusDays(5), allocation.entrySet().stream()
                        .map(entry -> new TaskAssigneeRequest(entry.getKey(), entry.getValue())).toList()));
        deliverableCommandService.createTextDeliverable(assignee, fixture.teamId(), new CreateDeliverableRequest(task.id(), "산출물", null, "완료 산출물 본문"));
        for (UUID userId : allocation.keySet()) {
            var request = new UpdateTaskContributionRequest();
            request.setExpectedVersion(taskQueryService.getTask(userId, task.id()).task().version());
            request.setContributionDescription(PRIVATE_CONTRIBUTION);
            taskCommandService.updateContribution(userId, task.id(), request);
        }
        changeStatus(assignee, task.id(), TaskStatus.IN_PROGRESS);
        return new ReadyTask(task.id(), assignee);
    }

    ReadyTask completeTask(Fixture fixture, int weight, Map<UUID, Integer> allocation) {
        ReadyTask task = readyTask(fixture, weight, allocation);
        changeStatus(task.assignee(), task.taskId(), TaskStatus.DONE);
        return task;
    }

    void changeStatus(UUID assignee, Long taskId, TaskStatus status) {
        taskCommandService.updateTask(assignee, taskId, new UpdateTaskRequest(taskQueryService.getTask(assignee, taskId).task().version(),
                null, null, null, null, null, status, null, null));
    }

    EvaluationRounds closeMidAndScheduleFinal(Fixture fixture, Map<UUID, PeerScores> midScores) {
        mutableClock.set(NOW.plusHours(1));
        EvaluationRoundResponse mid = evaluationRoundService.create(fixture.manager(), fixture.spaceId(), new CreateEvaluationRoundRequest(EvaluationRoundType.MID, mutableClock.now(), mutableClock.now().plusHours(1)));
        EvaluationRoundResponse finalRound = evaluationRoundService.create(fixture.manager(), fixture.spaceId(), new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, mid.closesAt().plusMinutes(1), mid.closesAt().plusHours(1)));
        processSchedulesAndGetRound(fixture.manager(), mid.id());
        submit(fixture, mid, midScores, fixture.members());
        mutableClock.set(mid.closesAt());
        evaluationRoundLifecycleWorker.processScheduledRounds();
        return new EvaluationRounds(mid, finalRound);
    }

    EvaluationRounds openRounds(Fixture fixture, Map<UUID, PeerScores> midScores) {
        EvaluationRounds scheduled = closeMidAndScheduleFinal(fixture, midScores);
        mutableClock.set(scheduled.finalRound().opensAt());
        return new EvaluationRounds(scheduled.mid(), processSchedulesAndGetRound(fixture.manager(), scheduled.finalRound().id()));
    }

    EvaluationRounds finishRounds(Fixture fixture, Map<UUID, PeerScores> midScores, Map<UUID, PeerScores> finalScores) {
        EvaluationRounds evaluation = openRounds(fixture, midScores);
        submit(fixture, evaluation.finalRound(), finalScores, fixture.members());
        mutableClock.set(evaluation.finalRound().closesAt());
        evaluationRoundLifecycleWorker.processScheduledRounds();
        return evaluation;
    }

    void submit(Fixture fixture, EvaluationRoundResponse round, Map<UUID, PeerScores> scores, List<UUID> evaluators) {
        for (UUID evaluator : evaluators) {
            for (UUID target : fixture.members()) if (!target.equals(evaluator)) {
                PeerScores targetScores = scores.get(target);
                peerEvaluationService.saveResponse(evaluator, round.id(), target, new SavePeerResponseRequest(targetScores, targetScores.requiresReason() ? PRIVATE_REASON : null));
            }
            peerEvaluationService.submit(evaluator, round.id());
        }
    }

    void submitByEvaluator(Long roundId, Map<UUID, Map<UUID, PeerScores>> scoresByEvaluator) {
        scoresByEvaluator.forEach((evaluatorId, scoresByTarget) -> {
            scoresByTarget.forEach((targetId, scores) -> peerEvaluationService.saveResponse(evaluatorId, roundId, targetId,
                    new SavePeerResponseRequest(scores, scores.requiresReason() ? PRIVATE_REASON : null)));
            peerEvaluationService.submit(evaluatorId, roundId);
        });
    }

    Map<UUID, PeerScores> uniformScores(Fixture fixture, int value) {
        return fixture.members().stream().collect(Collectors.toMap(userId -> userId, userId -> score(value)));
    }
    PeerScores score(int value) { return new PeerScores(value, value, value, value); }
    UUID user(String subject) { return authService.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id(); }
    String path(Long teamId) { return "/api/teams/" + teamId + "/report"; }
    String bulkPath(Fixture fixture) { return "/api/spaces/" + fixture.spaceId() + "/reports"; }
    String publishPath(Fixture fixture) { return bulkPath(fixture) + "/publish"; }

    JsonNode generate(Fixture fixture) throws Exception {
        mockMvc.perform(post(bulkPath(fixture)).with(as(fixture.manager())).with(csrf().asHeader()))
                .andExpect(status().isOk());
        return getTeamReport(fixture);
    }

    JsonNode publish(Fixture fixture) throws Exception {
        mockMvc.perform(post(publishPath(fixture)).with(as(fixture.manager())).with(csrf().asHeader()))
                .andExpect(status().isOk());
        return getTeamReport(fixture);
    }

    JsonNode getTeamReport(Fixture fixture) throws Exception {
        return json(mockMvc.perform(get(path(fixture.teamId())).with(as(fixture.manager())))
                .andExpect(status().isOk()).andReturn());
    }

    JsonNode json(MvcResult result) throws Exception { return jsonMapper.readTree(result.getResponse().getContentAsByteArray()); }
    JsonNode member(JsonNode report, UUID userId) {
        for (JsonNode row : report.get("members")) if (row.get("userId").asText().equals(userId.toString())) return row;
        throw new AssertionError("리포트에 고정 구성원이 없습니다.");
    }
    void assertDecimal(JsonNode node, String value) { assertThat(node.decimalValue()).isEqualByComparingTo(new BigDecimal(value)); }
    RequestPostProcessor as(UUID userId) {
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
