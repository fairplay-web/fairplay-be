package com.fairplay.teamhome.dto;

import com.fairplay.teamhome.entity.HomePreferences;
import java.util.List;

public record HomePreferencesResponse(Long teamId, List<String> widgets, String memo) {
    public static HomePreferencesResponse from(Long teamId, HomePreferences preferences) {
        return new HomePreferencesResponse(teamId, preferences.getWidgets(), preferences.getMemo());
    }
}
