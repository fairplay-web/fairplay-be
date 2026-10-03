package com.fairplay.common.api;

import java.sql.SQLException;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApiExceptionHandlerTest {
    private final ApiExceptionHandler handler = new ApiExceptionHandler();

    @ParameterizedTest
    @CsvSource({"uk_space_membership_space_user,ALREADY_SPACE_MEMBER",
            "uk_team_membership_team_user,APPLICATION_CONFLICT",
            "uk_team_membership_approved_space_user,ALREADY_TEAM_MEMBER"})
    void mapsKnownMembershipConstraintsWithoutLeakingDatabaseDetails(String constraint, String code) {
        var response = handler.handleMembershipConflict(integrityError(constraint));
        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(response.getBody().code()).isEqualTo(code);
        assertThat(response.getBody().message()).doesNotContain("SQL", "secret", constraint);
    }

    @Test
    void doesNotTurnUnknownIntegrityErrorsIntoMembershipConflicts() {
        var error = integrityError("unexpected_constraint");
        assertThatThrownBy(() -> handler.handleMembershipConflict(error)).isSameAs(error);
    }

    @Test
    void optimisticWriteConflictReturnsConflictAndReloadGuidance() {
        var response = handler.handleVersionConflict(new OptimisticLockingFailureException("DB details"));
        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(response.getBody().code()).isEqualTo("VERSION_CONFLICT");
        assertThat(response.getBody().message()).doesNotContain("DB details");
    }

    private DataIntegrityViolationException integrityError(String constraint) {
        return new DataIntegrityViolationException("SQL secret", new ConstraintViolationException(
                "SQL secret", new SQLException("SQL secret"), constraint));
    }
}
