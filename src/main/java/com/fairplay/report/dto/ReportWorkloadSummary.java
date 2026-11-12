package com.fairplay.report.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public record ReportWorkloadSummary(BigDecimal equalSharePercent, BigDecimal formerMemberCompletedWorkSharePercent,
                                    List<Member> members) {
    public ReportWorkloadSummary { members = List.copyOf(members); }

    public record Member(UUID userId, String name, BigDecimal completedWorkSharePercent,
                         BigDecimal relativeToTeamAveragePercent) { }
}
