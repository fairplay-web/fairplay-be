package com.fairplay.approval;

import com.fairplay.approval.entity.ApprovalStatus;
import com.fairplay.approval.service.ApprovalService;
import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.dto.UpdateDeliverableRequest;
import com.fairplay.deliverable.entity.DeliverableCategory;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.service.DeliverableService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskContributionRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.dto.response.TaskResponse;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.task.service.TaskService;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class ApprovalIntegrationTest extends PostgresIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-10-03T12:00:00Z");
    @Autowired ApprovalService approvals;
    @Autowired TaskService tasks;
    @Autowired TaskRepository taskRepository;
    @Autowired TeamRepository teamRepository;
    @Autowired AuthService auth;
    @Autowired SpaceService spaces;
    @Autowired TeamService teams;
    @Autowired TeamMembershipRepository teamMembers;
    @Autowired SpaceMembershipRepository spaceMembers;
    @Autowired DeliverableService deliverables;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired MockMvc mvc;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean Clock clock;
    private Fixture fixture;

    @BeforeEach
    void prepareTeam() {
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(clock.instant()).thenReturn(NOW);
        UUID manager = user("manager"), leader = user("leader"), deputy = user("deputy"), member = user("member"),
                reviewer = user("reviewer"), pending = user("pending"), outsider = user("outsider");
        var space = spaces.createSpace(manager, "공간", null, at("2026-11-01T00:00:00Z"), at("2026-12-01T00:00:00Z"));
        spaces.updateTeamBuildingPeriod(manager, space.getId(), at("2026-10-02T00:00:00Z"), at("2026-10-04T00:00:00Z"), 0L);
        for (UUID userId : List.of(leader, deputy, member, reviewer, pending, outsider)) {
            spaceMembers.save(new SpaceMembership(space.getId(), userId, SpaceMemberRole.USER));
        }
        var team = teams.createTeam(leader, space.getId(), "팀");
        for (UUID userId : List.of(deputy, member, reviewer)) {
            teamMembers.save(new TeamMembership(team.id(), space.getId(), userId, TeamMembershipStatus.APPROVED));
        }
        teamMembers.save(new TeamMembership(team.id(), space.getId(), pending, TeamMembershipStatus.PENDING));
        teams.assignDeputy(leader, team.id(), deputy);
        var otherTeam = teams.createTeam(outsider, space.getId(), "다른 팀");
        fixture = new Fixture(space.getId(), team.id(), otherTeam.id(), manager, leader, deputy, member, reviewer, pending, outsider);
    }

    @Test @DisplayName("완료 요청·승인은 작업 상태·버전·기본 이력을 함께 저장한다")
    void approvesWithExactDtosAndHistory() throws Exception {
        TaskResponse task = activeTask(fixture.member);
        String requestBody = mapper.writeValueAsString(Map.of("expectedVersion", task.version()));
        var requested = mvc.perform(post("/api/tasks/" + task.id() + "/completion-requests")
                .with(as(fixture.member)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(requestBody))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.reviewerId").value(fixture.reviewer.toString())).andReturn();
        var request = mapper.readTree(requested.getResponse().getContentAsString());
        assertThat(request.properties()).extracting(entry -> entry.getKey()).containsExactlyInAnyOrder(
                "id", "taskId", "status", "requesterId", "reviewerId", "reason", "requestedAt", "decidedAt");
        Long approvalId = request.get("id").asLong();
        mvc.perform(get("/api/tasks/" + task.id()).with(as(fixture.member)))
                .andExpect(jsonPath("$.approvalStatus").value("PENDING"))
                .andExpect(jsonPath("$.task.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.task.version").value(task.version() + 1));
        var approved = mvc.perform(post("/api/approvals/" + approvalId + "/approve").with(as(fixture.reviewer)).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.decidedAt").value("2026-10-03T12:00:00Z")).andReturn();
        assertThat(mapper.readTree(approved.getResponse().getContentAsString()).properties()).extracting(entry -> entry.getKey()).containsExactlyInAnyOrder(
                "id", "taskId", "status", "requesterId", "reviewerId", "reason", "requestedAt", "decidedAt");
        assertThat(current(task.id()).status()).isEqualTo(TaskStatus.DONE);
        assertThat(current(task.id()).version()).isEqualTo(task.version() + 2);
        assertThat(jdbc.queryForObject("SELECT task_version FROM task_approvals", Long.class)).isEqualTo(task.version());
    }

    @Test @DisplayName("완료 요청에는 해당 작업의 산출물이 필요하며 팀 공용 자료로 대체할 수 없다")
    void requiresDeliverableLinkedToTask() throws Exception {
        // given
        TaskResponse created = tasks.createTask(fixture.member, fixture.team, new CreateTaskRequest("작업", "결과를 정리합니다", 3,
                (at("2026-10-10T00:00:00Z")).minusDays(1),
                at("2026-10-10T00:00:00Z"), List.of(new TaskAssigneeRequest(fixture.member, 100)), fixture.reviewer));
        TaskResponse active = tasks.updateTask(fixture.member, created.id(), new UpdateTaskRequest(created.version(),
                null, null, null, null, null, TaskStatus.IN_PROGRESS, null, null));
        String path = "/api/tasks/" + active.id() + "/completion-requests";
        String body = mapper.writeValueAsString(Map.of("expectedVersion", active.version()));

        // when / then
        assertThat(active.completionBlockReason().name()).isEqualTo("DELIVERABLE_REQUIRED");
        mvc.perform(post(path).with(as(fixture.member)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DELIVERABLE_REQUIRED"));
        deliverables.create(fixture.member, fixture.team, new CreateDeliverableRequest(null, "팀 공용 자료", null,
                DeliverableCategory.DEVELOPMENT, "작업과 연결하지 않은 자료입니다."));
        assertCode(() -> approvals.requestCompletion(fixture.member, active.id(), active.version()), "DELIVERABLE_REQUIRED");
        assertThat(current(active.id()).status()).isEqualTo(TaskStatus.IN_PROGRESS);
        assertThat(current(active.id()).version()).isEqualTo(active.version());
        assertThat(approvals.getHistory(fixture.member, active.id())).isEmpty();

        deliverables.create(fixture.member, fixture.team, new CreateDeliverableRequest(active.id(), "작업 결과", null,
                DeliverableCategory.DEVELOPMENT, "작업 설명에 따른 결과를 작성했습니다."));
        TaskResponse ready = current(active.id());
        assertThat(ready.completionBlockReason()).isNull();
        Long approvalId = approvals.requestCompletion(fixture.member, ready.id(), ready.version()).id();
        approvals.approve(fixture.reviewer, approvalId);
        assertThat(current(ready.id()).status()).isEqualTo(TaskStatus.DONE);
    }

    @Test @DisplayName("완료 요청은 유효한 연결 산출물의 개수로 차단하지 않는다")
    void acceptsMultipleLinkedDeliverables() {
        // given
        TaskResponse task = activeTask(fixture.member);
        for (int index = 1; index <= 10; index++) {
            deliverables.create(fixture.member, fixture.team, new CreateDeliverableRequest(task.id(), "결과 " + index, null,
                    DeliverableCategory.DEVELOPMENT, "작업 결과의 세부 내용을 정리했습니다."));
        }

        // when
        TaskResponse ready = current(task.id());
        Long approvalId = approvals.requestCompletion(fixture.member, ready.id(), ready.version()).id();
        approvals.approve(fixture.reviewer, approvalId);

        // then
        assertThat(ready.completionBlockReason()).isNull();
        assertThat(current(task.id()).status()).isEqualTo(TaskStatus.DONE);
    }

    @Test @DisplayName("지정 승인자만 처리하고 관리자·타 팀·대기 팀원·요청자 자기 처리를 차단한다")
    void restrictsRequestsAndDecisions() {
        TaskResponse task = activeTask(fixture.member);
        for (UUID userId : List.of(fixture.leader, fixture.deputy, fixture.reviewer, fixture.manager, fixture.pending, fixture.outsider)) {
            assertCode(() -> approvals.requestCompletion(userId, task.id(), task.version()), "FORBIDDEN");
        }
        Long approvalId = approvals.requestCompletion(fixture.member, task.id(), task.version()).id();
        for (UUID userId : List.of(fixture.leader, fixture.deputy, fixture.member, fixture.manager, fixture.pending, fixture.outsider)) {
            assertCode(() -> approvals.approve(userId, approvalId), "FORBIDDEN");
            assertCode(() -> approvals.reject(userId, approvalId, "완료 조건 확인 후 보완해주세요"), "FORBIDDEN");
        }
        assertThat(current(task.id()).status()).isEqualTo(TaskStatus.PENDING_APPROVAL);
    }

    @Test @DisplayName("전원 담당 리더·부리더 예외를 요청에 고정하고 부리더 교체 후에도 유지한다")
    void freezesAllAssignedDeputyException() {
        TaskResponse task = activeTaskWithReviewer(fixture.deputy, fixture.leader, fixture.deputy, fixture.member, fixture.reviewer);
        assertCode(() -> approvals.requestCompletion(fixture.deputy, task.id(), task.version()), "REVIEWER_IS_REQUESTER");
        writeAllContributions(task.id());
        Long approvalId = approvals.requestCompletion(fixture.member, task.id(), current(task.id()).version()).id();
        teams.assignDeputy(fixture.leader, fixture.team, fixture.reviewer);
        assertThat(approvals.getReviewRequests(fixture.deputy, fixture.team, ApprovalStatus.PENDING)).hasSize(1);
        assertThat(approvals.getReviewRequests(fixture.reviewer, fixture.team, ApprovalStatus.PENDING)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT reviewer_selection_type FROM task_approvals", String.class))
                .isEqualTo("ALL_ASSIGNED_DEPUTY");
        assertThat(approvals.approve(fixture.deputy, approvalId).status()).isEqualTo(ApprovalStatus.APPROVED);
    }

    @Test @DisplayName("전원 담당 리더 예외에서도 다른 담당자만 요청하며 담당 일반 팀원은 예외 승인이 불가하다")
    void validatesAllAssignedLeaderAndChangedEligibility() {
        TaskResponse task = activeTaskWithReviewer(fixture.leader, fixture.leader, fixture.deputy, fixture.member, fixture.reviewer);
        writeAllContributions(task.id());
        assertCode(() -> approvals.requestCompletion(fixture.leader, task.id(), current(task.id()).version()), "REVIEWER_IS_REQUESTER");
        Long approvalId = approvals.requestCompletion(fixture.member, task.id(), current(task.id()).version()).id();
        assertThat(jdbc.queryForObject("SELECT reviewer_selection_type FROM task_approvals", String.class)).isEqualTo("ALL_ASSIGNED_LEADER");
        approvals.reject(fixture.leader, approvalId, "실제 수행 설명에 맞게 배분을 보완해주세요");
        jdbc.update("UPDATE tasks SET completion_reviewer_id=? WHERE id=?", fixture.member, task.id());
        assertCode(() -> approvals.requestCompletion(fixture.reviewer, task.id(), current(task.id()).version()), "REVIEWER_UNAVAILABLE");
    }

    @Test @DisplayName("공동 담당자 설명 누락을 안내·검증하고 단독 담당자는 선택 사항이다")
    void requiresAllJointContributions() {
        TaskResponse joint = activeTask(fixture.member, fixture.deputy);
        assertThat(joint.completionBlockReason().name()).isEqualTo("CONTRIBUTION_DESCRIPTION_REQUIRED");
        assertCode(() -> approvals.requestCompletion(fixture.member, joint.id(), joint.version()), "CONTRIBUTION_DESCRIPTION_REQUIRED");
        contribute(fixture.member, joint.id(), "실제 로그인 API와 오류 처리를 구현했습니다");
        assertCode(() -> approvals.requestCompletion(fixture.member, joint.id(), current(joint.id()).version()), "CONTRIBUTION_DESCRIPTION_REQUIRED");
        contribute(fixture.deputy, joint.id(), "통합 테스트와 정책 검증을 수행했습니다");
        assertThat(current(joint.id()).completionBlockReason()).isNull();
        approvals.requestCompletion(fixture.member, joint.id(), current(joint.id()).version());
        TaskResponse single = activeTask(fixture.member);
        approvals.requestCompletion(fixture.member, single.id(), single.version());
        assertThat(count("task_approvals")).isEqualTo(2);
    }

    @Test @DisplayName("개인 수행 설명은 본인만 작성하며 null 비움·같은 값·실제 변경의 시각 규칙을 지킨다")
    void contributesWithOwnershipAndActivityRules() throws Exception {
        TaskResponse task = activeTask(fixture.member, fixture.deputy);
        contribute(fixture.member, task.id(), "  실제 로그인 API와 오류 처리를 구현했습니다  ");
        OffsetDateTime changedAt = tasks.getTask(fixture.member, task.id()).contributions().stream()
                .filter(contribution -> contribution.userId().equals(fixture.member)).findFirst().orElseThrow().contributionUpdatedAt();
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        var same = tasks.updateContribution(fixture.member, task.id(), contributionRequest(current(task.id()).version(), "실제 로그인 API와 오류 처리를 구현했습니다"));
        assertThat(same.contributionUpdatedAt()).isEqualTo(changedAt);
        assertThat(current(task.id()).lastActivityAt().toInstant()).isEqualTo(NOW);
        var cleared = tasks.updateContribution(fixture.member, task.id(), contributionRequest(same.version(), null));
        assertThat(cleared.contributionDescription()).isNull();
        assertThat(cleared.contributionUpdatedAt()).isNull();
        assertThat(current(task.id()).lastActivityAt().toInstant()).isEqualTo(NOW.plusSeconds(60));
        for (UUID userId : List.of(fixture.leader, fixture.reviewer, fixture.manager, fixture.pending, fixture.outsider)) {
            assertCode(() -> contribute(userId, task.id(), "다른 사람 대신 수행 내용을 작성합니다"), "FORBIDDEN");
        }
        var details = mvc.perform(get("/api/tasks/" + task.id()).with(as(fixture.member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.contributions.length()").value(2)).andReturn();
        var contributions = mapper.readTree(details.getResponse().getContentAsString()).get("contributions");
        assertThat(contributions.get(0).get("userId").asText()).isLessThan(contributions.get(1).get("userId").asText());
        assertThat(jdbc.queryForObject("SELECT after_json::text FROM activity_logs WHERE action='TASK_CONTRIBUTION_UPDATED' LIMIT 1", String.class))
                .contains("changedField").doesNotContain("로그인 API", "실제 수행");
    }

    @Test @DisplayName("수행 설명 DTO는 필드 생략·공백·길이·타인 지정·버전과 CSRF를 검증한다")
    void validatesContributionDtoAndSecurity() throws Exception {
        TaskResponse task = activeTask(fixture.member);
        String path = "/api/tasks/" + task.id() + "/contribution";
        for (String body : List.of("{}", "{\"expectedVersion\":1}", "{\"expectedVersion\":-1,\"contributionDescription\":null}",
                "{\"expectedVersion\":1,\"contributionDescription\":\"         \"}",
                mapper.writeValueAsString(Map.of("expectedVersion", 1, "contributionDescription", "가".repeat(9))),
                mapper.writeValueAsString(Map.of("expectedVersion", 1, "contributionDescription", "가".repeat(1001))),
                "{\"expectedVersion\":1,\"contributionDescription\":null,\"userId\":\"" + fixture.deputy + "\"}")) {
            mvc.perform(patch(path).with(as(fixture.member)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mvc.perform(patch(path).with(as(fixture.member)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedVersion\":1,\"contributionDescription\":null}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
        contribute(fixture.member, task.id(), "가".repeat(10));
        contribute(fixture.member, task.id(), "가".repeat(1000));
        assertCode(() -> tasks.updateContribution(fixture.member, task.id(), contributionRequest(1L, null)), "VERSION_CONFLICT");
    }

    @Test @DisplayName("담당 배분 수정은 유지자의 수행 설명을 보존하고 신규·제외 담당자는 각각 초기화·제거한다")
    void preservesContributionsWhenAllocationChanges() {
        TaskResponse task = activeTask(fixture.member, fixture.deputy);
        contribute(fixture.member, task.id(), "API 구현과 오류 처리를 수행했습니다");
        contribute(fixture.deputy, task.id(), "통합 테스트를 작성하고 수행했습니다");
        var revised = tasks.updateTask(fixture.member, task.id(), new UpdateTaskRequest(current(task.id()).version(),
                null, null, null, null, null, null,
                List.of(new TaskAssigneeRequest(fixture.member, 60), new TaskAssigneeRequest(fixture.leader, 40)), null));
        var contributions = tasks.getTask(fixture.member, task.id()).contributions();
        assertThat(contributions).hasSize(2);
        assertThat(contributions.stream().filter(contribution -> contribution.userId().equals(fixture.member)).findFirst().orElseThrow()
                .contributionDescription()).isEqualTo("API 구현과 오류 처리를 수행했습니다");
        assertThat(contributions.stream().filter(contribution -> contribution.userId().equals(fixture.leader)).findFirst().orElseThrow()
                .contributionDescription()).isNull();
        assertThat(revised.completionBlockReason().name()).isEqualTo("CONTRIBUTION_DESCRIPTION_REQUIRED");
    }

    @Test @DisplayName("반려 후 자료 수정·제거·재요청에도 기본 이력과 사유는 보존하고 작업 개별 삭제는 막는다")
    void retainsHistoryAcrossRejectionAndResubmission() throws Exception {
        TaskResponse task = activeTask(fixture.member);
        var deliverable = deliverables.create(fixture.member, fixture.team, new CreateDeliverableRequest(task.id(), "결과", null,
                DeliverableCategory.DEVELOPMENT, "현재 결과"));
        Long first = approvals.requestCompletion(fixture.member, task.id(), current(task.id()).version()).id();
        approvals.reject(fixture.reviewer, first, "  완료 조건과 오류 처리를 보완해주세요  ");
        deliverables.update(fixture.member, deliverable.id(), mapper.readValue("{\"expectedVersion\":0,\"text\":\"보완 결과\"}", UpdateDeliverableRequest.class), null);
        deliverables.delete(fixture.member, deliverable.id(), 1L);
        assertCode(() -> tasks.deleteTask(fixture.leader, task.id(), current(task.id()).version()), "TASK_HISTORY_EXISTS");
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        Long second = approvals.requestCompletion(fixture.member, task.id(), current(task.id()).version()).id();
        assertThat(second).isGreaterThan(first);
        assertThat(approvals.reject(fixture.reviewer, first, "반복 요청에 다른 사유를 입력했습니다").reason()).isEqualTo("완료 조건과 오류 처리를 보완해주세요");
        assertThat(current(task.id()).status()).isEqualTo(TaskStatus.PENDING_APPROVAL);
        var response = mvc.perform(get("/api/tasks/" + task.id() + "/approvals").with(as(fixture.leader)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(second))
                .andExpect(jsonPath("$[1].reason").value("완료 조건과 오류 처리를 보완해주세요")).andReturn();
        var history = mapper.readTree(response.getResponse().getContentAsString());
        for (var approval : history) {
            assertThat(approval.properties()).extracting(entry -> entry.getKey()).containsExactlyInAnyOrder(
                    "id", "taskId", "status", "requesterId", "reviewerId", "reason", "requestedAt", "decidedAt");
        }
    }

    @Test @DisplayName("동일 결정 반복은 기존 결과만 반환하고 반대 결정은 충돌하며 감사 기록은 중복되지 않는다")
    void handlesIdempotentDecisions() {
        TaskResponse task = activeTask(fixture.member);
        Long approvalId = approvals.requestCompletion(fixture.member, task.id(), task.version()).id();
        var first = approvals.approve(fixture.reviewer, approvalId);
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        assertThat(approvals.approve(fixture.reviewer, approvalId)).isEqualTo(first);
        assertCode(() -> approvals.reject(fixture.reviewer, approvalId, "반대 결정을 요청하는 상황입니다"), "APPROVAL_ALREADY_DECIDED");
        assertThat(current(task.id()).version()).isEqualTo(task.version() + 2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM activity_logs WHERE action='TASK_COMPLETION_APPROVED'", Long.class)).isEqualTo(1);
    }

    @Test @DisplayName("목록은 나에게 지정된 요청만 반환하며 상태 필터와 최신 요청 순서를 지킨다")
    void listsOnlyOwnReviewRequests() throws Exception {
        TaskResponse first = activeTask(fixture.member), second = activeTask(fixture.member);
        Long firstId = approvals.requestCompletion(fixture.member, first.id(), first.version()).id();
        Long secondId = approvals.requestCompletion(fixture.member, second.id(), second.version()).id();
        assertThat(approvals.getReviewRequests(fixture.reviewer, fixture.team, ApprovalStatus.PENDING)
                .stream().map(response -> response.id()).toList()).containsExactly(secondId, firstId);
        assertThat(approvals.getReviewRequests(fixture.member, fixture.team, ApprovalStatus.PENDING)).isEmpty();
        assertThat(approvals.getReviewRequests(fixture.leader, fixture.team, ApprovalStatus.PENDING)).isEmpty();
        approvals.reject(fixture.reviewer, firstId, "최신 산출물을 보완하고 재요청해주세요");
        mvc.perform(get("/api/teams/" + fixture.team + "/approvals").with(as(fixture.reviewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(secondId));
        mvc.perform(get("/api/teams/" + fixture.team + "/approvals?status=REJECTED").with(as(fixture.reviewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(firstId));
        assertCode(() -> approvals.getReviewRequests(fixture.manager, fixture.team, ApprovalStatus.PENDING), "FORBIDDEN");
        assertCode(() -> approvals.getHistory(fixture.outsider, first.id()), "FORBIDDEN");
    }

    @Test @DisplayName("완료 요청은 최신 버전·진행 상태·현재 승인자 소속·최소 팀 인원을 다시 검사한다")
    void revalidatesCompletionPrerequisites() {
        TaskResponse task = activeTask(fixture.member);
        assertCode(() -> approvals.requestCompletion(fixture.member, task.id(), 0L), "VERSION_CONFLICT");
        jdbc.update("UPDATE tasks SET completion_reviewer_id=? WHERE id=?", fixture.pending, task.id());
        assertCode(() -> approvals.requestCompletion(fixture.member, task.id(), task.version()), "REVIEWER_UNAVAILABLE");
        jdbc.update("UPDATE tasks SET completion_reviewer_id=? WHERE id=?", fixture.reviewer, task.id());
        jdbc.update("UPDATE team_memberships SET status='REJECTED' WHERE team_id=? AND user_id<>?", fixture.team, fixture.member);
        assertCode(() -> approvals.requestCompletion(fixture.member, task.id(), task.version()), "INSUFFICIENT_TEAM_MEMBERS");
        assertCode(() -> contribute(fixture.member, task.id(), "실제 수행 내용을 충분히 작성했습니다"), "INSUFFICIENT_TEAM_MEMBERS");
        assertThat(count("task_approvals")).isZero();
    }

    @Test @DisplayName("PENDING과 DONE은 작업·수행 설명·연결 산출물 등록/수정/삭제를 모두 차단한다")
    void locksCurrentReviewMaterials() throws Exception {
        TaskResponse task = activeTask(fixture.member);
        var deliverable = deliverables.create(fixture.member, fixture.team, new CreateDeliverableRequest(task.id(), "결과", null,
                DeliverableCategory.DEVELOPMENT, "현재 결과"));
        Long approvalId = approvals.requestCompletion(fixture.member, task.id(), current(task.id()).version()).id();
        for (boolean approved : List.of(false, true)) {
            if (approved) approvals.approve(fixture.reviewer, approvalId);
            assertCode(() -> contribute(fixture.member, task.id(), "검토 도중 수행 내용을 변경합니다"), "TASK_LOCKED");
            assertCode(() -> tasks.updateTask(fixture.member, task.id(), new UpdateTaskRequest(current(task.id()).version(),
                    "변경", null, null, null, null, null, null, null)), "TASK_LOCKED");
            assertCode(() -> tasks.updateTask(fixture.member, task.id(), new UpdateTaskRequest(current(task.id()).version(), null, null, null, null, null, null, null, fixture.leader)), "TASK_LOCKED");
            assertCode(() -> deliverables.create(fixture.member, fixture.team, new CreateDeliverableRequest(task.id(), "추가", null,
                    DeliverableCategory.DEVELOPMENT, "추가 자료")), "TASK_LOCKED");
            assertCode(() -> deliverables.update(fixture.member, deliverable.id(), mapper.readValue("{\"expectedVersion\":0,\"title\":\"수정\"}", UpdateDeliverableRequest.class), null), "TASK_LOCKED");
            assertCode(() -> deliverables.delete(fixture.member, deliverable.id(), 0L), "TASK_LOCKED");
        }
    }

    @Test @DisplayName("DTO·조회 오류는 알 수 없는 필드·승인자 임의 지정·CSRF·없는 대상·잘못된 상태를 구분한다")
    void validatesHttpErrors() throws Exception {
        TaskResponse task = activeTask(fixture.member);
        String path = "/api/tasks/" + task.id() + "/completion-requests";
        for (String body : List.of("{}", "{\"expectedVersion\":-1}", "{\"expectedVersion\":null}",
                "{\"expectedVersion\":1,\"unexpectedField\":\"값\"}", "{\"expectedVersion\":1,\"reviewerId\":\"" + fixture.leader + "\"}")) {
            mvc.perform(post(path).with(as(fixture.member)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mvc.perform(post(path).with(as(fixture.member)).contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":1}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
        mvc.perform(get("/api/teams/" + fixture.team + "/approvals?status=UNKNOWN").with(as(fixture.reviewer)))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/tasks/99999999/approvals").with(as(fixture.member)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TASK_NOT_FOUND"));
        mvc.perform(get("/api/teams/99999999/approvals").with(as(fixture.member)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
        mvc.perform(post("/api/approvals/99999999/approve").with(as(fixture.reviewer)).with(csrf()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("APPROVAL_NOT_FOUND"));
        mvc.perform(get("/api/tasks/" + task.id() + "/approvals")).andExpect(status().isUnauthorized());
    }

    @Test @DisplayName("반려 사유는 앞뒤 공백 제거 후 10~500자이며 경계·누락을 검증한다")
    void validatesRejectionReason() throws Exception {
        TaskResponse task = activeTask(fixture.member);
        Long approvalId = approvals.requestCompletion(fixture.member, task.id(), task.version()).id();
        for (String body : List.of("{}", "{\"reason\":null}", "{\"reason\":\"         \"}",
                mapper.writeValueAsString(Map.of("reason", "가".repeat(9))),
                mapper.writeValueAsString(Map.of("reason", "가".repeat(501))))) {
            mvc.perform(post("/api/approvals/" + approvalId + "/reject").with(as(fixture.reviewer)).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
        }
        var rejected = approvals.reject(fixture.reviewer, approvalId, "  " + "가".repeat(500) + "  ");
        assertThat(rejected.reason()).hasSize(500);
        TaskResponse another = activeTask(fixture.member);
        Long anotherId = approvals.requestCompletion(fixture.member, another.id(), another.version()).id();
        assertThat(approvals.reject(fixture.reviewer, anotherId, "가".repeat(10)).reason()).hasSize(10);
    }

    @Test @DisplayName("동시 완료 요청은 작업당 하나만 생성한다")
    void serializesConcurrentCompletionRequests() throws Exception {
        TaskResponse task = activeTask(fixture.member);
        assertThat(race(() -> approvals.requestCompletion(fixture.member, task.id(), task.version()),
                () -> approvals.requestCompletion(fixture.member, task.id(), task.version())))
                .containsExactlyInAnyOrder("SUCCESS", "VERSION_CONFLICT");
        assertThat(count("task_approvals")).isEqualTo(1);
    }

    @Test @DisplayName("동시 승인·반려는 한 최종 결정만 확정한다")
    void serializesOppositeDecisions() throws Exception {
        TaskResponse task = activeTask(fixture.member);
        Long approvalId = approvals.requestCompletion(fixture.member, task.id(), task.version()).id();
        assertThat(race(() -> approvals.approve(fixture.reviewer, approvalId),
                () -> approvals.reject(fixture.reviewer, approvalId, "산출물 완료 조건을 추가 보완해주세요")))
                .containsExactlyInAnyOrder("SUCCESS", "APPROVAL_ALREADY_DECIDED");
        assertThat(current(task.id()).version()).isEqualTo(task.version() + 2);
    }

    @Test @DisplayName("동시 동일 승인은 멱등하게 성공하고 결정과 감사 기록은 한 번만 저장한다")
    void serializesIdenticalApprovals() throws Exception {
        TaskResponse task = activeTask(fixture.member);
        Long approvalId = approvals.requestCompletion(fixture.member, task.id(), task.version()).id();
        assertThat(race(() -> approvals.approve(fixture.reviewer, approvalId), () -> approvals.approve(fixture.reviewer, approvalId)))
                .containsOnly("SUCCESS");
        assertThat(current(task.id()).version()).isEqualTo(task.version() + 2);
    }

    @Test @DisplayName("완료 요청과 개인 설명 변경은 같은 작업 잠금·버전으로 경합을 처리한다")
    void serializesContributionAndCompletion() throws Exception {
        TaskResponse task = activeTask(fixture.member, fixture.deputy);
        writeAllContributions(task.id());
        Long version = current(task.id()).version();
        assertThat(race(() -> approvals.requestCompletion(fixture.member, task.id(), version),
                () -> tasks.updateContribution(fixture.member, task.id(), contributionRequest(version, "새로운 실제 수행 내용을 작성합니다"))))
                .containsExactlyInAnyOrder("SUCCESS", "VERSION_CONFLICT");
    }

    @Test @DisplayName("완료 요청과 연결 자료 수정은 검토 자료를 잠그거나 요청 버전 충돌로 처리한다")
    void serializesDeliverableAndCompletion() throws Exception {
        TaskResponse task = activeTask(fixture.member);
        var deliverable = deliverables.create(fixture.member, fixture.team, new CreateDeliverableRequest(task.id(), "결과", null,
                DeliverableCategory.DEVELOPMENT, "원본"));
        Long version = current(task.id()).version();
        var update = mapper.readValue("{\"expectedVersion\":0,\"text\":\"검토 전 변경\"}", UpdateDeliverableRequest.class);
        List<String> results = race(() -> approvals.requestCompletion(fixture.member, task.id(), version),
                () -> deliverables.update(fixture.member, deliverable.id(), update, null));
        assertThat(results.stream().filter("SUCCESS"::equals).count()).isEqualTo(1);
        assertThat(results).anyMatch(result -> result.equals("VERSION_CONFLICT") || result.equals("TASK_LOCKED"));
    }

    @Test @DisplayName("감사 기록 실패 시 완료 요청·수행 설명·작업 버전을 모두 롤백한다")
    void rollsBackRequiredAuditFailures() {
        TaskResponse task = activeTask(fixture.member);
        jdbc.execute("ALTER TABLE activity_logs ADD CONSTRAINT reject_approval_audit CHECK (action NOT IN ('TASK_COMPLETION_REQUESTED','TASK_CONTRIBUTION_UPDATED'))");
        try {
            assertThatThrownBy(() -> approvals.requestCompletion(fixture.member, task.id(), task.version())).isInstanceOf(RuntimeException.class);
            assertThatThrownBy(() -> contribute(fixture.member, task.id(), "수행 내용은 감사 저장 실패 시 롤백합니다")).isInstanceOf(RuntimeException.class);
            assertThat(count("task_approvals")).isZero();
            assertThat(current(task.id()).version()).isEqualTo(task.version());
            assertThat(tasks.getTask(fixture.member, task.id()).contributions().get(0).contributionDescription()).isNull();
        } finally {
            jdbc.execute("ALTER TABLE activity_logs DROP CONSTRAINT reject_approval_audit");
        }
    }

    @Test @DisplayName("스페이스·팀 행 잠금은 독립적인 완료 요청과 승인 처리를 막지 않는다")
    void keepsApprovalLockScopeOnTask() {
        TaskResponse task = activeTask(fixture.member);
        var executor = Executors.newSingleThreadExecutor();
        try {
            new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
                jdbc.queryForObject("SELECT id FROM spaces WHERE id=? FOR UPDATE", Long.class, fixture.space);
                teamRepository.findByIdForUpdate(fixture.team).orElseThrow();
                var result = executor.submit(() -> {
                    Long approvalId = approvals.requestCompletion(fixture.member, task.id(), task.version()).id();
                    return approvals.approve(fixture.reviewer, approvalId);
                });
                try {
                    assertThat(result.get(5, TimeUnit.SECONDS).status()).isEqualTo(ApprovalStatus.APPROVED);
                } catch (Exception exception) {
                    throw new IllegalStateException("승인 처리가 스페이스·팀 잠금을 기다리면 안 됩니다.", exception);
                }
            });
        } finally {
            executor.shutdownNow();
        }
    }

    private UUID user(String subject) {
        return auth.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id();
    }

    private TaskResponse activeTask(UUID... assignees) {
        return activeTaskWithReviewer(fixture.reviewer, assignees);
    }

    private TaskResponse activeTaskWithReviewer(UUID reviewerId, UUID... assignees) {
        var allocation = IntStream.range(0, assignees.length)
                .mapToObj(index -> new TaskAssigneeRequest(assignees[index], 100 / assignees.length + (index == 0 ? 100 % assignees.length : 0))).toList();
        var task = tasks.createTask(fixture.member, fixture.team, new CreateTaskRequest("작업", "완료 조건과 역할", 3,
                (at("2026-10-10T00:00:00Z")).minusDays(1),
                at("2026-10-10T00:00:00Z"), allocation, reviewerId));
        tasks.updateTask(assignees[0], task.id(), new UpdateTaskRequest(0L, null, null, null, null, null, TaskStatus.IN_PROGRESS, null, null));
        deliverables.create(assignees[0], fixture.team, new CreateDeliverableRequest(task.id(), "결과", null,
                DeliverableCategory.DEVELOPMENT, "작업 설명에 따른 결과를 정리했습니다."));
        return tasks.getTask(assignees[0], task.id()).task();
    }

    private void contribute(UUID userId, Long taskId, String description) {
        tasks.updateContribution(userId, taskId, contributionRequest(current(taskId).version(), description));
    }

    private void writeAllContributions(Long taskId) {
        for (var assignee : current(taskId).assignees()) contribute(assignee.userId(), taskId, "실제 담당 구현과 테스트를 수행했습니다");
    }

    private UpdateTaskContributionRequest contributionRequest(Long version, String description) {
        var request = new UpdateTaskContributionRequest();
        request.setExpectedVersion(version);
        request.setContributionDescription(description);
        return request;
    }

    private TaskResponse current(Long taskId) {
        return tasks.getTask(fixture.member, taskId).task();
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private void assertCode(ThrowingCallable operation, String code) {
        assertThatThrownBy(operation).isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getCode()).isEqualTo(code));
    }

    private List<String> race(Callable<?> first, Callable<?> second) throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2), start = new CountDownLatch(1);
        try {
            var results = List.of(first, second).stream().map(operation -> executor.submit(() -> {
                ready.countDown();
                if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("동시 실행 시작 실패");
                try { operation.call(); return "SUCCESS"; }
                catch (ApiException exception) { return exception.getCode(); }
            })).toList();
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            return List.of(results.get(0).get(10, TimeUnit.SECONDS), results.get(1).get(10, TimeUnit.SECONDS));
        } finally { executor.shutdownNow(); }
    }

    private RequestPostProcessor as(UUID userId) {
        return authentication(new UsernamePasswordAuthenticationToken(userId.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private OffsetDateTime at(String value) { return OffsetDateTime.parse(value); }

    private record Fixture(Long space, Long team, Long otherTeam, UUID manager, UUID leader, UUID deputy,
                           UUID member, UUID reviewer, UUID pending, UUID outsider) {
    }
}
