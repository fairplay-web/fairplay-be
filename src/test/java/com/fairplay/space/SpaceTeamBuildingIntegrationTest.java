package com.fairplay.space;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceJoinCodeRepository;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.service.TeamService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class SpaceTeamBuildingIntegrationTest extends PostgresIntegrationTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-10-03T12:00:00Z");

    @TestConfiguration
    static class FixedTime {
        @Bean @Primary
        Clock testClock() {
            return Clock.fixed(Instant.parse("2026-10-03T12:00:00Z"), ZoneOffset.UTC);
        }
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthService auth;
    @Autowired SpaceService spaces;
    @Autowired TeamService teams;
    @Autowired SpaceMembershipRepository memberships;
    @Autowired SpaceRepository spaceRepository;
    @Autowired SpaceJoinCodeRepository codes;
    @Autowired PlatformTransactionManager transactions;

    @Test
    @DisplayName("일반 사용자가 기간 없이 생성하면 관리자와 전체 스페이스 DTO를 반환한다")
    void createWithoutBuildingPeriod() throws Exception {
        UUID manager = user("manager");
        JsonNode body = mapper.readTree(mvc.perform(post("/api/spaces").with(as(manager)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"name":"공간","startAt":"2026-11-01T09:00:00+09:00","endAt":"2026-12-01T00:00:00Z"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.teamBuildingStatus").value("NOT_CONFIGURED"))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.status").doesNotExist())
                .andExpect(jsonPath("$.createdAt").value(NOW.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)))
                .andReturn().getResponse().getContentAsString());
        assertThat(body.get("teamBuildingOpensAt").isNull()).isTrue();
        assertThat(body.get("membershipLockedAt").isNull()).isTrue();
        assertThat(memberships.findBySpaceIdAndUserId(body.get("id").asLong(), manager).orElseThrow().getRole())
                .isEqualTo(SpaceMemberRole.MANAGER);
    }

    @Test
    @DisplayName("생성 후 관리자가 원하는 때 프로젝트 시작 전 팀빌딩 기간을 지정한다")
    void managerConfiguresPeriodAfterCreation() throws Exception {
        UUID manager = user("manager");
        Space space = spaces.createSpace(manager, "공간", null, NOW.plusDays(30), NOW.plusDays(60));
        assertThat(space.getTeamBuildingOpensAt()).isNull();
        assertThat(space.getTeamBuildingClosesAt()).isNull();
        assertThat(spaces.getSpace(manager, space.getId()).teamBuildingStatus().name()).isEqualTo("NOT_CONFIGURED");
        assertCode(() -> teams.createTeam(manager, space.getId(), "팀"), "TEAM_BUILDING_NOT_CONFIGURED");
        mvc.perform(patch("/api/spaces/" + space.getId() + "/team-building-period")
                        .with(as(manager)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"teamBuildingOpensAt\":\"2026-10-04T12:00:00Z\",\"expectedVersion\":0}"))
                .andExpect(status().isBadRequest());
        periodPatch(manager, space.getId(), NOW.plusDays(1), NOW.plusDays(2), 0)
                .andExpect(status().isOk()).andExpect(jsonPath("$.teamBuildingStatus").value("SCHEDULED"));
        assertThat(spaceRepository.findById(space.getId()).orElseThrow().getTeamBuildingOpensAt())
                .isBefore(space.getStartAt());
    }

    @Test
    @DisplayName("스페이스 상세는 회원만 조회하고 목록은 본인 소속을 최신 가입 순으로 반환한다")
    void spaceDetailAndSummaryPrivacy() throws Exception {
        UUID manager = user("manager");
        UUID member = user("member");
        UUID outsider = user("outsider");
        Space older = openSpace(manager);
        Space newer = openSpace(manager);
        memberships.save(new SpaceMembership(older.getId(), member, SpaceMemberRole.USER, NOW.minusHours(1)));
        memberships.save(new SpaceMembership(newer.getId(), member, SpaceMemberRole.USER, NOW));
        mvc.perform(get("/api/spaces/" + older.getId()).with(as(member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.myRole").value("USER"))
                .andExpect(jsonPath("$.teamBuildingStatus").value("OPEN"))
                .andExpect(jsonPath("$.managerId").doesNotExist()).andExpect(jsonPath("$.code").doesNotExist());
        mvc.perform(get("/api/spaces/" + older.getId()).with(as(outsider)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/spaces/99999999").with(as(member)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SPACE_NOT_FOUND"));
        mvc.perform(get("/api/spaces").with(as(member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].spaceId").value(newer.getId()))
                .andExpect(jsonPath("$[1].spaceId").value(older.getId()))
                .andExpect(jsonPath("$[0].name").value("공간")).andExpect(jsonPath("$[0].role").value("USER"));
        mvc.perform(get("/api/spaces").with(as(outsider)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }

    @ParameterizedTest
    @CsvSource({
            "NOT_CONFIGURED,TEAM_BUILDING_NOT_CONFIGURED",
            "SCHEDULED,TEAM_BUILDING_CLOSED",
            "OPEN,OK",
            "CLOSED,TEAM_BUILDING_CLOSED",
            "LOCKED,MEMBERSHIP_LOCKED"
    })
    @DisplayName("기간 상태와 시작 포함·종료 제외·동결 우선순위를 서버에서 검사한다")
    void teamBuildingBoundaries(String building, String result) throws Exception {
        UUID manager = user("manager");
        Space space = openSpace(manager);
        setBuilding(space.getId(), building);
        mvc.perform(get("/api/spaces/" + space.getId()).with(as(manager)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.teamBuildingStatus").value(building));
        var request = mvc.perform(post("/api/spaces/" + space.getId() + "/teams").with(as(manager)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"팀\"}"));
        if ("OK".equals(result)) {
            request.andExpect(status().isCreated());
            assertThat(count("team_memberships")).isEqualTo(1);
        } else {
            request.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(result));
            assertThat(count("teams")).isZero();
        }
    }

    @Test
    @DisplayName("기간 변경은 관리자·버전·유효한 미래 종료를 검사하고 변경 전후를 감사 기록에 남긴다")
    void periodVersionAccessAndAudit() throws Exception {
        UUID manager = user("manager");
        UUID member = user("member");
        Space space = openSpace(manager);
        memberships.save(new SpaceMembership(space.getId(), member, SpaceMemberRole.USER));
        periodPatch(member, space.getId(), NOW.minusHours(1), NOW.plusHours(2), 0)
                .andExpect(status().isForbidden());
        periodPatch(manager, space.getId(), NOW.minusHours(1), NOW, 0)
                .andExpect(status().isBadRequest());
        periodPatch(manager, space.getId(), NOW.plusHours(3), NOW.plusHours(2), 0)
                .andExpect(status().isBadRequest());
        mvc.perform(patch("/api/spaces/" + space.getId() + "/team-building-period")
                        .with(as(manager)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"teamBuildingOpensAt\":null,\"teamBuildingClosesAt\":null,\"expectedVersion\":0}"))
                .andExpect(status().isBadRequest());
        periodPatch(manager, space.getId(), NOW.minusHours(1), NOW.plusHours(2), -1)
                .andExpect(status().isBadRequest());
        periodPatch(manager, space.getId(), NOW.minusHours(1), NOW.plusHours(2), 0)
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
        periodPatch(manager, space.getId(), NOW.minusHours(1), NOW.plusHours(3), 0)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        assertThat(count("activity_logs")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT after_json->>'version' FROM activity_logs", String.class)).isEqualTo("1");
        assertThat(jdbc.queryForObject("SELECT before_json->>'version' FROM activity_logs", String.class)).isEqualTo("0");
        setBuilding(space.getId(), "LOCKED");
        periodPatch(manager, space.getId(), NOW.minusHours(1), NOW.plusHours(4), 1)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MEMBERSHIP_LOCKED"));
    }

    @Test
    @DisplayName("감사 기록 저장 실패 시 기간·버전 변경도 함께 롤백한다")
    void auditFailureRollsBackPeriod() {
        UUID manager = user("manager");
        Space space = openSpace(manager);
        jdbc.execute("ALTER TABLE activity_logs ADD CONSTRAINT test_reject_log CHECK (action <> 'TEAM_BUILDING_PERIOD_UPDATED')");
        try {
            assertThatThrownBy(() -> spaces.updateTeamBuildingPeriod(manager, space.getId(),
                    NOW.minusHours(1), NOW.plusHours(3), 0L)).isInstanceOf(RuntimeException.class);
            assertThat(spaceRepository.findById(space.getId()).orElseThrow().getVersion()).isZero();
            assertThat(spaceRepository.findById(space.getId()).orElseThrow().getTeamBuildingClosesAt()).isEqualTo(NOW.plusDays(1));
            assertThat(count("activity_logs")).isZero();
        } finally {
            jdbc.execute("ALTER TABLE activity_logs DROP CONSTRAINT test_reject_log");
        }
    }

    @Test
    @DisplayName("같은 버전의 동시 기간 수정 중 하나만 성공한다")
    void concurrentPeriodUpdates() throws Exception {
        UUID manager = user("manager");
        Space space = openSpace(manager);
        List<String> results = race(
                () -> spaces.updateTeamBuildingPeriod(manager, space.getId(), NOW.minusHours(1), NOW.plusHours(2), 0L),
                () -> spaces.updateTeamBuildingPeriod(manager, space.getId(), NOW.minusHours(1), NOW.plusHours(3), 0L));
        assertThat(results).containsExactlyInAnyOrder("OK", "VERSION_CONFLICT");
        assertThat(spaceRepository.findById(space.getId()).orElseThrow().getVersion()).isEqualTo(1);
        assertThat(count("activity_logs")).isEqualTo(1);
    }

    @Test
    @DisplayName("동시 참여 코드 발급과 중복 가입은 하나씩만 성공하며 응답 형식이 같다")
    void concurrentCodeIssueAndJoin() throws Exception {
        UUID manager = user("manager");
        UUID member = user("member");
        Space space = openSpace(manager);
        assertThat(race(() -> spaces.createJoinCode(manager, space.getId(), 60L),
                () -> spaces.createJoinCode(manager, space.getId(), 60L)))
                .containsExactlyInAnyOrder("OK", "JOIN_CODE_ALREADY_EXISTS");
        String code = spaces.getActiveJoinCode(manager, space.getId()).getCode();
        assertThat(race(() -> spaces.joinSpace(member, code), () -> spaces.joinSpace(member, code)))
                .containsExactlyInAnyOrder("OK", "ALREADY_SPACE_MEMBER");
        assertThat(count("space_join_codes")).isEqualTo(1);
        assertThat(count("space_memberships")).isEqualTo(2);
        mvc.perform(get("/api/spaces/" + space.getId() + "/join-code").with(as(manager)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.spaceId").value(space.getId()))
                .andExpect(jsonPath("$.createdAt").value(NOW.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))).andExpect(jsonPath("$.code").value(code));
    }

    @Test
    @DisplayName("코드 충돌 INSERT는 트랜잭션을 중단하지 않아 새 코드로 재시도할 수 있다")
    void nativeCodeCollisionKeepsTransactionUsable() {
        UUID manager = user("manager");
        Space first = openSpace(manager);
        Space second = openSpace(manager);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertThat(codes.insertIfCodeAvailable(first.getId(), "AABBCCDD", NOW, NOW.plusHours(1))).isEqualTo(1);
            assertThat(codes.insertIfCodeAvailable(second.getId(), "AABBCCDD", NOW, NOW.plusHours(1))).isZero();
            assertThat(codes.insertIfCodeAvailable(second.getId(), "11223344", NOW, NOW.plusHours(1))).isEqualTo(1);
        });
        assertThat(count("space_join_codes")).isEqualTo(2);
    }

    @Test
    @DisplayName("재발급·철회와 경합한 가입은 잠금 뒤 코드를 다시 확인한다")
    void rotationAndRevocationInvalidateWaitingJoin() throws Exception {
        UUID manager = user("manager");
        Space space = openSpace(manager);
        for (boolean rotate : List.of(true, false)) {
            String code = spaces.rotateJoinCode(manager, space.getId(), 60L).getCode();
            UUID applicant = user("applicant-" + rotate);
            var executor = Executors.newSingleThreadExecutor();
            CountDownLatch entered = new CountDownLatch(1);
            try {
                var future = new TransactionTemplate(transactions).execute(tx -> {
                    spaceRepository.findByIdForUpdate(space.getId()).orElseThrow();
                    var waiting = executor.submit(() -> {
                        entered.countDown();
                        return outcome(() -> spaces.joinSpace(applicant, code));
                    });
                    await(entered);
                    if (rotate) spaces.rotateJoinCode(manager, space.getId(), 60L);
                    else spaces.revokeJoinCode(manager, space.getId());
                    return waiting;
                });
                assertThat(future.get(10, TimeUnit.SECONDS)).isEqualTo("INVALID_JOIN_CODE");
                assertThat(memberships.existsBySpaceIdAndUserId(space.getId(), applicant)).isFalse();
            } finally {
                executor.shutdownNow();
            }
        }
        assertThat(count("space_join_codes")).isZero();
        assertThat(count("activity_logs")).isZero();
    }

    @Test
    @DisplayName("참여 코드 만료 경계와 엄격한 대문자 형식을 검사하고 팀빌딩 종료 후에도 스페이스 참여는 허용한다")
    void codeFormatExpiryAndIndependentSpaceJoin() throws Exception {
        UUID manager = user("manager");
        UUID member = user("member");
        Space space = openSpace(manager);
        String code = spaces.createJoinCode(manager, space.getId(), 60L).getCode();
        for (String invalid : List.of("abc12345", " " + code, code + " ", "GGGGGGGG", "1234567")) {
            mvc.perform(post("/api/spaces/join").with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(Map.of("code", invalid))))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        jdbc.update("UPDATE space_join_codes SET expires_at = ? WHERE space_id = ?", NOW, space.getId());
        mvc.perform(post("/api/spaces/join").with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("JOIN_CODE_EXPIRED"));
        mvc.perform(get("/api/spaces/" + space.getId() + "/join-code").with(as(manager)))
                .andExpect(status().isNotFound());
        jdbc.update("UPDATE space_join_codes SET expires_at = ? WHERE space_id = ?", NOW.plusHours(1), space.getId());
        setBuilding(space.getId(), "LOCKED");
        mvc.perform(post("/api/spaces/join").with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("USER"))
                .andExpect(jsonPath("$.spaceId").value(space.getId())).andExpect(jsonPath("$.joinedAt").value(NOW.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)));
    }

    @Test
    @DisplayName("종료 후 대기 신청은 유지하며 거절 가능하고 연장 후 같은 행으로 재신청·승인할 수 있다")
    void pendingRejectionReapplicationAndExtension() throws Exception {
        Fixture f = fixture();
        TeamMembership application = teams.apply(f.applicant(), f.team().getId());
        setBuilding(f.space().getId(), "CLOSED");
        mvc.perform(get("/api/teams/" + f.team().getId() + "/applications").with(as(f.leader())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].canApprove").value(false));
        assertCode(() -> teams.decideApplication(f.leader(), application.getId(), TeamMembershipStatus.APPROVED),
                "TEAM_BUILDING_CLOSED");
        teams.decideApplication(f.leader(), application.getId(), TeamMembershipStatus.REJECTED);
        assertCode(() -> teams.apply(f.applicant(), f.team().getId()), "TEAM_BUILDING_CLOSED");
        spaces.updateTeamBuildingPeriod(f.manager(), f.space().getId(), NOW.minusHours(1), NOW.plusHours(2), 0L);
        jdbc.update("UPDATE team_memberships SET requested_at = ? WHERE id = ?", NOW.minusDays(1), application.getId());
        TeamMembership reapplied = teams.apply(f.applicant(), f.team().getId());
        assertThat(reapplied.getId()).isEqualTo(application.getId());
        assertThat(reapplied.getRequestedAt()).isEqualTo(NOW);
        assertThat(reapplied.getDecidedAt()).isNull();
        mvc.perform(get("/api/teams/" + f.team().getId() + "/applications").with(as(f.leader())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].canApprove").value(true));
        teams.decideApplication(f.leader(), application.getId(), TeamMembershipStatus.APPROVED);
        assertCode(() -> teams.apply(f.applicant(), f.team().getId()), "APPLICATION_CONFLICT");
        assertThat(count("team_memberships")).isEqualTo(2);
    }

    @Test
    @DisplayName("기간 연장만으로 기존 대기 신청을 다시 승인할 수 있고 동결 후에는 거절만 가능하다")
    void preservedPendingAndFrozenRejection() {
        Fixture f = fixture();
        TeamMembership application = teams.apply(f.applicant(), f.team().getId());
        setBuilding(f.space().getId(), "CLOSED");
        spaces.updateTeamBuildingPeriod(f.manager(), f.space().getId(), NOW.minusHours(1), NOW.plusHours(2), 0L);
        assertThat(teams.decideApplication(f.leader(), application.getId(), TeamMembershipStatus.APPROVED).getStatus())
                .isEqualTo(TeamMembershipStatus.APPROVED);
        UUID other = user("other");
        memberships.save(new SpaceMembership(f.space().getId(), other, SpaceMemberRole.USER));
        TeamMembership pending = teams.apply(other, f.team().getId());
        setBuilding(f.space().getId(), "LOCKED");
        assertCode(() -> teams.apply(other, f.team().getId()), "MEMBERSHIP_LOCKED");
        assertCode(() -> teams.decideApplication(f.leader(), pending.getId(), TeamMembershipStatus.APPROVED), "MEMBERSHIP_LOCKED");
        assertThat(teams.decideApplication(f.leader(), pending.getId(), TeamMembershipStatus.REJECTED).getStatus())
                .isEqualTo(TeamMembershipStatus.REJECTED);
    }

    @Test
    @DisplayName("스페이스 관리자에게 팀 운영 권한을 부여하지 않고 승인 팀원 개인정보만 제한적으로 조회한다")
    void teamDetailMemberAndApplicationPrivacy() throws Exception {
        Fixture f = fixture();
        teams.apply(f.applicant(), f.team().getId());
        mvc.perform(get("/api/teams/" + f.team().getId()).with(as(f.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.myMembershipStatus").isEmpty())
                .andExpect(jsonPath("$.canCreateTask").value(false))
                .andExpect(jsonPath("$.approvedMemberCount").value(1));
        mvc.perform(get("/api/teams/" + f.team().getId()).with(as(f.applicant())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.myMembershipStatus").value("PENDING"))
                .andExpect(jsonPath("$.canApply").value(false)).andExpect(jsonPath("$.canCreateTask").value(false));
        mvc.perform(get("/api/teams/" + f.team().getId() + "/members").with(as(f.applicant())))
                .andExpect(status().isForbidden());
        for (UUID caller : List.of(f.leader(), f.manager())) {
            mvc.perform(get("/api/teams/" + f.team().getId() + "/members").with(as(caller)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].name").value("leader")).andExpect(jsonPath("$[0].isLeader").value(true))
                    .andExpect(jsonPath("$[0].isDeputy").value(false)).andExpect(jsonPath("$[0].email").doesNotExist())
                    .andExpect(jsonPath("$[0].googleSubject").doesNotExist());
        }
        for (UUID caller : List.of(f.manager(), f.applicant())) {
            mvc.perform(get("/api/teams/" + f.team().getId() + "/applications").with(as(caller)))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/teams/" + f.team().getId() + "/applications?status=INVALID").with(as(f.leader())))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/teams/" + f.team().getId() + "/applications?status=REJECTED").with(as(f.leader())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/teams/99999999").with(as(f.leader())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
        mvc.perform(get("/api/spaces/99999999/teams").with(as(f.leader())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SPACE_NOT_FOUND"));
    }

    @Test
    @DisplayName("다른 팀 대기 신청은 가능하지만 동시 승인 소속은 하나이며 신청 안내도 다시 계산한다")
    void concurrentApprovalsAcrossTeams() throws Exception {
        Fixture f = fixture();
        UUID leader2 = user("leader2");
        memberships.save(new SpaceMembership(f.space().getId(), leader2, SpaceMemberRole.USER));
        Team second = teams.createTeam(leader2, f.space().getId(), "다른 팀");
        TeamMembership a = teams.apply(f.applicant(), f.team().getId());
        TeamMembership b = teams.apply(f.applicant(), second.getId());
        assertThat(race(() -> teams.decideApplication(f.leader(), a.getId(), TeamMembershipStatus.APPROVED),
                () -> teams.decideApplication(leader2, b.getId(), TeamMembershipStatus.APPROVED)))
                .containsExactlyInAnyOrder("OK", "ALREADY_TEAM_MEMBER");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM team_memberships WHERE user_id = ? AND status = 'APPROVED'",
                Long.class, f.applicant())).isEqualTo(1);
        Long pendingTeam = jdbc.queryForObject("SELECT team_id FROM team_memberships WHERE user_id = ? AND status = 'PENDING'",
                Long.class, f.applicant());
        UUID pendingLeader = pendingTeam.equals(f.team().getId()) ? f.leader() : leader2;
        mvc.perform(get("/api/teams/" + pendingTeam + "/applications").with(as(pendingLeader)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].canApprove").value(false));
        assertCode(() -> teams.createTeam(f.applicant(), f.space().getId(), "세 번째"), "ALREADY_TEAM_MEMBER");
    }

    @Test
    @DisplayName("동일 신청의 동시 승인·거절은 하나만 처리하고 부리더 변경은 기간 밖에서도 감사 기록과 함께 처리한다")
    void concurrentDecisionAndDeputyAudit() throws Exception {
        Fixture f = fixture();
        TeamMembership a = teams.apply(f.applicant(), f.team().getId());
        assertThat(race(() -> teams.decideApplication(f.leader(), a.getId(), TeamMembershipStatus.APPROVED),
                () -> teams.decideApplication(f.leader(), a.getId(), TeamMembershipStatus.REJECTED)))
                .containsExactlyInAnyOrder("OK", "APPLICATION_ALREADY_DECIDED");
        if (jdbc.queryForObject("SELECT status FROM team_memberships WHERE id = ?", String.class, a.getId()).equals("REJECTED")) {
            teams.apply(f.applicant(), f.team().getId());
            teams.decideApplication(f.leader(), a.getId(), TeamMembershipStatus.APPROVED);
        }
        setBuilding(f.space().getId(), "LOCKED");
        mvc.perform(patch("/api/teams/" + f.team().getId() + "/deputy").with(as(f.leader())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"" + f.applicant() + "\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/teams/" + f.team().getId() + "/members").with(as(f.leader())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].isDeputy").value(true));
        mvc.perform(get("/api/teams/" + f.team().getId()).with(as(f.applicant())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.canCreateTask").value(true))
                .andExpect(jsonPath("$.canApply").value(false));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM activity_logs WHERE action = 'TEAM_DEPUTY_ASSIGNED'", Long.class))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("동시 부리더 변경의 감사 기록은 앞선 변경 결과를 다음 변경 이전 값으로 보존한다")
    void concurrentDeputyChangesPreserveAuditChain() throws Exception {
        Fixture f = fixture();
        TeamMembership application = teams.apply(f.applicant(), f.team().getId());
        teams.decideApplication(f.leader(), application.getId(), TeamMembershipStatus.APPROVED);
        UUID other = user("other-deputy");
        memberships.save(new SpaceMembership(f.space().getId(), other, SpaceMemberRole.USER));
        TeamMembership second = teams.apply(other, f.team().getId());
        teams.decideApplication(f.leader(), second.getId(), TeamMembershipStatus.APPROVED);

        assertThat(race(() -> teams.assignDeputy(f.leader(), f.team().getId(), f.applicant()),
                () -> teams.assignDeputy(f.leader(), f.team().getId(), other)))
                .containsExactly("OK", "OK");

        var logs = jdbc.queryForList("""
                SELECT before_json->>'deputyId' AS previous, after_json->>'deputyId' AS current
                FROM activity_logs WHERE action = 'TEAM_DEPUTY_ASSIGNED' AND target_id = ? ORDER BY id
                """, f.team().getId());
        assertThat(logs).hasSize(2);
        assertThat(logs.get(0).get("previous")).isNull();
        assertThat(logs.get(1).get("previous")).isEqualTo(logs.get(0).get("current"));
        assertThat(jdbc.queryForObject("SELECT deputy_id::text FROM teams WHERE id = ?", String.class,
                f.team().getId())).isEqualTo(logs.get(1).get("current"));
    }

    @Test
    @DisplayName("부리더 변경은 스페이스 잠금을 기다리지 않는다")
    void deputyChangeDoesNotWaitForSpaceLock() {
        Fixture f = fixture();
        TeamMembership application = teams.apply(f.applicant(), f.team().getId());
        teams.decideApplication(f.leader(), application.getId(), TeamMembershipStatus.APPROVED);
        var executor = Executors.newSingleThreadExecutor();
        try {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                spaceRepository.findByIdForUpdate(f.space().getId()).orElseThrow();
                var change = executor.submit(() -> teams.assignDeputy(f.leader(), f.team().getId(), f.applicant()));
                try {
                    assertThat(change.get(5, TimeUnit.SECONDS).getDeputyId()).isEqualTo(f.applicant());
                } catch (Exception exception) {
                    throw new IllegalStateException("부리더 변경이 스페이스 잠금을 기다리면 안 됩니다", exception);
                }
            });
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("동시 팀 생성은 같은 사용자의 승인 소속을 하나만 만든다")
    void concurrentTeamCreation() throws Exception {
        UUID manager = user("manager");
        Space space = openSpace(manager);
        assertThat(race(() -> teams.createTeam(manager, space.getId(), "팀 A"),
                () -> teams.createTeam(manager, space.getId(), "팀 B")))
                .containsExactlyInAnyOrder("OK", "ALREADY_TEAM_MEMBER");
        assertThat(count("teams")).isEqualTo(1);
        assertThat(count("team_memberships")).isEqualTo(1);
    }

    @Test
    @DisplayName("스페이스 잠금을 기다린 가입 승인은 변경된 마감 상태를 검사한다")
    void approvalRechecksPeriodAfterLock() throws Exception {
        Fixture f = fixture();
        TeamMembership application = teams.apply(f.applicant(), f.team().getId());
        var executor = Executors.newSingleThreadExecutor();
        CountDownLatch entered = new CountDownLatch(1);
        try {
            var future = new TransactionTemplate(transactions).execute(tx -> {
                spaceRepository.findByIdForUpdate(f.space().getId()).orElseThrow();
                var waiting = executor.submit(() -> {
                    entered.countDown();
                    return outcome(() -> teams.decideApplication(f.leader(), application.getId(),
                            TeamMembershipStatus.APPROVED));
                });
                await(entered);
                setBuilding(f.space().getId(), "CLOSED");
                return waiting;
            });
            assertThat(future.get(10, TimeUnit.SECONDS)).isEqualTo("TEAM_BUILDING_CLOSED");
            assertThat(jdbc.queryForObject("SELECT status FROM team_memberships WHERE id = ?",
                    String.class, application.getId())).isEqualTo("PENDING");
            assertThat(count("activity_logs")).isZero();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("팀·신청 목록의 정렬과 승인 전 가입 안내를 확인한다")
    void listOrderingAndApplicationHints() throws Exception {
        Fixture f = fixture();
        UUID other = user("other");
        memberships.save(new SpaceMembership(f.space().getId(), other, SpaceMemberRole.USER));
        Team second = teams.createTeam(other, f.space().getId(), "두 번째");
        mvc.perform(get("/api/spaces/" + f.space().getId() + "/teams").with(as(f.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(second.getId()));
        mvc.perform(get("/api/teams/" + f.team().getId()).with(as(f.applicant())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.canApply").value(true))
                .andExpect(jsonPath("$.myMembershipStatus").isEmpty());
        teams.apply(f.applicant(), f.team().getId());
        UUID later = user("later");
        memberships.save(new SpaceMembership(f.space().getId(), later, SpaceMemberRole.USER));
        teams.apply(later, f.team().getId());
        mvc.perform(get("/api/teams/" + f.team().getId() + "/applications").with(as(f.leader())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].name").value("later"))
                .andExpect(jsonPath("$[1].name").value("applicant"))
                .andExpect(jsonPath("$[0].canApprove").value(true))
                .andExpect(jsonPath("$[0].email").doesNotExist());
    }

    @Test
    @DisplayName("같은 기간을 같은 시각에 저장해도 버전을 증가시켜 이전 요청의 재사용을 차단한다")
    void unchangedPeriodStillAdvancesVersion() {
        UUID manager = user("manager");
        Space space = openSpace(manager);
        assertThat(spaces.updateTeamBuildingPeriod(manager, space.getId(),
                space.getTeamBuildingOpensAt(), space.getTeamBuildingClosesAt(), 0L).version()).isEqualTo(1);
        assertCode(() -> spaces.updateTeamBuildingPeriod(manager, space.getId(),
                space.getTeamBuildingOpensAt(), space.getTeamBuildingClosesAt(), 0L), "VERSION_CONFLICT");
        assertThat(count("activity_logs")).isEqualTo(1);
    }

    private Fixture fixture() {
        UUID manager = user("manager");
        UUID leader = user("leader");
        UUID applicant = user("applicant");
        Space space = openSpace(manager);
        memberships.save(new SpaceMembership(space.getId(), leader, SpaceMemberRole.USER));
        memberships.save(new SpaceMembership(space.getId(), applicant, SpaceMemberRole.USER));
        return new Fixture(manager, leader, applicant, space, teams.createTeam(leader, space.getId(), "팀"));
    }

    private Space openSpace(UUID manager) {
        Space space = spaces.createSpace(manager, "공간", null, NOW.plusDays(30), NOW.plusDays(60));
        jdbc.update("UPDATE spaces SET team_building_opens_at = ?, team_building_closes_at = ? WHERE id = ?",
                NOW.minusDays(1), NOW.plusDays(1), space.getId());
        return spaceRepository.findById(space.getId()).orElseThrow();
    }

    private UUID user(String subject) {
        return auth.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id();
    }

    private RequestPostProcessor as(UUID user) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(user.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private void setBuilding(Long id, String state) {
        OffsetDateTime opens = NOW.minusDays(1);
        OffsetDateTime closes = NOW.plusDays(1);
        OffsetDateTime locked = null;
        switch (state) {
            case "NOT_CONFIGURED" -> { opens = null; closes = null; }
            case "SCHEDULED" -> opens = NOW.plusSeconds(1);
            case "OPEN" -> opens = NOW;
            case "CLOSED" -> closes = NOW;
            case "LOCKED" -> { opens = null; closes = null; locked = NOW; }
        }
        jdbc.update("UPDATE spaces SET team_building_opens_at = ?, team_building_closes_at = ?, membership_locked_at = ? WHERE id = ?",
                opens, closes, locked, id);
    }

    private ResultActions periodPatch(
            UUID user, Long spaceId, OffsetDateTime opens, OffsetDateTime closes, long version) throws Exception {
        return mvc.perform(patch("/api/spaces/" + spaceId + "/team-building-period").with(as(user)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"teamBuildingOpensAt\":\"" + opens + "\",\"teamBuildingClosesAt\":\"" + closes
                        + "\",\"expectedVersion\":" + version + "}"));
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private void assertCode(Callable<?> action, String code) {
        assertThat(outcome(action)).isEqualTo(code);
    }

    private static String outcome(Callable<?> action) {
        try {
            action.call();
            return "OK";
        } catch (ApiException exception) {
            return exception.getCode();
        } catch (Exception exception) {
            throw new RuntimeException(exception);
        }
    }

    private static List<String> race(Callable<?> first, Callable<?> second) throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            var a = executor.submit(() -> { ready.countDown(); await(start); return outcome(first); });
            var b = executor.submit(() -> { ready.countDown(); await(start); return outcome(second); });
            await(ready);
            start.countDown();
            return List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("동시성 테스트 대기 시간 초과");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    private record Fixture(UUID manager, UUID leader, UUID applicant, Space space, Team team) {
    }
}
