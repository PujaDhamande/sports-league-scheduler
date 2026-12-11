package com.example.scheduler.engine;

import com.example.scheduler.model.InputConfig;
import com.example.scheduler.model.ScheduleResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ScheduleEngineTest {

    private final ScheduleEngine engine = new ScheduleEngine();

    @Test
    void generatesAllSixMatchesForFourTeamsAndPassesHardConstraints() {
        ScheduleResult result = engine.generate(sampleInput());

        assertEquals("SUCCESS", result.status());
        assertEquals(6, result.totalRequiredMatches());
        assertEquals(6, result.scheduledMatches());
        assertTrue(result.hardConstraintValidation().values().stream().allMatch(Boolean::booleanValue));
    }

    @Test
    void reportsInfeasibleWhenOnlyOneDateIsAvailableForFourTeams() {
        InputConfig original = sampleInput();
        InputConfig tooFewDates = new InputConfig(
                original.leagueName(), original.teams(),
                List.of("2027-01-10"), original.timeSlots(),
                original.venues().stream().map(v ->
                        new InputConfig.VenueInput(v.name(), List.of("2027-01-10"),
                                v.availableTimeSlots())).toList(),
                original.venueDistancesKm(), original.optimizationWeights());

        ScheduleResult result = engine.generate(tooFewDates);

        assertEquals("INFEASIBLE", result.status());
        assertEquals(6, result.unscheduledMatches());
    }

    @Test
    void rejectsDuplicateTeamNames() {
        InputConfig original = sampleInput();
        InputConfig invalid = new InputConfig(
                original.leagueName(),
                List.of(original.teams().get(0), original.teams().get(0)),
                original.availableDates(), original.timeSlots(), original.venues(),
                original.venueDistancesKm(), original.optimizationWeights());

        assertThrows(IllegalArgumentException.class, () -> engine.generate(invalid));
    }

    private InputConfig sampleInput() {
        List<String> dates = List.of("2027-01-10", "2027-01-12", "2027-01-14",
                "2027-01-16", "2027-01-18", "2027-01-20");
        List<String> times = List.of("10:00", "14:00");
        List<InputConfig.TeamInput> teams = List.of(
                new InputConfig.TeamInput("India", "Pune"),
                new InputConfig.TeamInput("Australia", "Delhi"),
                new InputConfig.TeamInput("England", "Mumbai"),
                new InputConfig.TeamInput("South Africa", "Pune")
        );
        List<InputConfig.VenueInput> venues = List.of(
                new InputConfig.VenueInput("Pune", dates, times),
                new InputConfig.VenueInput("Mumbai", dates, times),
                new InputConfig.VenueInput("Delhi", dates, times)
        );
        List<InputConfig.DistanceInput> distances = List.of(
                new InputConfig.DistanceInput("Pune", "Pune", 0),
                new InputConfig.DistanceInput("Mumbai", "Mumbai", 0),
                new InputConfig.DistanceInput("Delhi", "Delhi", 0),
                new InputConfig.DistanceInput("Pune", "Mumbai", 150),
                new InputConfig.DistanceInput("Pune", "Delhi", 1400),
                new InputConfig.DistanceInput("Mumbai", "Delhi", 1150)
        );
        return new InputConfig("International Cricket League", teams, dates, times,
                venues, distances, new InputConfig.OptimizationWeights(5, 1, 3));
    }
}
