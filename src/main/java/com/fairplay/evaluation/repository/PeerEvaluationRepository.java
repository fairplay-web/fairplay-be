package com.fairplay.evaluation.repository;

import com.fairplay.evaluation.entity.PeerEvaluation;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PeerEvaluationRepository extends JpaRepository<PeerEvaluation, Long> {
    Optional<PeerEvaluation> findByRoundIdAndEvaluatorIdAndTargetId(Long roundId, UUID evaluatorId, UUID targetId);
    List<PeerEvaluation> findByRoundIdAndEvaluatorIdOrderByTargetIdAsc(Long roundId, UUID evaluatorId);
    @Query("""
            select evaluation from PeerEvaluation evaluation
            where evaluation.roundId = :roundId and evaluation.targetId in (
                select participant.userId from EvaluationRoundParticipant participant
                where participant.roundId = :roundId and participant.teamId = :teamId
            )
            """)
    List<PeerEvaluation> findByRoundIdAndTargetTeamId(@Param("roundId") Long roundId, @Param("teamId") Long teamId);
}
