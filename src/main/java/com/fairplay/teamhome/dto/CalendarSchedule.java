package com.fairplay.teamhome.dto;

import com.fairplay.common.api.ApiException;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public record CalendarSchedule(String mode, List<LocalDate> dates, String frequency,
                               List<Integer> weekdays, LocalDate until) {
    private static final Set<String> MODES = Set.of("single", "range", "multiple", "repeat");
    private static final Set<String> FREQUENCIES = Set.of("weekly", "monthly", "yearly");

    public CalendarSchedule validateAndNormalize(LocalDate firstDate) {
        if (mode == null || !MODES.contains(mode)) throw ApiException.invalidRequest();
        if ("multiple".equals(mode)) {
            if (dates == null || dates.isEmpty() || dates.size() > 366 || dates.stream().anyMatch(Objects::isNull)
                    || new HashSet<>(dates).size() != dates.size()
                    || dates.stream().anyMatch(date -> !validDate(date))
                    || !dates.stream().min(LocalDate::compareTo).orElseThrow().equals(firstDate)) {
                throw ApiException.invalidRequest();
            }
        } else if (dates != null) {
            throw ApiException.invalidRequest();
        }
        if ("repeat".equals(mode)) {
            if (frequency == null || !FREQUENCIES.contains(frequency)
                    || (until != null && (!validDate(until) || until.isBefore(firstDate)))) {
                throw ApiException.invalidRequest();
            }
            if ("weekly".equals(frequency)) {
                if (weekdays == null || weekdays.isEmpty() || weekdays.size() > 7 || weekdays.stream().anyMatch(Objects::isNull)
                        || new HashSet<>(weekdays).size() != weekdays.size()
                        || weekdays.stream().anyMatch(day -> day < 0 || day > 6)) {
                    throw ApiException.invalidRequest();
                }
            } else if (weekdays != null) {
                throw ApiException.invalidRequest();
            }
        } else if (frequency != null || weekdays != null || until != null) {
            throw ApiException.invalidRequest();
        }
        return new CalendarSchedule(mode, dates == null ? null : dates.stream().sorted().toList(), frequency,
                weekdays == null ? null : weekdays.stream().sorted().toList(), until);
    }

    public boolean occursOn(LocalDate date, LocalDate firstDate) {
        if (date.isBefore(firstDate)) return false;
        return switch (mode) {
            case "multiple" -> dates.contains(date);
            case "repeat" -> (until == null || !date.isAfter(until)) && switch (frequency) {
                case "weekly" -> weekdays.contains(date.getDayOfWeek().getValue() % 7);
                case "monthly" -> date.getDayOfMonth() == firstDate.getDayOfMonth();
                case "yearly" -> date.getMonthValue() == firstDate.getMonthValue()
                        && date.getDayOfMonth() == firstDate.getDayOfMonth();
                default -> false;
            };
            default -> date.equals(firstDate);
        };
    }

    public static boolean validDate(LocalDate date) {
        return date != null && date.getYear() >= 1 && date.getYear() <= 9999;
    }
}
