package com.example.scheduler.model;

import java.util.List;
import java.util.Map;

public record ScheduleResult(
        String status,
        String leagueName,
        int totalTeams,
        int totalRequiredMatches,
        int scheduledMatches,
        int unscheduledMatches,
        String message,
        Map<String, Boolean> hardConstraintValidation,
        List<Fixture> fixtures,
        OptimizationReport optimization
) {
    public record OptimizationReport(
            double totalPenaltyScore,
            double homeAwayPenalty,
            double travelDistanceKm,
            double restFairnessPenalty,
            String method,
            String note
    ) {}
}
