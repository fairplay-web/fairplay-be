package com.fairplay.ai;

import com.fairplay.FairplayApplication;
import com.fairplay.ai.config.AiReviewProperties;
import com.fairplay.ai.dto.AiReviewResponse.FailureCode;
import com.fairplay.ai.dto.AiReviewResponse.Status;
import com.fairplay.ai.service.AiReviewExecutionService;
import com.fairplay.ai.service.AiReviewService;
import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.entity.DeliverableCategory;
import com.fairplay.deliverable.service.DeliverableService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.service.TaskService;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamService;
import java.nio.file.Files;
import java.sql.DriverManager;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

class AiReviewRestartTest {
    @Test @DisplayName("서버 재시작은 처리 중 검토를 중단 실패로 복구하고 아직 시작하지 않은 예약은 보존한다")
    void recoversAfterActualRestartWithoutExternalCall() throws Exception {
        String baseUrl = System.getenv("FAIRPLAY_TEST_DB_URL");
        String username = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_USERNAME", "fairplay_test");
        String password = System.getenv().getOrDefault("FAIRPLAY_TEST_DB_PASSWORD", "");
        String schema = "review_restart_" + UUID.randomUUID().toString().replace("-", "");
        var root = Files.createTempDirectory("fairplay-review-restart-");
        try (var connection = DriverManager.getConnection(baseUrl, username, password); var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + schema);
        }
        String url = baseUrl + (baseUrl.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        String[] args = {"--server.port=0", "--spring.datasource.url=" + url, "--spring.datasource.username=" + username,
                "--spring.datasource.password=" + password, "--spring.flyway.default-schema=" + schema,
                "--app.google.client-id=test-client", "--app.google.client-secret=test-secret", "--app.google.redirect-uri=http://localhost:3000",
                "--app.deliverables.storage-root=" + root, "--app.ai-review.enabled=false", "--app.ai-review.openai-api-key=test-key",
                "--app.ai-review.poll-delay=3600000", "--logging.level.root=WARN", "--spring.main.banner-mode=off"};
        UUID member;
        Long processingTaskId, pendingTaskId, processingReviewId, pendingReviewId;
        try {
            try (ConfigurableApplicationContext first = new SpringApplicationBuilder(FairplayApplication.class).run(args)) {
                first.getBean(AiReviewProperties.class).setEnabled(true);
                AuthService auth = first.getBean(AuthService.class);
                UUID manager = auth.login(new GoogleIdentity("manager", "manager@example.com", "관리자")).id();
                UUID leader = auth.login(new GoogleIdentity("leader", "leader@example.com", "리더")).id();
                member = auth.login(new GoogleIdentity("member", "member@example.com", "담당자")).id();
                SpaceService spaces = first.getBean(SpaceService.class);
                OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
                var space = spaces.createSpace(manager, "프로젝트", null, now.plusDays(1), now.plusDays(30));
                spaces.updateTeamBuildingPeriod(manager, space.getId(), now.minusMinutes(1), now.plusMinutes(5), 0L);
                var memberships = first.getBean(SpaceMembershipRepository.class);
                memberships.save(new SpaceMembership(space.getId(), leader, SpaceMemberRole.USER));
                memberships.save(new SpaceMembership(space.getId(), member, SpaceMemberRole.USER));
                var team = first.getBean(TeamService.class).createTeam(leader, space.getId(), "팀");
                first.getBean(TeamMembershipRepository.class).save(new TeamMembership(team.id(), space.getId(), member, TeamMembershipStatus.APPROVED));
                TaskService tasks = first.getBean(TaskService.class);
                processingTaskId = tasks.createTask(member, team.id(), task(member, leader, now)).id();
                pendingTaskId = tasks.createTask(member, team.id(), task(member, leader, now)).id();
                DeliverableService deliverables = first.getBean(DeliverableService.class);
                for (Long taskId : List.of(processingTaskId, pendingTaskId)) deliverables.create(member, team.id(),
                        new CreateDeliverableRequest(taskId, "결과", null, DeliverableCategory.OTHER, "작성한 결과입니다."));
                AiReviewService reviews = first.getBean(AiReviewService.class);
                processingReviewId = reviews.request(member, processingTaskId).response().id();
                pendingReviewId = reviews.request(member, pendingTaskId).response().id();
                assertThat(first.getBean(AiReviewExecutionService.class).claim().reviewId()).isEqualTo(processingReviewId);
                assertThat(reviews.get(member, processingTaskId).status()).isEqualTo(Status.PROCESSING);
            }
            try (ConfigurableApplicationContext restarted = new SpringApplicationBuilder(FairplayApplication.class).run(args)) {
                AiReviewService reviews = restarted.getBean(AiReviewService.class);
                var interrupted = reviews.get(member, processingTaskId);
                assertThat(interrupted.id()).isEqualTo(processingReviewId);
                assertThat(interrupted.status()).isEqualTo(Status.FAILED);
                assertThat(interrupted.failureCode()).isEqualTo(FailureCode.REVIEW_INTERRUPTED);
                var pending = reviews.get(member, pendingTaskId);
                assertThat(pending.id()).isEqualTo(pendingReviewId);
                assertThat(pending.status()).isEqualTo(Status.PENDING);
            }
        } finally {
            try (var connection = DriverManager.getConnection(baseUrl, username, password); var statement = connection.createStatement()) {
                statement.execute("DROP SCHEMA " + schema + " CASCADE");
            }
            try (var paths = Files.walk(root)) { for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path); }
        }
    }

    private CreateTaskRequest task(UUID member, UUID reviewer, OffsetDateTime now) {
        return new CreateTaskRequest("작업", "결과 정리", 1, (now.plusDays(10)).minusDays(1), now.plusDays(10), List.of(new TaskAssigneeRequest(member, 100)), reviewer);
    }
}
