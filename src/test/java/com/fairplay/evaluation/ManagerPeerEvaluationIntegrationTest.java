package com.fairplay.evaluation;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.evaluation.dto.PeerScores;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.request.SavePeerResponseRequest;
import com.fairplay.evaluation.dto.response.EvaluationRoundResponse;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.service.EvaluationRoundLifecycleWorker;
import com.fairplay.evaluation.service.EvaluationRoundService;
import com.fairplay.evaluation.service.PeerEvaluationService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.ai-review.enabled=false")
@AutoConfigureMockMvc
class ManagerPeerEvaluationIntegrationTest extends PostgresIntegrationTest {
    private static final LocalDateTime NOW = LocalDateTime.parse("2026-10-20T21:00:00");
    private static final String SUBMITTED_REASON = "역할 조율이 늦었습니다.\n다음에는 진행 상황을 먼저 공유해주세요.";
    private static final String DRAFT_REASON = "최종 제출하지 않은 평가 사유입니다.";

    @TestConfiguration
    static class TimeConfiguration {
        @Bean @Primary MutableClock managerPeerClock() { return new MutableClock(); }
    }

    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired MutableClock mutableClock;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired EvaluationRoundService evaluationRoundService;
    @Autowired PeerEvaluationService peerEvaluationService;
    @Autowired EvaluationRoundLifecycleWorker evaluationRoundLifecycleWorker;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;

    private record Fixture(UUID manager, Long spaceId, Long teamId, List<UUID> members,
                           Long otherTeamId, List<UUID> otherMembers) { }

    @BeforeEach void resetClock() { mutableClock.set(NOW); }

