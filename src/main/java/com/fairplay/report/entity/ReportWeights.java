package com.fairplay.report.entity;

import com.fairplay.common.api.ApiException;
import com.fairplay.report.json.ReportPercentDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

public record ReportWeights(
        @JsonDeserialize(using = ReportPercentDeserializer.class) Integer taskPercent,
        @JsonDeserialize(using = ReportPercentDeserializer.class) Integer midPercent,
        @JsonDeserialize(using = ReportPercentDeserializer.class) Integer finalPercent) {
    public ReportWeights {
        if (!validPercent(taskPercent) || !validPercent(midPercent) || !validPercent(finalPercent)
                || taskPercent + midPercent + finalPercent != 100) {
            throw ApiException.invalidRequest();
        }
    }

    public static ReportWeights defaults() { return new ReportWeights(70, 10, 20); }

    private static boolean validPercent(Integer percent) {
        return percent != null && percent >= 0 && percent <= 100;
    }
}
