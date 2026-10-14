package com.fairplay.evaluation.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.Map;

public record PeerScores(int taskExecution, int responsibility, int collaboration, int communication) {
    public Map<String, Integer> toMap() {
        return Map.of("taskExecution", taskExecution, "responsibility", responsibility,
                "collaboration", collaboration, "communication", communication);
    }

    public static PeerScores from(Map<String, Integer> scores) {
        return new PeerScores(scores.get("taskExecution"), scores.get("responsibility"),
                scores.get("collaboration"), scores.get("communication"));
    }

    @JsonIgnore
    public boolean isValid() {
        return isScore(taskExecution) && isScore(responsibility) && isScore(collaboration) && isScore(communication);
    }

    public boolean requiresReason() {
        return taskExecution <= 2 || responsibility <= 2 || collaboration <= 2 || communication <= 2;
    }

    private boolean isScore(int score) { return score >= 1 && score <= 5; }
}
