package com.fairplay.teamhome.dto;

import java.util.List;

public record HomePreferencesResponse(Long teamId, List<String> widgets, String memo) { }
