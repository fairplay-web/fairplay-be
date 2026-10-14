package com.fairplay.dashboard;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.dashboard.dto.ManagerDashboardResponse;
import com.fairplay.dashboard.dto.ManagerMemberOverview;
import com.fairplay.dashboard.dto.ManagerTeamOverview;
import com.fairplay.dashboard.service.ManagerDashboardService;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.entity.DeliverableCategory;
import com.fairplay.deliverable.service.DeliverableService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.service.TaskService;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "app.ai-review.enabled=false")
class ManagerDashboardIntegrationTest extends PostgresIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-10-14T07:00:00Z");
    private static final OffsetDateTime AS_OF = NOW.atOffset(ZoneOffset.UTC);

    @TestConfiguration
    static class FixedTime {
        @Bean @Primary Clock testClock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
    }

    @Autowired AuthService auth;
    @Autowired SpaceService spaces;
    @Autowired TeamService teams;
    @Autowired SpaceMembershipRepository spaceMembers;
    @Autowired TeamMembershipRepository teamMembers;
    @Autowired TaskService tasks;
    @Autowired DeliverableService deliverables;
    @Autowired TeamDeletionService deletion;
    @Autowired ManagerDashboardService dashboard;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    private record Fixture(UUID manager, UUID leader, UUID member, UUID deputy, Long spaceId, Long teamId) {}

    @Test @DisplayName("전체 조회는 팀을 오름차순으로 반환하고 공동 담당·산출물 수로 작업 집계를 중복하지 않는다")
    void summarizesTeamsWithoutDuplicatingTasks() {
        Fixture fixture = fixture();
        long done = createTask(fixture, 3, "DONE", Map.of(fixture.member(), 33, fixture.deputy(), 67));
        createTask(fixture, 1, "TODO", Map.of(fixture.member(), 100));
        createTask(fixture, 2, "IN_PROGRESS", Map.of(fixture.deputy(), 100));
        createTask(fixture, 5, "PENDING_APPROVAL", Map.of(fixture.member(), 100));
        addStoredDeliverable(fixture, done);
        addStoredDeliverable(fixture, done);
        deliverables.create(fixture.leader(), fixture.teamId(),
                new CreateDeliverableRequest(null, "팀 공용 자료", null, DeliverableCategory.OTHER, "팀의 공용 자료입니다."));
        UUID secondLeader = addSpaceUser(fixture.spaceId(), "다른 리더");
        long secondTeamId = teams.createTeam(secondLeader, fixture.spaceId(), "빈 팀").id();
        Fixture otherSpace = fixture();
        createTask(otherSpace, 8, "DONE", Map.of(otherSpace.member(), 100));

        ManagerDashboardResponse result = dashboard.getDashboard(fixture.manager(), fixture.spaceId(), null);

        assertThat(result.spaceName()).isEqualTo("관리자 현황 공간");
        assertThat(result.asOf()).isEqualTo(AS_OF);
        assertThat(result.teamId()).isNull();
        assertThat(result.totalTeamCount()).isEqualTo(2);
        assertThat(result.teams()).extracting(ManagerTeamOverview::teamId).containsExactly(fixture.teamId(), secondTeamId);
        ManagerTeamOverview first = result.teams().get(0);
        assertThat(first.leaderId()).isEqualTo(fixture.leader());
        assertThat(first.leaderName()).isEqualTo("리더");
        assertThat(first.approvedMemberCount()).isEqualTo(3);
        assertThat(first.hasMinimumMembers()).isTrue();
        assertThat(first.totalTaskCount()).isEqualTo(4);
        assertThat(List.of(first.todoTaskCount(), first.inProgressTaskCount(), first.pendingApprovalCount(), first.doneTaskCount()))
                .containsExactly(1, 1, 1, 1);
        assertThat(first.completionRate()).isEqualByComparingTo("27.27");
        assertThat(first.deliverableCount()).isEqualTo(3);
        assertThat(first.members()).isNull();
        ManagerTeamOverview second = result.teams().get(1);
        assertThat(second.approvedMemberCount()).isEqualTo(1);
        assertThat(second.hasMinimumMembers()).isFalse();
        assertThat(second.totalTaskCount()).isZero();
        assertThat(second.completionRate()).isNull();
        assertThat(second.deliverableCount()).isZero();
    }

    @Test @DisplayName("팀 선택은 승인 전원을 포함하며 배분 완료 가중치·공동 설명 누락·개인 수행 지연을 구분한다")
    void summarizesCurrentApprovedMembers() {
        Fixture fixture = fixture();
        createTask(fixture, 3, "DONE", Map.of(fixture.member(), 33, fixture.deputy(), 67));
        long shared = createTask(fixture, 2, "IN_PROGRESS", Map.of(fixture.member(), 50, fixture.deputy(), 50));
        jdbc.update("UPDATE tasks SET due_at=? WHERE id=?", AS_OF.minusSeconds(1), shared);
        jdbc.update("UPDATE task_assignments SET contribution_description=?, contribution_updated_at=? WHERE task_id=? AND user_id=?",
                "공동 작업의 수행 내용을 작성합니다.", AS_OF, shared, fixture.deputy());
        long pending = createTask(fixture, 5, "PENDING_APPROVAL", Map.of(fixture.member(), 100));
        jdbc.update("UPDATE tasks SET due_at=? WHERE id=?", AS_OF.minusSeconds(1), pending);
        createTask(fixture, 1, "TODO", Map.of(fixture.member(), 100));
        UUID applicant = addSpaceUser(fixture.spaceId(), "신청자");
        addMembership(fixture, applicant, TeamMembershipStatus.PENDING);
        UUID rejected = addSpaceUser(fixture.spaceId(), "거절된 사용자");
        addMembership(fixture, rejected, TeamMembershipStatus.REJECTED);

        ManagerDashboardResponse result = dashboard.getDashboard(fixture.manager(), fixture.spaceId(), fixture.teamId());

        assertThat(result.teamId()).isEqualTo(fixture.teamId());
        assertThat(result.teams()).hasSize(1);
        ManagerTeamOverview team = result.teams().get(0);
        assertThat(team.overdueTaskCount()).isEqualTo(2);
        assertThat(team.pendingApplications()).isEqualTo(1);
        assertThat(team.members()).extracting(ManagerMemberOverview::userId)
                .containsExactlyElementsOf(List.of(fixture.leader(), fixture.member(), fixture.deputy()).stream()
                        .sorted(Comparator.comparing(UUID::toString)).toList());
        ManagerMemberOverview member = member(team, fixture.member());
        assertThat(member.assignedTaskCount()).isEqualTo(4);
        assertThat(List.of(member.todoTaskCount(), member.inProgressTaskCount(), member.pendingApprovalCount(), member.doneTaskCount()))
                .containsExactly(1, 1, 1, 1);
        assertThat(member.overdueTaskCount()).isEqualTo(1);
        assertThat(member.approvedWorkWeight()).isEqualByComparingTo("0.99");
        assertThat(member.missingContributionDescriptionCount()).isEqualTo(1);
        assertThat(member(team, fixture.deputy()).approvedWorkWeight()).isEqualByComparingTo("2.01");
        assertThat(member(team, fixture.deputy()).missingContributionDescriptionCount()).isZero();
        ManagerMemberOverview leader = member(team, fixture.leader());
        assertThat(leader.assignedTaskCount()).isZero();
        assertThat(leader.approvedWorkWeight()).isEqualByComparingTo("0.00");
        assertThat(leader.missingContributionDescriptionCount()).isZero();
    }

    @Test @DisplayName("팀 필터는 전체 팀·미소속 수를 유지하고 기간 종료 뒤 대기 신청도 포함한다")
    void preservesSpaceTotalsAndCountsPendingApplications() {
        Fixture fixture = fixture();
        UUID secondLeader = addSpaceUser(fixture.spaceId(), "두 번째 리더");
        long secondTeam = teams.createTeam(secondLeader, fixture.spaceId(), "다른 팀").id();
        UUID applicant = addSpaceUser(fixture.spaceId(), "대기 사용자");
        addMembership(fixture, applicant, TeamMembershipStatus.PENDING);
        teamMembers.save(new TeamMembership(secondTeam, fixture.spaceId(), applicant, TeamMembershipStatus.PENDING, AS_OF));
        addMembership(fixture, fixture.deputy(), TeamMembershipStatus.PENDING, secondTeam);
        UUID rejected = addSpaceUser(fixture.spaceId(), "거절 사용자");
        addMembership(fixture, rejected, TeamMembershipStatus.REJECTED);
        addSpaceUser(fixture.spaceId(), "신청하지 않은 사용자");
        Fixture otherSpace = fixture();
        spaceMembers.save(new SpaceMembership(otherSpace.spaceId(), rejected, SpaceMemberRole.USER));
        addMembership(otherSpace, rejected, TeamMembershipStatus.APPROVED);
        jdbc.update("UPDATE spaces SET team_building_closes_at=? WHERE id=?", AS_OF.minusSeconds(1), fixture.spaceId());

        ManagerDashboardResponse all = dashboard.getDashboard(fixture.manager(), fixture.spaceId(), null);
        ManagerDashboardResponse selected = dashboard.getDashboard(fixture.manager(), fixture.spaceId(), fixture.teamId());

        assertThat(all.totalTeamCount()).isEqualTo(2);
        assertThat(all.unassignedCount()).isEqualTo(3);
        assertThat(all.pendingApplications()).isEqualTo(3);
        assertThat(selected.totalTeamCount()).isEqualTo(all.totalTeamCount());
        assertThat(selected.unassignedCount()).isEqualTo(all.unassignedCount());
        assertThat(selected.pendingApplications()).isEqualTo(1);
        assertThat(selected.teams()).extracting(ManagerTeamOverview::teamId).containsExactly(fixture.teamId());
    }

    @Test @DisplayName("지연은 마감 초과만 세고 정체는 IN_PROGRESS의 48시간 경계를 포함한다")
    void appliesOverdueAndStaleTimeBoundaries() {
        Fixture fixture = fixture();
        for (String taskStatus : List.of("TODO", "IN_PROGRESS", "PENDING_APPROVAL", "DONE")) {
            for (int offset : List.of(-1, 0, 1)) {
                long task = createTask(fixture, 1, taskStatus, Map.of(fixture.member(), 100));
                jdbc.update("UPDATE tasks SET due_at=?, last_activity_at=? WHERE id=?", AS_OF.plusNanos(offset * 1000L),
                        AS_OF.minusHours(48).plusNanos(offset * 1000L), task);
            }
        }

        ManagerDashboardResponse result = dashboard.getDashboard(fixture.manager(), fixture.spaceId(), fixture.teamId());

        assertThat(result.overdueTaskCount()).isEqualTo(3);
        assertThat(result.staleTaskCount()).isEqualTo(2);
        assertThat(result.pendingApprovalCount()).isEqualTo(3);
        assertThat(result.teams().get(0).totalTaskCount()).isEqualTo(12);
        assertThat(member(result.teams().get(0), fixture.member()).overdueTaskCount()).isEqualTo(2);
        assertThat(result.teams().get(0).completionRate()).isEqualByComparingTo("25.00");
    }

    @Test @DisplayName("팀 없는 스페이스는 빈 배열과 건수0을 반환하며 일반 사용자의 팀 소속만 제외한다")
    void handlesEmptySpace() {
        UUID manager = createUser("관리자");
        long space = spaces.createSpace(manager, "빈 공간", null, AS_OF, AS_OF.plusDays(10)).getId();
        addSpaceUser(space, "미소속 사용자");

        ManagerDashboardResponse result = dashboard.getDashboard(manager, space, null);

        assertThat(result.totalTeamCount()).isZero();
        assertThat(result.unassignedCount()).isEqualTo(1);
        assertThat(result.pendingApplications()).isZero();
        assertThat(result.overdueTaskCount()).isZero();
        assertThat(result.staleTaskCount()).isZero();
        assertThat(result.pendingApprovalCount()).isZero();
        assertThat(result.teams()).isEmpty();
    }

    @Test @DisplayName("진행률은 중간 합계를 유지하고 최종 소수 셋째 자리5를 올림한다")
    void roundsOnlyFinalProgressRate() {
        Fixture fixture = fixture();
        createTask(fixture, 1, "DONE", Map.of(fixture.member(), 100));
        for (int weight : List.of(8, 8, 8, 5, 2)) createTask(fixture, weight, "TODO", Map.of(fixture.member(), 100));

        assertThat(dashboard.getDashboard(fixture.manager(), fixture.spaceId(), null).teams().get(0).completionRate())
                .isEqualByComparingTo("3.13");
    }

    @Test @DisplayName("일반 팀원·다른 관리자·다른 스페이스 팀은403이고 존재하지 않는 대상은404다")
    void enforcesSpaceManagerAndSelectedTeamScope() {
        Fixture fixture = fixture();
        Fixture other = fixture();
        assertError(() -> dashboard.getDashboard(fixture.member(), fixture.spaceId(), null), "FORBIDDEN", 403);
        assertError(() -> dashboard.getDashboard(other.manager(), fixture.spaceId(), null), "FORBIDDEN", 403);
        assertError(() -> dashboard.getDashboard(fixture.manager(), fixture.spaceId(), other.teamId()), "FORBIDDEN", 403);
        assertError(() -> dashboard.getDashboard(fixture.manager(), Long.MAX_VALUE, null), "SPACE_NOT_FOUND", 404);
        assertError(() -> dashboard.getDashboard(fixture.manager(), fixture.spaceId(), Long.MAX_VALUE), "TEAM_NOT_FOUND", 404);
        assertError(() -> dashboard.getDashboard(fixture.member(), fixture.spaceId(), Long.MAX_VALUE), "FORBIDDEN", 403);
    }

    @Test @DisplayName("삭제 동결·구성 고정 중에도 읽으며 인원 조건과 실제 업무 가능 여부를 구분한다")
    void preservesReadAccessWithoutMutatingActivity() {
        Fixture fixture = fixture();
        createTask(fixture, 1, "TODO", Map.of(fixture.member(), 100));
        deletion.createDeletionRequest(fixture.leader(), fixture.teamId());
        jdbc.update("UPDATE spaces SET membership_locked_at=? WHERE id=?", AS_OF, fixture.spaceId());
        List<Map<String, Object>> before = jdbc.queryForList("SELECT version, updated_at, last_activity_at FROM tasks WHERE team_id=?", fixture.teamId());
        long logCount = jdbc.queryForObject("SELECT COUNT(*) FROM activity_logs", Long.class);

        ManagerDashboardResponse result = dashboard.getDashboard(fixture.manager(), fixture.spaceId(), fixture.teamId());

        assertThat(result.teams().get(0).hasMinimumMembers()).isTrue();
        assertThat(result.teams().get(0).totalTaskCount()).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT version, updated_at, last_activity_at FROM tasks WHERE team_id=?", fixture.teamId())).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM activity_logs", Long.class)).isEqualTo(logCount);
    }

    @Test @DisplayName("팀·개인 집계 중 상태와 배분이 원자적으로 바뀌어도 동일 시점 결과를 반환한다")
    void preservesSnapshotAcrossTeamAndMemberTotals() throws Exception {
        Fixture fixture = fixture();
        long task = createTask(fixture, 2, "TODO", Map.of(fixture.member(), 50, fixture.deputy(), 50));
        CyclicBarrier start = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var writer = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                for (int iteration = 0; iteration < 30; iteration++) {
                    boolean done = iteration % 2 == 0;
                    new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
                        jdbc.update("UPDATE tasks SET status=?, weight=? WHERE id=?", done ? "DONE" : "TODO", done ? 8 : 2, task);
                        jdbc.update("UPDATE task_assignments SET allocation_percent=? WHERE task_id=? AND user_id=?", done ? 25 : 50, task, fixture.member());
                        jdbc.update("UPDATE task_assignments SET allocation_percent=? WHERE task_id=? AND user_id=?", done ? 75 : 50, task, fixture.deputy());
                    });
                }
                return null;
            });
            var reader = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                for (int iteration = 0; iteration < 30; iteration++) {
                    ManagerDashboardResponse result = dashboard.getDashboard(fixture.manager(), fixture.spaceId(), fixture.teamId());
                    ManagerTeamOverview team = result.teams().get(0);
                    ManagerMemberOverview member = member(team, fixture.member());
                    if (team.doneTaskCount() == 1) {
                        assertThat(team.completionRate()).isEqualByComparingTo("100");
                        assertThat(member.doneTaskCount()).isEqualTo(1);
                        assertThat(member.approvedWorkWeight()).isEqualByComparingTo("2");
                    } else {
                        assertThat(team.todoTaskCount()).isEqualTo(1);
                        assertThat(team.completionRate()).isEqualByComparingTo("0");
                        assertThat(member.todoTaskCount()).isEqualTo(1);
                        assertThat(member.approvedWorkWeight()).isEqualByComparingTo("0");
                    }
                }
                return null;
            });
            writer.get(20, TimeUnit.SECONDS);
            reader.get(20, TimeUnit.SECONDS);
        } finally { executor.shutdownNow(); }
    }

    private Fixture fixture() {
        UUID manager = createUser("관리자");
        long spaceId = spaces.createSpace(manager, "관리자 현황 공간", null, AS_OF.plusDays(1), AS_OF.plusDays(30)).getId();
        spaces.updateTeamBuildingPeriod(manager, spaceId, AS_OF.minusDays(1), AS_OF.plusDays(1), 0L);
        UUID leader = addSpaceUser(spaceId, "리더");
        UUID member = addSpaceUser(spaceId, "팀원");
        UUID deputy = addSpaceUser(spaceId, "부리더");
        long teamId = teams.createTeam(leader, spaceId, "관리자 현황 팀").id();
        Fixture fixture = new Fixture(manager, leader, member, deputy, spaceId, teamId);
        addMembership(fixture, member, TeamMembershipStatus.APPROVED);
        addMembership(fixture, deputy, TeamMembershipStatus.APPROVED);
        teams.assignDeputy(leader, teamId, deputy);
        return fixture;
    }

    private UUID createUser(String name) {
        String subject = "dashboard-" + UUID.randomUUID();
        return auth.login(new GoogleIdentity(subject, subject + "@example.invalid", name)).id();
    }

    private UUID addSpaceUser(long spaceId, String name) {
        UUID userId = createUser(name);
        spaceMembers.save(new SpaceMembership(spaceId, userId, SpaceMemberRole.USER));
        return userId;
    }

    private void addMembership(Fixture fixture, UUID user, TeamMembershipStatus status) {
        addMembership(fixture, user, status, fixture.teamId());
    }

    private void addMembership(Fixture fixture, UUID user, TeamMembershipStatus status, long teamId) {
        teamMembers.save(new TeamMembership(teamId, fixture.spaceId(), user, status, AS_OF));
    }

    private long createTask(Fixture fixture, int weight, String status, Map<UUID, Integer> allocation) {
        UUID reviewer = List.of(fixture.leader(), fixture.member(), fixture.deputy()).stream()
                .filter(user -> !allocation.containsKey(user)).findFirst().orElse(fixture.leader());
        List<TaskAssigneeRequest> assignees = allocation.entrySet().stream()
                .map(entry -> new TaskAssigneeRequest(entry.getKey(), entry.getValue())).toList();
        long task = tasks.createTask(fixture.member(), fixture.teamId(), new CreateTaskRequest("작업 집계", "수행 결과를 작성합니다.",
                weight, AS_OF.plusDays(3), assignees, reviewer)).id();
        jdbc.update("UPDATE tasks SET status=? WHERE id=?", status, task);
        return task;
    }

    private void addStoredDeliverable(Fixture fixture, long taskId) {
        // 잠긴 작업에 연결된 현재 자료를 준비한다. 등록 권한/전이는 산출물 API 계약 테스트가 담당한다.
        jdbc.update("INSERT INTO deliverables(team_id,task_id,author_id,title,category,type,text,version,created_at,updated_at) VALUES(?,?,?,?,?,'TEXT',?,0,?,?)",
                fixture.teamId(), taskId, fixture.member(), "결과 자료", "OTHER", "작업 결과를 기록한 자료입니다.", AS_OF, AS_OF);
    }

    private ManagerMemberOverview member(ManagerTeamOverview team, UUID userId) {
        return team.members().stream().filter(member -> member.userId().equals(userId)).findFirst().orElseThrow();
    }

    private void assertError(Runnable operation, String code, int status) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(ApiException.class, error -> {
            assertThat(error.getCode()).isEqualTo(code);
            assertThat(error.getStatus().value()).isEqualTo(status);
        });
    }
}
