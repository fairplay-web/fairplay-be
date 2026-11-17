package com.fairplay.evaluation.repository;

import com.fairplay.evaluation.entity.EvaluationRound;
import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EvaluationRoundRepository extends JpaRepository<EvaluationRound, Long> {
    List<EvaluationRound> findBySpaceIdOrderByOpensAtAscIdAsc(Long spaceId);
    Optional<EvaluationRound> findBySpaceIdAndType(Long spaceId, EvaluationRoundType type);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select round from EvaluationRound round where round.spaceId=:spaceId and round.type=:type")
    Optional<EvaluationRound> findBySpaceIdAndTypeForUpdate(@Param("spaceId") Long spaceId,
                                                            @Param("type") EvaluationRoundType type);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select round from EvaluationRound round where round.id=:id")
    Optional<EvaluationRound> findByIdForUpdate(@Param("id") Long id);
    Optional<EvaluationRound> findBySpaceIdAndTypeAndStatus(Long spaceId, EvaluationRoundType type,
                                                             EvaluationRoundStatus status);
    List<EvaluationRound> findBySpaceIdAndStatus(Long spaceId, EvaluationRoundStatus status);
    @Query("select round.id from EvaluationRound round where round.status='OPEN' and round.closesAt<=:now order by round.closesAt, round.id")
    List<Long> findExpiredOpenIds(@Param("now") LocalDateTime now);
    @Query("select round.id from EvaluationRound round where round.status='DRAFT' and round.opensAt<=:now and round.closesAt>:now order by round.opensAt, round.id")
    List<Long> findDueDraftIds(@Param("now") LocalDateTime now);
    @Query("""
            select round.closesAt from EvaluationRound round
            where round.spaceId = (select team.spaceId from Team team where team.id = :teamId)
                and round.type = :type
            """)
    Optional<LocalDateTime> findClosesAtByTeamIdAndType(@Param("teamId") Long teamId,
                                                          @Param("type") EvaluationRoundType type);
}
