package com.fairplay.teamhome.entity;

import com.fairplay.common.api.ApiException;
import com.fairplay.teamhome.dto.UpdateHomePreferencesRequest;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.Getter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Getter
@Entity
@Table(name = "home_preferences")
public class HomePreferences {
    public static final List<String> DEFAULT_WIDGETS = List.of("calendar", "progress", "contribution");
    private static final Set<String> WIDGET_IDS = Set.of("calendar", "progress", "contribution", "attention",
            "upcoming", "mywork", "evaluation", "report", "members", "memo", "status");

    @Id @Column(name = "membership_id")
    private Long membershipId;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb")
    private List<String> widgets;
    @Column(nullable = false, length = 3000)
    private String memo;

    protected HomePreferences() { }

    public HomePreferences(Long membershipId) {
        this.membershipId = membershipId;
        widgets = DEFAULT_WIDGETS;
        memo = "";
    }

    public void revise(UpdateHomePreferencesRequest request) {
        if (request.getWidgets() == null && request.getMemo() == null) throw ApiException.invalidRequest();
        if (request.getWidgets() != null) {
            if (new HashSet<>(request.getWidgets()).size() != request.getWidgets().size()
                    || !WIDGET_IDS.containsAll(request.getWidgets())) throw ApiException.invalidRequest();
            widgets = List.copyOf(request.getWidgets());
        }
        if (request.getMemo() != null) memo = request.getMemo();
    }
}
