package com.fairplay.evaluation.repository;

import com.fairplay.evaluation.entity.EvaluationRoundParticipant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface EvaluationRoundParticipantRepository extends JpaRepository<EvaluationRoundParticipant, Long> {
    Optional<EvaluationRoundParticipant> findByRoundIdAndUserId(Long roundId, UUID userId);
    List<EvaluationRoundParticipant> findByRoundIdAndTeamIdOrderByUserIdAsc(Long roundId, Long teamId);
    List<EvaluationRoundParticipant> findByRoundIdOrderByUserIdAsc(Long roundId);
    List<EvaluationRoundParticipant> findByRoundIdIn(Collection<Long> roundIds);
    long countByRoundId(Long roundId);
}
