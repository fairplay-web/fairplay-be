package com.fairplay.evaluation.dto.response;

import java.math.BigDecimal;

public record PeerScoreAverages(BigDecimal taskExecution, BigDecimal responsibility,
                                BigDecimal collaboration, BigDecimal communication) {
}