    @Test @DisplayName("MID 마감 후 일부 최종 제출만 있어도 관리자에게 네 원점수·사유·제출 시각을 제공한다")
    void providesOnlySubmittedResponsesForSelectedTeam() throws Exception {
        // given
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openMid(fixture);
        UUID evaluator = fixture.members().get(0);
        UUID firstTarget = fixture.members().get(1), secondTarget = fixture.members().get(2);
        PeerScores scores = new PeerScores(1, 2, 4, 5);
        peerEvaluationService.saveResponse(evaluator, mid.id(), firstTarget, new SavePeerResponseRequest(scores, SUBMITTED_REASON));
        peerEvaluationService.saveResponse(evaluator, mid.id(), secondTarget, new SavePeerResponseRequest(score(4), null));
        mutableClock.set(mutableClock.now().plusMinutes(1));
        LocalDateTime submittedAt = peerEvaluationService.submit(evaluator, mid.id()).submittedAt();
        saveResponses(mid.id(), fixture.members().get(1), fixture.members(), DRAFT_REASON);
        submitResponses(mid.id(), fixture.otherMembers().get(0), fixture.otherMembers());
        close(mid);

        // when
        JsonNode result = response(fixture.manager(), mid.id(), fixture.teamId());

        // then
        assertFields(result, "roundId", "type", "teamId", "requiredCount", "submittedCount", "missingCount", "responses");
        assertThat(result.get("type").asText()).isEqualTo("MID");
        assertThat(result.get("roundId").asLong()).isEqualTo(mid.id());
        assertThat(result.get("teamId").asLong()).isEqualTo(fixture.teamId());
        assertCounts(result, 3, 1, 2);
        assertThat(result.get("responses")).hasSize(2);
        for (JsonNode row : result.get("responses")) {
            assertFields(row, "evaluatorId", "evaluatorName", "targetId", "targetName", "scores", "reason", "submittedAt");
            assertThat(row.get("evaluatorId").asText()).isEqualTo(evaluator.toString());
            assertThat(row.get("targetId").asText()).isNotEqualTo(evaluator.toString());
            assertThat(LocalDateTime.parse(row.get("submittedAt").asText()).toInstant(ZoneOffset.ofHours(9))).isEqualTo(submittedAt.toInstant(ZoneOffset.ofHours(9)));
            assertFields(row.get("scores"), "taskExecution", "responsibility", "collaboration", "communication");
        }
        JsonNode first = target(result, firstTarget), second = target(result, secondTarget);
        assertThat(first.get("scores")).isEqualTo(jsonMapper.valueToTree(scores));
        assertThat(first.get("reason").asText()).isEqualTo(SUBMITTED_REASON);
        assertThat(second.get("reason").isNull()).isTrue();
        assertThat(result.toString()).doesNotContain(DRAFT_REASON, fixture.otherMembers().get(0).toString());
        mockMvc.perform(get("/api/teams/" + fixture.teamId() + "/report").with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(content().string("null"));
    }

    @Test @DisplayName("모든 최종 제출 응답을 평가자 UUID 문자열·대상 UUID 문자열 순으로 제공한다")
    void sortsEvaluatorsAndTargetsByUuidString() throws Exception {
        // given
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openMid(fixture);
        for (UUID evaluator : fixture.members()) submitResponses(mid.id(), evaluator, fixture.members());
        close(mid);

        // when
        JsonNode result = response(fixture.manager(), mid.id(), fixture.teamId());

        // then
        assertCounts(result, 3, 3, 0);
        List<String> expectedPairs = fixture.members().stream().flatMap(evaluator -> fixture.members().stream()
                .filter(target -> !evaluator.equals(target)).map(target -> evaluator + "/" + target)).sorted().toList();
        assertThat(result.get("responses")).extracting(row -> row.get("evaluatorId").asText() + "/" + row.get("targetId").asText())
                .containsExactlyElementsOf(expectedPairs);
    }

    @Test @DisplayName("임시 저장만 있는 팀은 최종 제출 0명과 빈 응답을 반환한다")
    void returnsEmptyResponsesWhenNobodySubmitted() throws Exception {
        // given
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openMid(fixture);
        for (UUID evaluator : fixture.members()) saveResponses(mid.id(), evaluator, fixture.members(), DRAFT_REASON);
        close(mid);

        // when
        JsonNode result = response(fixture.manager(), mid.id(), fixture.teamId());

        // then
        assertCounts(result, 3, 0, 3);
        assertThat(result.get("responses")).isEmpty();
        assertThat(result.toString()).doesNotContain(DRAFT_REASON);
    }

    @Test @DisplayName("고정 참여자가 없는 팀은 현재 팀원 수와 관계없이 세 건수 0과 빈 응답을 반환한다")
    void returnsZerosForTeamWithoutFixedParticipants() throws Exception {
        // given
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openMid(fixture);
        jdbcTemplate.update("DELETE FROM evaluation_round_participants WHERE round_id=? AND team_id=?", mid.id(), fixture.teamId());
        close(mid);

        // when
        JsonNode result = response(fixture.manager(), mid.id(), fixture.teamId());

        // then
        assertCounts(result, 0, 0, 0);
        assertThat(result.get("responses")).isEmpty();
    }

    @Test @DisplayName("FINAL도 저장 마감 후 해당 팀의 제출 완료 응답만 리포트 없이 조회한다")
    void supportsClosedFinalIndependentlyOfReports() throws Exception {
        // given
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openMid(fixture);
        close(mid);
        EvaluationRoundResponse finalRound = evaluationRoundService.create(fixture.manager(), fixture.spaceId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, mutableClock.now(), mutableClock.now().plusHours(1)));
        expectError(fixture.manager(), finalRound.id(), fixture.teamId(), 409, "ROUND_NOT_CLOSED");
        processSchedulesAndGetRound(fixture.manager(), finalRound.id());
        submitResponses(finalRound.id(), fixture.members().get(0), fixture.members());
        expectError(fixture.manager(), finalRound.id(), fixture.teamId(), 409, "ROUND_NOT_CLOSED");
        close(finalRound);

        // when
        JsonNode result = response(fixture.manager(), finalRound.id(), fixture.teamId());

        // then
        assertThat(result.get("type").asText()).isEqualTo("FINAL");
        assertCounts(result, 3, 1, 2);
        assertThat(result.get("responses")).hasSize(2);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM contribution_reports", Integer.class)).isZero();
    }

