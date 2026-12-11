package com.example.scheduler.model;

import java.util.List;

/**
 * Input contract. Dates use ISO format yyyy-MM-dd and slots use HH:mm.
 */
public record InputConfig(
        String leagueName,
        List<TeamInput> teams,
        List<String> availableDates,
        List<String> timeSlots,
        List<VenueInput> venues,
        List<DistanceInput> venueDistancesKm,
        OptimizationWeights optimizationWeights
) {
    public record TeamInput(String name, String homeVenue) {}
    public record VenueInput(
            String name,
            List<String> availableDates,
            List<String> availableTimeSlots
    ) {}
    public record DistanceInput(String from, String to, double distanceKm) {}
    public record OptimizationWeights(
            double homeAway,
            double travel,
            double restFairness
    ) {}
}
