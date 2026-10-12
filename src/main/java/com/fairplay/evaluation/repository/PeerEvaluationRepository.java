package com.fairplay.evaluation.repository;

import com.fairplay.evaluation.entity.PeerEvaluation;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PeerEvaluationRepository extends JpaRepository<PeerEvaluation, Long> {
    Optional<PeerEvaluation> findByRoundIdAndEvaluatorIdAndTargetId(Long roundId, UUID evaluatorId, UUID targetId);
    List<PeerEvaluation> findByRoundIdAndEvaluatorIdOrderByTargetIdAsc(Long roundId, UUID evaluatorId);
    List<PeerEvaluation> findByRoundId(Long roundId);
}