    @Test @DisplayName("세션·식별자와 회차·관리자 권한·팀·스페이스 검증 순서를 지킨다")
    void enforcesAccessAndErrorPrecedence() throws Exception {
        // given
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openMid(fixture);
        UUID outsider = user("outsider"), otherManager = user("other-manager");
        var otherSpace = spaceService.createSpace(otherManager, "다른 스페이스", null, NOW, NOW.plusDays(10));
        spaceService.updateTeamBuildingPeriod(otherManager, otherSpace.getId(), NOW, NOW.plusHours(2), otherSpace.getVersion());
        Long otherTeamId = teamService.createTeam(otherManager, otherSpace.getId(), "다른 스페이스 팀").id();

        // when / then
        mockMvc.perform(get(path(mid.id(), fixture.teamId()))).andExpect(status().isUnauthorized());
        for (String invalid : List.of("0", "-1", "invalid")) {
            mockMvc.perform(get("/api/evaluation-rounds/" + invalid + "/teams/" + fixture.teamId() + "/responses").with(as(fixture.manager())))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
            mockMvc.perform(get("/api/evaluation-rounds/" + mid.id() + "/teams/" + invalid + "/responses").with(as(fixture.manager())))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        for (UUID actor : List.of(fixture.members().get(0), fixture.members().get(1), fixture.otherMembers().get(0), outsider, otherManager)) {
            expectError(actor, mid.id(), fixture.teamId(), 403, "FORBIDDEN");
            expectError(actor, mid.id(), Long.MAX_VALUE, 403, "FORBIDDEN");
        }
        expectError(outsider, Long.MAX_VALUE, fixture.teamId(), 404, "ROUND_NOT_FOUND");
        expectError(fixture.manager(), mid.id(), Long.MAX_VALUE, 404, "TEAM_NOT_FOUND");
        expectError(fixture.manager(), mid.id(), otherTeamId, 403, "FORBIDDEN");
    }

    @Test @DisplayName("DRAFT·OPEN은 차단하고 마감 표시 이후에도 저장 OPEN을 GET으로 변경하지 않는다")
    void requiresStoredClosedWithoutClosingDuringRead() throws Exception {
        // given
        Fixture fixture = fixture();
        mutableClock.set(NOW.plusHours(1));
        EvaluationRoundResponse mid = evaluationRoundService.create(fixture.manager(), fixture.spaceId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, mutableClock.now(), mutableClock.now().plusHours(1)));

        // when / then
        expectError(fixture.manager(), mid.id(), fixture.teamId(), 409, "ROUND_NOT_CLOSED");
        processSchedulesAndGetRound(fixture.manager(), mid.id());
        expectError(fixture.manager(), mid.id(), fixture.teamId(), 409, "ROUND_NOT_CLOSED");
        mutableClock.set(mid.closesAt());
        mockMvc.perform(get("/api/spaces/" + fixture.spaceId() + "/evaluation-rounds").with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value("CLOSED"));
        var before = evaluationData();
        expectError(fixture.manager(), mid.id(), fixture.teamId(), 409, "ROUND_NOT_CLOSED");
        assertThat(evaluationData()).isEqualTo(before);
        evaluationRoundLifecycleWorker.processScheduledRounds();
        response(fixture.manager(), mid.id(), fixture.teamId());
    }

    @Test @DisplayName("조회 시점의 이름을 사용하며 반복 조회가 회차·평가·리포트·감사 기록을 변경하지 않는다")
    void usesCurrentNamesWithoutChangingStoredData() throws Exception {
        // given
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openMid(fixture);
        for (UUID evaluator : fixture.members()) submitResponses(mid.id(), evaluator, fixture.members());
        close(mid);
        UUID renamed = fixture.members().get(1);
        jdbcTemplate.update("UPDATE users SET name=? WHERE id=?", "변경한 현재 이름", renamed);
        var before = evaluationData();

        // when
        JsonNode first = response(fixture.manager(), mid.id(), fixture.teamId());
        JsonNode repeated = response(fixture.manager(), mid.id(), fixture.teamId());

        // then
        assertThat(repeated).isEqualTo(first);
        for (JsonNode row : first.get("responses")) {
            if (row.get("evaluatorId").asText().equals(renamed.toString())) assertThat(row.get("evaluatorName").asText()).isEqualTo("변경한 현재 이름");
            if (row.get("targetId").asText().equals(renamed.toString())) assertThat(row.get("targetName").asText()).isEqualTo("변경한 현재 이름");
        }
        assertThat(evaluationData()).isEqualTo(before);
    }

