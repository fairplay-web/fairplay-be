package com.fairplay.evaluation.dto.response;

import java.math.BigDecimal;

public record MidFeedbackWorkSummary(long completedTaskCount, long inProgressTaskCount,
                                     long overdueTaskCount, BigDecimal completedWorkSharePercent) { }
