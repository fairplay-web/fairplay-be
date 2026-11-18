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
import com.fairplay.team.dto.response.TeamDetailResponse;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamApplicationService;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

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
    private static final LocalDateTime NOW = LocalDateTime.parse("2026-10-03T21:00:00");

    @TestConfiguration
    static class FixedTime {
        @Bean @Primary
        Clock testClock() {
            return Clock.fixed(Instant.parse("2026-10-03T12:00:00Z"), ZoneOffset.ofHours(9));
        }
    }

    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired TeamApplicationService teamApplicationService;
    @Autowired TeamMembershipRepository teamMembershipRepository;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired SpaceRepository spaceRepository;
    @Autowired SpaceJoinCodeRepository spaceJoinCodeRepository;
    @Autowired PlatformTransactionManager platformTransactionManager;

    @Test
    @DisplayName("일반 사용자가 기간 없이 생성하면 관리자와 전체 스페이스 DTO를 반환한다")
    void createWithoutBuildingPeriod() throws Exception {
        UUID manager = user("manager");
        JsonNode body = jsonMapper.readTree(mockMvc.perform(post("/api/spaces").with(as(manager)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"name":"공간","startAt":"2026-11-01T09:00:00","endAt":"2026-12-01T09:00:00"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.teamBuildingStatus").value("NOT_CONFIGURED"))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.status").doesNotExist())
                .andExpect(jsonPath("$.createdAt").value(NOW.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)))
                .andReturn().getResponse().getContentAsString());
        assertThat(body.get("teamBuildingOpensAt").isNull()).isTrue();
        assertThat(body.get("membershipLockedAt").isNull()).isTrue();
        assertThat(spaceMembershipRepository.findBySpaceIdAndUserId(body.get("id").asLong(), manager).orElseThrow().getRole())
                .isEqualTo(SpaceMemberRole.MANAGER);
    }

    @Test
    @DisplayName("생성 후 관리자가 원하는 때 프로젝트 시작 전 팀빌딩 기간을 지정한다")
    void managerConfiguresPeriodAfterCreation() throws Exception {
        UUID manager = user("manager");
        Space space = spaceService.createSpace(manager, "공간", null, NOW.plusDays(30), NOW.plusDays(60));
        assertThat(space.getTeamBuildingOpensAt()).isNull();
        assertThat(space.getTeamBuildingClosesAt()).isNull();
        assertThat(spaceService.getSpace(manager, space.getId()).teamBuildingStatus().name()).isEqualTo("NOT_CONFIGURED");
        assertCode(() -> teamService.createTeam(manager, space.getId(), "팀"), "TEAM_BUILDING_NOT_CONFIGURED");
        mockMvc.perform(patch("/api/spaces/" + space.getId() + "/team-building-period")
                        .with(as(manager)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"teamBuildingOpensAt\":\"2026-10-04T21:00:00\",\"expectedVersion\":0}"))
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
        spaceMembershipRepository.save(new SpaceMembership(older.getId(), member, SpaceMemberRole.USER, NOW.minusHours(1)));
        spaceMembershipRepository.save(new SpaceMembership(newer.getId(), member, SpaceMemberRole.USER, NOW));
        mockMvc.perform(get("/api/spaces/" + older.getId()).with(as(member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.myRole").value("USER"))
                .andExpect(jsonPath("$.teamBuildingStatus").value("OPEN"))
                .andExpect(jsonPath("$.managerId").doesNotExist()).andExpect(jsonPath("$.code").doesNotExist());
        mockMvc.perform(get("/api/spaces/" + older.getId()).with(as(outsider)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/spaces/99999999").with(as(member)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SPACE_NOT_FOUND"));
        mockMvc.perform(get("/api/spaces").with(as(member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(newer.getId()))
                .andExpect(jsonPath("$[1].id").value(older.getId()))
                .andExpect(jsonPath("$[0].name").value("공간")).andExpect(jsonPath("$[0].myRole").value("USER"));
        mockMvc.perform(get("/api/spaces").with(as(outsider)))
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
        mockMvc.perform(get("/api/spaces/" + space.getId()).with(as(manager)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.teamBuildingStatus").value(building));
        var request = mockMvc.perform(post("/api/spaces/" + space.getId() + "/teams").with(as(manager)).with(csrf())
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
        spaceMembershipRepository.save(new SpaceMembership(space.getId(), member, SpaceMemberRole.USER));
        periodPatch(member, space.getId(), NOW.minusHours(1), NOW.plusHours(2), 0)
                .andExpect(status().isForbidden());
        periodPatch(manager, space.getId(), NOW.minusHours(1), NOW, 0)
                .andExpect(status().isBadRequest());
        periodPatch(manager, space.getId(), NOW.plusHours(3), NOW.plusHours(2), 0)
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch("/api/spaces/" + space.getId() + "/team-building-period")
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
        assertThat(jdbcTemplate.queryForObject("SELECT after_json->>'version' FROM activity_logs", String.class)).isEqualTo("1");
        assertThat(jdbcTemplate.queryForObject("SELECT before_json->>'version' FROM activity_logs", String.class)).isEqualTo("0");
        setBuilding(space.getId(), "LOCKED");
        periodPatch(manager, space.getId(), NOW.minusHours(1), NOW.plusHours(4), 1)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MEMBERSHIP_LOCKED"));
    }

    @Test
    @DisplayName("감사 기록 저장 실패 시 기간·버전 변경도 함께 롤백한다")
    void auditFailureRollsBackPeriod() {
        UUID manager = user("manager");
        Space space = openSpace(manager);
        jdbcTemplate.execute("ALTER TABLE activity_logs ADD CONSTRAINT test_reject_log CHECK (action <> 'TEAM_BUILDING_PERIOD_UPDATED')");
        try {
            assertThatThrownBy(() -> spaceService.updateTeamBuildingPeriod(manager, space.getId(),
                    NOW.minusHours(1), NOW.plusHours(3), 0L)).isInstanceOf(RuntimeException.class);
            assertThat(spaceRepository.findById(space.getId()).orElseThrow().getVersion()).isZero();
            assertThat(spaceRepository.findById(space.getId()).orElseThrow().getTeamBuildingClosesAt()).isEqualTo(NOW.plusDays(1));
            assertThat(count("activity_logs")).isZero();
        } finally {
            jdbcTemplate.execute("ALTER TABLE activity_logs DROP CONSTRAINT test_reject_log");
        }
    }

    @Test
    @DisplayName("같은 버전의 동시 기간 수정 중 하나만 성공한다")
    void concurrentPeriodUpdates() throws Exception {
        UUID manager = user("manager");
        Space space = openSpace(manager);
        List<String> results = race(
                () -> spaceService.updateTeamBuildingPeriod(manager, space.getId(), NOW.minusHours(1), NOW.plusHours(2), 0L),
                () -> spaceService.updateTeamBuildingPeriod(manager, space.getId(), NOW.minusHours(1), NOW.plusHours(3), 0L));
        assertThat(results).containsExactlyInAnyOrder("OK", "VERSION_CONFLICT");
        assertThat(spaceRepository.findById(space.getId()).orElseThrow().getVersion()).isEqualTo(1);
        assertThat(count("activity_logs")).isEqualTo(1);
    }

    @Test
    @DisplayName("동시 발급은 현재 코드 하나만 유지하고 중복 가입은 한 번만 성공한다")
    void concurrentCodeIssueAndJoin() throws Exception {
        UUID manager = user("manager");
        UUID member = user("member");
        Space space = openSpace(manager);
        assertThat(race(() -> spaceService.createJoinCode(manager, space.getId(), 60L),
                () -> spaceService.createJoinCode(manager, space.getId(), 60L)))
                .containsExactly("OK", "OK");
        String code = spaceService.getActiveJoinCode(manager, space.getId()).getCode();
        assertThat(race(() -> spaceService.joinSpace(member, code), () -> spaceService.joinSpace(member, code)))
                .containsExactlyInAnyOrder("OK", "ALREADY_SPACE_MEMBER");
        assertThat(count("space_join_codes")).isEqualTo(1);
        assertThat(count("space_memberships")).isEqualTo(2);
        mockMvc.perform(get("/api/spaces/" + space.getId() + "/join-code").with(as(manager)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.spaceId").value(space.getId()))
                .andExpect(jsonPath("$.createdAt").value(NOW.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))).andExpect(jsonPath("$.code").value(code));
    }

    @Test
    @DisplayName("코드 충돌 INSERT는 트랜잭션을 중단하지 않아 새 코드로 재시도할 수 있다")
    void nativeCodeCollisionKeepsTransactionUsable() {
        UUID manager = user("manager");
        Space first = openSpace(manager);
        Space second = openSpace(manager);
        new TransactionTemplate(platformTransactionManager).executeWithoutResult(tx -> {
            assertThat(spaceJoinCodeRepository.insertIfCodeAvailable(first.getId(), "AABBCCDD", NOW, NOW.plusHours(1))).isEqualTo(1);
            assertThat(spaceJoinCodeRepository.insertIfCodeAvailable(second.getId(), "AABBCCDD", NOW, NOW.plusHours(1))).isZero();
            assertThat(spaceJoinCodeRepository.insertIfCodeAvailable(second.getId(), "11223344", NOW, NOW.plusHours(1))).isEqualTo(1);
        });
        assertThat(count("space_join_codes")).isEqualTo(2);
    }

    @Test
    @DisplayName("재발급·철회와 경합한 가입은 잠금 뒤 코드를 다시 확인한다")
    void rotationAndRevocationInvalidateWaitingJoin() throws Exception {
        UUID manager = user("manager");
        Space space = openSpace(manager);
        for (boolean rotate : List.of(true, false)) {
            String code = spaceService.createJoinCode(manager, space.getId(), 60L).getCode();
            UUID applicant = user("applicant-" + rotate);
            var executor = Executors.newSingleThreadExecutor();
            CountDownLatch entered = new CountDownLatch(1);
            try {
                var future = new TransactionTemplate(platformTransactionManager).execute(tx -> {
                    spaceRepository.findByIdForUpdate(space.getId()).orElseThrow();
                    var waiting = executor.submit(() -> {
                        entered.countDown();
                        return outcome(() -> spaceService.joinSpace(applicant, code));
                    });
                    await(entered);
                    if (rotate) spaceService.createJoinCode(manager, space.getId(), 60L);
                    else spaceService.revokeJoinCode(manager, space.getId());
                    return waiting;
                });
                assertThat(future.get(10, TimeUnit.SECONDS)).isEqualTo("INVALID_JOIN_CODE");
                assertThat(spaceMembershipRepository.existsBySpaceIdAndUserId(space.getId(), applicant)).isFalse();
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
        String code = spaceService.createJoinCode(manager, space.getId(), 60L).getCode();
        for (String invalid : List.of("abc12345", " " + code, code + " ", "GGGGGGGG", "1234567")) {
            mockMvc.perform(post("/api/spaces/join").with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content(jsonMapper.writeValueAsString(Map.of("code", invalid))))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        jdbcTemplate.update("UPDATE space_join_codes SET expires_at = ? WHERE space_id = ?", NOW, space.getId());
        mockMvc.perform(post("/api/spaces/join").with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("JOIN_CODE_EXPIRED"));
        mockMvc.perform(get("/api/spaces/" + space.getId() + "/join-code").with(as(manager)))
                .andExpect(status().isNotFound());
        jdbcTemplate.update("UPDATE space_join_codes SET expires_at = ? WHERE space_id = ?", NOW.plusHours(1), space.getId());
        setBuilding(space.getId(), "LOCKED");
        mockMvc.perform(post("/api/spaces/join").with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.myRole").value("USER"))
                .andExpect(jsonPath("$.id").value(space.getId())).andExpect(jsonPath("$.teamBuildingStatus").value("LOCKED"));
    }

    @Test
    @DisplayName("팀 생성 기간 종료 후에도 기존 팀의 대기 신청을 거절하고 재신청·승인할 수 있다")
    void pendingRejectionAndReapplicationAfterBuildingPeriod() throws Exception {
        Fixture f = fixture();
        TeamMembership application = teamApplicationService.apply(f.applicant(), f.team().id());
        setBuilding(f.space().getId(), "CLOSED");
        mockMvc.perform(get("/api/teams/" + f.team().id() + "/applications").with(as(f.leader())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].canApprove").value(true));
        teamApplicationService.decideApplication(f.leader(), application.getId(), TeamMembershipStatus.REJECTED);
        jdbcTemplate.update("UPDATE team_memberships SET requested_at = ? WHERE id = ?", NOW.minusDays(1), application.getId());
        TeamMembership reapplied = teamApplicationService.apply(f.applicant(), f.team().id());
        assertThat(reapplied.getId()).isEqualTo(application.getId());
        assertThat(reapplied.getRequestedAt()).isEqualTo(NOW);
        assertThat(reapplied.getDecidedAt()).isNull();
        mockMvc.perform(get("/api/teams/" + f.team().id() + "/applications").with(as(f.leader())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].canApprove").value(true));
        teamApplicationService.decideApplication(f.leader(), application.getId(), TeamMembershipStatus.APPROVED);
        assertCode(() -> teamApplicationService.apply(f.applicant(), f.team().id()), "APPLICATION_CONFLICT");
        assertThat(count("team_memberships")).isEqualTo(2);
    }

    @Test
    @DisplayName("기간 연장만으로 기존 대기 신청을 다시 승인할 수 있고 동결 후에는 거절만 가능하다")
    void preservedPendingAndFrozenRejection() {
        Fixture f = fixture();
        TeamMembership application = teamApplicationService.apply(f.applicant(), f.team().id());
        setBuilding(f.space().getId(), "CLOSED");
        spaceService.updateTeamBuildingPeriod(f.manager(), f.space().getId(), NOW.minusHours(1), NOW.plusHours(2), 0L);
        assertThat(teamApplicationService.decideApplication(f.leader(), application.getId(), TeamMembershipStatus.APPROVED).getStatus())
                .isEqualTo(TeamMembershipStatus.APPROVED);
        UUID other = user("other");
        spaceMembershipRepository.save(new SpaceMembership(f.space().getId(), other, SpaceMemberRole.USER));
        TeamMembership pending = teamApplicationService.apply(other, f.team().id());
        setBuilding(f.space().getId(), "LOCKED");
        assertCode(() -> teamApplicationService.apply(other, f.team().id()), "MEMBERSHIP_LOCKED");
        assertCode(() -> teamApplicationService.decideApplication(f.leader(), pending.getId(), TeamMembershipStatus.APPROVED), "MEMBERSHIP_LOCKED");
        assertThat(teamApplicationService.decideApplication(f.leader(), pending.getId(), TeamMembershipStatus.REJECTED).getStatus())
                .isEqualTo(TeamMembershipStatus.REJECTED);
    }

    @Test
    @DisplayName("스페이스 관리자에게 팀 운영 권한을 부여하지 않고 승인 팀원 개인정보만 제한적으로 조회한다")
    void teamDetailMemberAndApplicationPrivacy() throws Exception {
        Fixture f = fixture();
        teamApplicationService.apply(f.applicant(), f.team().id());
        mockMvc.perform(get("/api/teams/" + f.team().id()).with(as(f.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.myMembershipStatus").isEmpty())
                .andExpect(jsonPath("$.canCreateTask").value(false))
                .andExpect(jsonPath("$.approvedMemberCount").value(1));
        mockMvc.perform(get("/api/teams/" + f.team().id()).with(as(f.applicant())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.myMembershipStatus").value("PENDING"))
                .andExpect(jsonPath("$.canApply").value(false)).andExpect(jsonPath("$.canCreateTask").value(false));
        mockMvc.perform(get("/api/teams/" + f.team().id() + "/members").with(as(f.applicant())))
                .andExpect(status().isForbidden());
        for (UUID caller : List.of(f.leader(), f.manager())) {
            mockMvc.perform(get("/api/teams/" + f.team().id() + "/members").with(as(caller)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].name").value("leader")).andExpect(jsonPath("$[0].role").value("LEADER"))
                    .andExpect(jsonPath("$[0].email").doesNotExist())
                    .andExpect(jsonPath("$[0].googleSubject").doesNotExist());
        }
        for (UUID caller : List.of(f.manager(), f.applicant())) {
            mockMvc.perform(get("/api/teams/" + f.team().id() + "/applications").with(as(caller)))
                    .andExpect(status().isForbidden());
        }
        mockMvc.perform(get("/api/teams/" + f.team().id() + "/applications?status=INVALID").with(as(f.leader())))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/teams/" + f.team().id() + "/applications?status=REJECTED").with(as(f.leader())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(get("/api/teams/99999999").with(as(f.leader())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
        mockMvc.perform(get("/api/spaces/99999999/teams").with(as(f.leader())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SPACE_NOT_FOUND"));
    }

    @Test
    @DisplayName("같은 스페이스의 두 팀에 동시에 신청하면 하나만 성공하고 모든 팀의 신청 안내를 갱신한다")
    void concurrentApplicationsAcrossTeams() throws Exception {
        Fixture f = fixture();
        UUID leader2 = user("leader2");
        spaceMembershipRepository.save(new SpaceMembership(f.space().getId(), leader2, SpaceMemberRole.USER));
        TeamDetailResponse second = teamService.createTeam(leader2, f.space().getId(), "다른 팀");
        assertThat(race(() -> teamApplicationService.apply(f.applicant(), f.team().id()),
                () -> teamApplicationService.apply(f.applicant(), second.id())))
                .containsExactlyInAnyOrder("OK", "APPLICATION_CONFLICT");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM team_memberships WHERE user_id = ? AND status = 'PENDING'",
                Long.class, f.applicant())).isEqualTo(1);
        for (Long teamId : List.of(f.team().id(), second.id())) {
            mockMvc.perform(get("/api/teams/" + teamId).with(as(f.applicant())))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.canApply").value(false));
        }
        assertCode(() -> teamService.createTeam(f.applicant(), f.space().getId(), "세 번째"), "APPLICATION_CONFLICT");
    }

    @Test
    @DisplayName("팀 생성과 가입 신청이 경합해도 같은 스페이스에는 대기 신청 또는 승인 소속 하나만 생긴다")
    void concurrentTeamCreationAndApplication() throws Exception {
        Fixture fixture = fixture();

        List<String> results = race(() -> teamApplicationService.apply(fixture.applicant(), fixture.team().id()),
                () -> teamService.createTeam(fixture.applicant(), fixture.space().getId(), "직접 만든 팀"));

        assertThat(results).containsOnlyOnce("OK");
        assertThat(results).containsAnyOf("APPLICATION_CONFLICT", "ALREADY_TEAM_MEMBER");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM team_memberships WHERE space_id=? AND user_id=? AND status IN ('PENDING','APPROVED')",
                Long.class, fixture.space().getId(), fixture.applicant())).isEqualTo(1);
    }

    @Test
    @DisplayName("동일 가입 신청의 동시 승인·거절은 하나만 처리한다")
    void concurrentMembershipDecisions() throws Exception {
        Fixture f = fixture();
        TeamMembership a = teamApplicationService.apply(f.applicant(), f.team().id());
        assertThat(race(() -> teamApplicationService.decideApplication(f.leader(), a.getId(), TeamMembershipStatus.APPROVED),
                () -> teamApplicationService.decideApplication(f.leader(), a.getId(), TeamMembershipStatus.REJECTED)))
                .containsExactlyInAnyOrder("OK", "APPLICATION_ALREADY_DECIDED");
        if (jdbcTemplate.queryForObject("SELECT status FROM team_memberships WHERE id = ?", String.class, a.getId()).equals("REJECTED")) {
            teamApplicationService.apply(f.applicant(), f.team().id());
            teamApplicationService.decideApplication(f.leader(), a.getId(), TeamMembershipStatus.APPROVED);
        }
        setBuilding(f.space().getId(), "LOCKED");
        mockMvc.perform(get("/api/teams/" + f.team().id() + "/members").with(as(f.leader())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].role").value("MEMBER"));
        mockMvc.perform(get("/api/teams/" + f.team().id()).with(as(f.applicant())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.canCreateTask").value(true))
                .andExpect(jsonPath("$.canApply").value(false));
    }

    @Test
    @DisplayName("동시 팀 생성은 같은 사용자의 승인 소속을 하나만 만든다")
    void concurrentTeamCreation() throws Exception {
        UUID manager = user("manager");
        Space space = openSpace(manager);
        assertThat(race(() -> teamService.createTeam(manager, space.getId(), "팀 A"),
                () -> teamService.createTeam(manager, space.getId(), "팀 B")))
                .containsExactlyInAnyOrder("OK", "ALREADY_TEAM_MEMBER");
        assertThat(count("teams")).isEqualTo(1);
        assertThat(count("team_memberships")).isEqualTo(1);
    }

    @Test
    @DisplayName("스페이스 잠금을 기다린 가입 승인은 평가 참여자 확정 이후 차단된다")
    void approvalRechecksMembershipFreezeAfterLock() throws Exception {
        Fixture f = fixture();
        TeamMembership application = teamApplicationService.apply(f.applicant(), f.team().id());
        var executor = Executors.newSingleThreadExecutor();
        CountDownLatch entered = new CountDownLatch(1);
        try {
            var future = new TransactionTemplate(platformTransactionManager).execute(tx -> {
                spaceRepository.findByIdForUpdate(f.space().getId()).orElseThrow();
                var waiting = executor.submit(() -> {
                    entered.countDown();
                    return outcome(() -> teamApplicationService.decideApplication(f.leader(), application.getId(),
                            TeamMembershipStatus.APPROVED));
                });
                await(entered);
                setBuilding(f.space().getId(), "LOCKED");
                return waiting;
            });
            assertThat(future.get(10, TimeUnit.SECONDS)).isEqualTo("MEMBERSHIP_LOCKED");
            assertThat(jdbcTemplate.queryForObject("SELECT status FROM team_memberships WHERE id = ?",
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
        spaceMembershipRepository.save(new SpaceMembership(f.space().getId(), other, SpaceMemberRole.USER));
        TeamDetailResponse second = teamService.createTeam(other, f.space().getId(), "두 번째");
        mockMvc.perform(get("/api/spaces/" + f.space().getId() + "/teams").with(as(f.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(second.id()));
        mockMvc.perform(get("/api/teams/" + f.team().id()).with(as(f.applicant())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.canApply").value(true))
                .andExpect(jsonPath("$.myMembershipStatus").isEmpty());
        teamApplicationService.apply(f.applicant(), f.team().id());
        UUID later = user("later");
        spaceMembershipRepository.save(new SpaceMembership(f.space().getId(), later, SpaceMemberRole.USER));
        teamApplicationService.apply(later, f.team().id());
        mockMvc.perform(get("/api/teams/" + f.team().id() + "/applications").with(as(f.leader())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].name").value("later"))
                .andExpect(jsonPath("$[1].name").value("applicant"))
                .andExpect(jsonPath("$[0].canApprove").value(true))
                .andExpect(jsonPath("$[0].email").doesNotExist());
    }

    @Test
    @DisplayName("대기 신청의 승인 가능 여부는 다른 팀 승인 상태와 스페이스 구성 잠금을 반영한다")
    void applicationApprovalHintReflectsExistingMembershipAndSpaceLock() throws Exception {
        // given
        Fixture fixture = fixture();
        UUID approvedApplicant = user("approved-applicant");
        spaceMembershipRepository.save(new SpaceMembership(fixture.space().getId(), approvedApplicant, SpaceMemberRole.USER));
        teamService.createTeam(approvedApplicant, fixture.space().getId(), "다른 팀");
        teamMembershipRepository.save(new TeamMembership(fixture.team().id(), fixture.space().getId(), approvedApplicant,
                TeamMembershipStatus.PENDING, NOW.minusMinutes(1)));
        teamApplicationService.apply(fixture.applicant(), fixture.team().id());
        String path = "/api/teams/" + fixture.team().id() + "/applications";

        // when / then
        mockMvc.perform(get(path).with(as(fixture.leader())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("applicant"))
                .andExpect(jsonPath("$[0].canApprove").value(true))
                .andExpect(jsonPath("$[1].name").value("approved-applicant"))
                .andExpect(jsonPath("$[1].canApprove").value(false));

        setBuilding(fixture.space().getId(), "LOCKED");
        mockMvc.perform(get(path).with(as(fixture.leader())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].canApprove").value(false))
                .andExpect(jsonPath("$[1].canApprove").value(false));
    }

    @Test
    @DisplayName("같은 기간을 같은 시각에 저장해도 버전을 증가시켜 이전 요청의 재사용을 차단한다")
    void unchangedPeriodStillAdvancesVersion() {
        UUID manager = user("manager");
        Space space = openSpace(manager);
        assertThat(spaceService.updateTeamBuildingPeriod(manager, space.getId(),
                space.getTeamBuildingOpensAt(), space.getTeamBuildingClosesAt(), 0L).version()).isEqualTo(1);
        assertCode(() -> spaceService.updateTeamBuildingPeriod(manager, space.getId(),
                space.getTeamBuildingOpensAt(), space.getTeamBuildingClosesAt(), 0L), "VERSION_CONFLICT");
        assertThat(count("activity_logs")).isEqualTo(1);
    }

    private Fixture fixture() {
        UUID manager = user("manager");
        UUID leader = user("leader");
        UUID applicant = user("applicant");
        Space space = openSpace(manager);
        spaceMembershipRepository.save(new SpaceMembership(space.getId(), leader, SpaceMemberRole.USER));
        spaceMembershipRepository.save(new SpaceMembership(space.getId(), applicant, SpaceMemberRole.USER));
        return new Fixture(manager, leader, applicant, space, teamService.createTeam(leader, space.getId(), "팀"));
    }

    private Space openSpace(UUID manager) {
        Space space = spaceService.createSpace(manager, "공간", null, NOW.plusDays(30), NOW.plusDays(60));
        jdbcTemplate.update("UPDATE spaces SET team_building_opens_at = ?, team_building_closes_at = ? WHERE id = ?",
                NOW.minusDays(1), NOW.plusDays(1), space.getId());
        return spaceRepository.findById(space.getId()).orElseThrow();
    }

    private UUID user(String subject) {
        return authService.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id();
    }

    private RequestPostProcessor as(UUID user) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(user.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private void setBuilding(Long id, String state) {
        LocalDateTime opens = NOW.minusDays(1);
        LocalDateTime closes = NOW.plusDays(1);
        LocalDateTime locked = null;
        switch (state) {
            case "NOT_CONFIGURED" -> { opens = null; closes = null; }
            case "SCHEDULED" -> opens = NOW.plusSeconds(1);
            case "OPEN" -> opens = NOW;
            case "CLOSED" -> closes = NOW;
            case "LOCKED" -> { opens = null; closes = null; locked = NOW; }
        }
        jdbcTemplate.update("UPDATE spaces SET team_building_opens_at = ?, team_building_closes_at = ?, membership_locked_at = ? WHERE id = ?",
                opens, closes, locked, id);
    }

    private ResultActions periodPatch(
            UUID user, Long spaceId, LocalDateTime opens, LocalDateTime closes, long version) throws Exception {
        return mockMvc.perform(patch("/api/spaces/" + spaceId + "/team-building-period").with(as(user)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"teamBuildingOpensAt\":\"" + opens + "\",\"teamBuildingClosesAt\":\"" + closes
                        + "\",\"expectedVersion\":" + version + "}"));
    }

    private long count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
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

    private record Fixture(UUID manager, UUID leader, UUID applicant, Space space, TeamDetailResponse team) {
    }
}