    @Test @DisplayName("관리자 상세의 평가 원문은 기존 대시보드·팀원 중간 피드백·리포트 응답에 추가하지 않는다")
    void keepsRawResponsesOutOfSummaryEndpoints() throws Exception {
        // given
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openMid(fixture);
        for (UUID evaluator : fixture.members()) submitResponses(mid.id(), evaluator, fixture.members());
        close(mid);

        // when / then
        assertThat(response(fixture.manager(), mid.id(), fixture.teamId()).toString()).contains(SUBMITTED_REASON.split("\n")[0]);
        for (String endpoint : List.of("/api/spaces/" + fixture.spaceId() + "/manager-dashboard", "/api/teams/" + fixture.teamId() + "/mid-feedback")) {
            String body = mockMvc.perform(get(endpoint).with(as(fixture.manager()))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(body).doesNotContain("evaluatorId", "targetId", "reason", "submittedAt", SUBMITTED_REASON.split("\n")[0]);
        }
        String feedback = mockMvc.perform(get("/api/teams/" + fixture.teamId() + "/mid-feedback").with(as(fixture.members().get(0))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(feedback).doesNotContain("evaluatorId", "targetId", "reason", SUBMITTED_REASON.split("\n")[0]);
        mockMvc.perform(get("/api/teams/" + fixture.teamId() + "/report").with(as(fixture.members().get(0))))
                .andExpect(status().isOk()).andExpect(content().string("null"));
        expectError(fixture.members().get(0), mid.id(), fixture.teamId(), 403, "FORBIDDEN");
    }

    private Fixture fixture() {
        UUID manager = user("manager");
        var space = spaceService.createSpace(manager, "프로젝트", null, NOW.minusDays(1), NOW.plusDays(10));
        spaceService.updateTeamBuildingPeriod(manager, space.getId(), NOW.minusHours(1), NOW.plusHours(1), space.getVersion());
        List<UUID> members = IntStream.range(0, 3).mapToObj(index -> user("member" + index)).toList();
        List<UUID> otherMembers = IntStream.range(0, 2).mapToObj(index -> user("other-member" + index)).toList();
        Long teamId = createTeam(space.getId(), members), otherTeamId = createTeam(space.getId(), otherMembers);
        return new Fixture(manager, space.getId(), teamId, members, otherTeamId, otherMembers);
    }

    private Long createTeam(Long spaceId, List<UUID> members) {
        members.forEach(userId -> spaceMembershipRepository.save(new SpaceMembership(spaceId, userId, SpaceMemberRole.USER)));
        Long teamId = teamService.createTeam(members.get(0), spaceId, "팀").id();
        members.stream().skip(1).forEach(userId -> teamMembershipRepository.save(new TeamMembership(teamId, spaceId, userId, TeamMembershipStatus.APPROVED)));
        return teamId;
    }

    private EvaluationRoundResponse openMid(Fixture fixture) {
        mutableClock.set(NOW.plusHours(1));
        var round = evaluationRoundService.create(fixture.manager(), fixture.spaceId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, mutableClock.now(), mutableClock.now().plusHours(1)));
        processSchedulesAndGetRound(fixture.manager(), round.id());
        return round;
    }

    private void close(EvaluationRoundResponse round) {
        mutableClock.set(round.closesAt());
        evaluationRoundLifecycleWorker.processScheduledRounds();
    }

    private void submitResponses(Long roundId, UUID evaluator, List<UUID> members) {
        saveResponses(roundId, evaluator, members, SUBMITTED_REASON);
        peerEvaluationService.submit(evaluator, roundId);
    }

    private void saveResponses(Long roundId, UUID evaluator, List<UUID> members, String reason) {
        members.stream().filter(target -> !target.equals(evaluator)).forEach(target ->
                peerEvaluationService.saveResponse(evaluator, roundId, target, new SavePeerResponseRequest(score(2), reason)));
    }

    private List<List<Map<String, Object>>> evaluationData() {
        List<List<Map<String, Object>>> data = new ArrayList<>();
        for (String table : List.of("evaluation_rounds", "evaluation_round_participants", "peer_evaluations", "contribution_reports", "activity_logs")) {
            data.add(jdbcTemplate.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        }
        return data;
    }

    private JsonNode response(UUID actor, Long roundId, Long teamId) throws Exception {
        return jsonMapper.readTree(mockMvc.perform(get(path(roundId, teamId)).with(as(actor))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private void expectError(UUID actor, Long roundId, Long teamId, int expectedStatus, String code) throws Exception {
        mockMvc.perform(get(path(roundId, teamId)).with(as(actor))).andExpect(status().is(expectedStatus)).andExpect(jsonPath("$.code").value(code));
    }

    private void assertFields(JsonNode node, String... fields) {
        assertThat(node.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder(fields);
    }

    private void assertCounts(JsonNode node, int required, int submitted, int missing) {
        assertThat(node.get("requiredCount").asInt()).isEqualTo(required);
        assertThat(node.get("submittedCount").asInt()).isEqualTo(submitted);
        assertThat(node.get("missingCount").asInt()).isEqualTo(missing);
    }

    private JsonNode target(JsonNode response, UUID userId) {
        for (JsonNode row : response.get("responses")) if (row.get("targetId").asText().equals(userId.toString())) return row;
        throw new AssertionError("대상 응답이 없습니다.");
    }

    private PeerScores score(int value) { return new PeerScores(value, value, value, value); }
    private UUID user(String subject) { return authService.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id(); }
    private String path(Long roundId, Long teamId) { return "/api/evaluation-rounds/" + roundId + "/teams/" + teamId + "/responses"; }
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
