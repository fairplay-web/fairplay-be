package com.fairplay.evaluation;

import com.fairplay.approval.dto.ApprovalResponse;
import com.fairplay.approval.service.ApprovalService;
import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.dto.DeliverableResponse;
import com.fairplay.deliverable.dto.UpdateDeliverableRequest;
import com.fairplay.deliverable.entity.DeliverableCategory;
import com.fairplay.deliverable.service.DeliverableService;
import com.fairplay.evaluation.dto.PeerScores;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.request.SavePeerResponseRequest;
import com.fairplay.evaluation.dto.response.EvaluationRoundResponse;
import com.fairplay.evaluation.dto.response.MidFeedbackResponse;
import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.service.EvaluationRoundService;
import com.fairplay.evaluation.service.MidFeedbackService;
import com.fairplay.evaluation.service.PeerEvaluationService;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskContributionRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.dto.response.CompletionBlockReason;
import com.fairplay.task.dto.response.TaskResponse;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.service.TaskService;
import com.fairplay.team.dto.response.TeamDetailResponse;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class EvaluationRoundIntegrationTest extends PostgresIntegrationTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-10-03T12:00:00Z");

    @TestConfiguration
    static class MutableTime {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(NOW.toInstant(), ZoneOffset.UTC);
        }
    }

    @Autowired EvaluationRoundService rounds;
    @Autowired PeerEvaluationService peerEvaluations;
    @Autowired MidFeedbackService midFeedback;
    @Autowired ApprovalService approvals;
    @Autowired DeliverableService deliverables;
    @Autowired SpaceService spaces;
    @Autowired TeamService teams;
    @Autowired AuthService auth;
    @Autowired SpaceMembershipRepository memberships;
    @Autowired TaskService tasks;
    @Autowired MutableClock testClock;
    @Autowired ObjectMapper objectMapper;

    @BeforeEach
    void resetClock() {
        testClock.set(NOW);
    }

    @Test
    @DisplayName("MID 개방은 승인 팀원을 고정하고 같은 팀 응답의 최종 제출을 잠근다")
    void opensMidRoundAndLocksSubmittedResponses() {
        Fixture fixture = fixture();
        closeTeamBuilding();
        EvaluationRoundResponse mid = rounds.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, now(), now().plusHours(1)));

        EvaluationRoundResponse opened = rounds.open(fixture.manager(), mid.id());

        assertThat(opened.status()).isEqualTo(EvaluationRoundStatus.OPEN);
        assertThat(opened.participantCount()).isEqualTo(2);
        assertThat(peerEvaluations.getTargets(fixture.leader(), mid.id())).extracting("targetId").containsExactly(fixture.member());

        peerEvaluations.saveResponse(fixture.leader(), mid.id(), fixture.member(),
                new SavePeerResponseRequest(new PeerScores(2, 4, 5, 4), "개선이 필요한 점을 구체적으로 공유했습니다."));
        var submitted = peerEvaluations.submit(fixture.leader(), mid.id());

        assertThat(peerEvaluations.submit(fixture.leader(), mid.id()).submittedAt()).isEqualTo(submitted.submittedAt());
        assertThat(apiCode(() -> peerEvaluations.saveResponse(fixture.leader(), mid.id(), fixture.member(),
                new SavePeerResponseRequest(new PeerScores(5, 5, 5, 5), null))))
                .isEqualTo("PEER_ALREADY_SUBMITTED");
        assertThat(apiCode(() -> teams.createTeam(fixture.manager(), fixture.space().getId(), "추가 팀")))
                .isEqualTo("MEMBERSHIP_LOCKED");
    }

    @Test
    @DisplayName("FINAL 개방은 마감된 MID 참여자 스냅샷을 그대로 복사한다")
    void finalRoundCopiesClosedMidParticipants() {
        Fixture fixture = fixture();
        closeTeamBuilding();
        EvaluationRoundResponse mid = rounds.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, now(), now().plusHours(1)));
        rounds.open(fixture.manager(), mid.id());
        closeRound(mid);

        EvaluationRoundResponse finalRound = rounds.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, now(), now().plusHours(2)));
        EvaluationRoundResponse openedFinal = rounds.open(fixture.manager(), finalRound.id());

        assertThat(openedFinal.status()).isEqualTo(EvaluationRoundStatus.OPEN);
        assertThat(openedFinal.participantCount()).isEqualTo(2);
        assertThat(peerEvaluations.getTargets(fixture.member(), finalRound.id())).extracting("targetId").containsExactly(fixture.leader());
    }

    @Test
    @DisplayName("MID 초안이 있으면 팀빌딩 마감은 MID 시작 시각 이후로 변경할 수 없다")
    void rejectsTeamBuildingPeriodThatConflictsWithDraftMidRound() {
        Fixture fixture = fixture();
        OffsetDateTime midOpensAt = NOW.plusDays(2);
        rounds.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, midOpensAt, midOpensAt.plusDays(1)));
        var current = spaces.getSpace(fixture.manager(), fixture.space().getId());

        assertThat(apiCode(() -> spaces.updateTeamBuildingPeriod(fixture.manager(), fixture.space().getId(),
                NOW.minusHours(1), midOpensAt.plusMinutes(1), current.version())))
                .isEqualTo("EVALUATION_SCHEDULE_CONFLICT");
    }

    @Test
    @DisplayName("MID 마감 뒤 팀 전원 제출이면 본인과 관리자는 수신 평균만 조회한다")
    void returnsMidFeedbackAfterEveryTeamMemberSubmits() {
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openMidRound(fixture);
        peerEvaluations.saveResponse(fixture.leader(), mid.id(), fixture.member(),
                new SavePeerResponseRequest(new PeerScores(2, 4, 5, 4), "개선이 필요한 점을 구체적으로 공유했습니다."));
        peerEvaluations.submit(fixture.leader(), mid.id());
        peerEvaluations.saveResponse(fixture.member(), mid.id(), fixture.leader(),
                new SavePeerResponseRequest(new PeerScores(5, 5, 5, 5), null));
        peerEvaluations.submit(fixture.member(), mid.id());
        closeRound(mid);

        MidFeedbackResponse ownFeedback = midFeedback.getFeedback(fixture.member(), fixture.team().id());
        MidFeedbackResponse managerFeedback = midFeedback.getFeedback(fixture.manager(), fixture.team().id());

        assertThat(ownFeedback.members()).hasSize(1);
        assertThat(ownFeedback.members().get(0).userId()).isEqualTo(fixture.member());
        assertThat(ownFeedback.members().get(0).receivedEvaluationCount()).isEqualTo(1);
        assertThat(ownFeedback.members().get(0).averageScores().taskExecution()).isEqualByComparingTo("2.00");
        assertThat(ownFeedback.members().get(0).improvementGuidance()).hasSize(1);
        assertThat(managerFeedback.members()).extracting("userId").containsExactlyInAnyOrder(fixture.leader(), fixture.member());
    }

    @Test
    @DisplayName("MID가 마감돼도 요청 팀에 미제출자가 있으면 피드백을 제공하지 않는다")
    void rejectsMidFeedbackWhenTeamHasUnsubmittedParticipant() {
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openMidRound(fixture);
        peerEvaluations.saveResponse(fixture.leader(), mid.id(), fixture.member(),
                new SavePeerResponseRequest(new PeerScores(4, 4, 4, 4), null));
        peerEvaluations.submit(fixture.leader(), mid.id());
        closeRound(mid);

        assertThat(apiCode(() -> midFeedback.getFeedback(fixture.manager(), fixture.team().id())))
                .isEqualTo("MID_FEEDBACK_NOT_READY");
    }

    @Test
    @DisplayName("FINAL 작업 마감 뒤에는 작업과 산출물, 완료 승인 쓰기를 막고 조회는 유지한다")
    void blocksWorkWritesAfterFinalDeadlineWhileKeepingReadsAvailable() {
        Fixture fixture = fixture();
        TaskResponse task = tasks.createTask(fixture.leader(), fixture.team().id(), new CreateTaskRequest(
                "작업", "설명", 3, NOW.plusDays(1), List.of(new TaskAssigneeRequest(fixture.leader(), 100)), fixture.member()));
        DeliverableResponse unlinked = deliverables.create(fixture.leader(), fixture.team().id(),
                new CreateDeliverableRequest(null, "공통 산출물", null, DeliverableCategory.DEVELOPMENT, "공통 산출물 본문"));
        deliverables.create(fixture.leader(), fixture.team().id(),
                new CreateDeliverableRequest(task.id(), "작업 산출물", null, DeliverableCategory.DEVELOPMENT, "작업 산출물 본문"));
        TaskResponse inProgress = tasks.updateTask(fixture.leader(), task.id(), new UpdateTaskRequest(
                tasks.getTask(fixture.leader(), task.id()).task().version(), null, null, null, null,
                TaskStatus.IN_PROGRESS, null, null));
        ApprovalResponse pendingApproval = approvals.requestCompletion(fixture.leader(), inProgress.id(), inProgress.version());
        EvaluationRoundResponse finalRound = scheduleFinalRound(fixture);
        testClock.set(finalRound.closesAt());

        assertThat(tasks.getTask(fixture.leader(), task.id()).task().completionBlockReason())
                .isEqualTo(CompletionBlockReason.WORK_PERIOD_CLOSED);
        assertThat(apiCode(() -> tasks.updateTask(fixture.leader(), task.id(),
                new UpdateTaskRequest(0L, "수정", null, null, null, null, null, null))))
                .isEqualTo("TASK_WORK_CLOSED");
        assertThat(apiCode(() -> tasks.createTask(fixture.leader(), fixture.team().id(), new CreateTaskRequest(
                "새 작업", "설명", 3, NOW.plusDays(1), List.of(new TaskAssigneeRequest(fixture.leader(), 100)), fixture.member()))))
                .isEqualTo("TASK_WORK_CLOSED");
        assertThat(apiCode(() -> tasks.updateContribution(fixture.leader(), task.id(), contributionUpdate(task.version()))))
                .isEqualTo("TASK_WORK_CLOSED");
        assertThat(apiCode(() -> tasks.deleteTask(fixture.leader(), task.id(), task.version())))
                .isEqualTo("TASK_WORK_CLOSED");
        assertThat(apiCode(() -> deliverables.create(fixture.leader(), fixture.team().id(),
                new CreateDeliverableRequest(null, "새 산출물", null, DeliverableCategory.DEVELOPMENT, "새 산출물 본문"))))
                .isEqualTo("TASK_WORK_CLOSED");
        assertThat(apiCode(() -> deliverables.update(fixture.leader(), unlinked.id(), deliverableUpdate(unlinked.version()), null)))
                .isEqualTo("TASK_WORK_CLOSED");
        assertThat(apiCode(() -> deliverables.delete(fixture.leader(), unlinked.id(), unlinked.version())))
                .isEqualTo("TASK_WORK_CLOSED");
        assertThat(apiCode(() -> approvals.requestCompletion(fixture.leader(), task.id(), inProgress.version())))
                .isEqualTo("TASK_WORK_CLOSED");
        assertThat(apiCode(() -> approvals.approve(fixture.member(), pendingApproval.id())))
                .isEqualTo("TASK_WORK_CLOSED");
        assertThat(apiCode(() -> approvals.reject(fixture.member(), pendingApproval.id(), "반려 사유를 충분히 설명합니다.")))
                .isEqualTo("TASK_WORK_CLOSED");
    }

    private Fixture fixture() {
        UUID manager = user("manager");
        UUID leader = user("leader");
        UUID member = user("member");
        Space space = spaces.createSpace(manager, "공간", null, NOW.plusDays(30), NOW.plusDays(60));
        spaces.updateTeamBuildingPeriod(manager, space.getId(), NOW.minusDays(1), NOW.plusHours(1), space.getVersion());
        memberships.save(new SpaceMembership(space.getId(), leader, SpaceMemberRole.USER));
        memberships.save(new SpaceMembership(space.getId(), member, SpaceMemberRole.USER));
        TeamDetailResponse team = teams.createTeam(leader, space.getId(), "팀");
        TeamMembership application = teams.apply(member, team.id());
        teams.decideApplication(leader, application.getId(), TeamMembershipStatus.APPROVED);
        return new Fixture(manager, leader, member, space, team);
    }

    private UUID user(String subject) {
        return auth.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id();
    }

    private void closeTeamBuilding() { testClock.set(NOW.plusHours(1)); }

    private EvaluationRoundResponse openMidRound(Fixture fixture) {
        closeTeamBuilding();
        EvaluationRoundResponse mid = rounds.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, now(), now().plusHours(1)));
        rounds.open(fixture.manager(), mid.id());
        return mid;
    }

    private EvaluationRoundResponse scheduleFinalRound(Fixture fixture) {
        OffsetDateTime midOpensAt = NOW.plusHours(2);
        EvaluationRoundResponse mid = rounds.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, midOpensAt, midOpensAt.plusHours(1)));
        return rounds.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, mid.closesAt(), mid.closesAt().plusHours(1)));
    }

    private void closeRound(EvaluationRoundResponse round) { testClock.set(round.closesAt()); }
    private OffsetDateTime now() { return OffsetDateTime.now(testClock); }

    private UpdateTaskContributionRequest contributionUpdate(Long version) {
        UpdateTaskContributionRequest request = new UpdateTaskContributionRequest();
        request.setExpectedVersion(version);
        request.setContributionDescription("기여 내용을 충분히 작성했습니다.");
        return request;
    }

    private UpdateDeliverableRequest deliverableUpdate(Long version) {
        try {
            return objectMapper.readValue("{\"expectedVersion\":" + version
                    + ",\"description\":\"수정한 산출물 설명입니다.\"}", UpdateDeliverableRequest.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private String apiCode(ThrowingCall call) {
        try {
            call.run();
            return "OK";
        } catch (ApiException exception) {
            return exception.getCode();
        }
    }

    @FunctionalInterface
    private interface ThrowingCall {
        void run();
    }

    private record Fixture(UUID manager, UUID leader, UUID member, Space space, TeamDetailResponse team) {
    }

    private static final class MutableClock extends Clock {
        private volatile Instant currentInstant;
        private final ZoneId zone;

        private MutableClock(Instant currentInstant, ZoneId zone) {
            this.currentInstant = currentInstant;
            this.zone = zone;
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(currentInstant, zone);
        }

        @Override
        public Instant instant() {
            return currentInstant;
        }

        private void set(OffsetDateTime time) {
            currentInstant = time.toInstant();
        }
    }
}
