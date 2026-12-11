package com.example.scheduler.engine;

import com.example.scheduler.model.*;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Creates a single round-robin match schedule where every team
 * plays against every other team exactly once.
 *
 * Backtracking is used to make sure that:
 * - Each team plays only one match per day.
 * - No team has two matches at the same time.
 * - Only available dates and time slots are used.
 * - The venue is available for the selected date and time.
 * - The same venue is not assigned to multiple matches at the same time.
 *
 * The schedule is then improved by:
 * - Balancing home and away matches.
 * - Reducing team travel distance.
 * - Maintaining fair rest gaps between matches.
 *
 * The optimization tries to find a better schedule
 */
public class ScheduleEngine {

    private static final int MAX_BACKTRACK_NODES = 2_000_000;
    private static final int MAX_LOCAL_SEARCH_ITERATIONS = 100;

    private List<MatchPair> pairs;
    private List<Slot> slots;
    private InputConfig input;
    private Map<String, InputConfig.TeamInput> teamByName;
    private Map<String, InputConfig.VenueInput> venueByName;
    private Map<String, Double> distanceMap;
    private List<Assignment> working;
    private List<Assignment> firstSolution;
    private long visitedNodes;

    // Handles the complete scheduling process from input validation
    // to match generation and final schedule creation.
    public ScheduleResult generate(InputConfig config) {
        validateInput(config);
        this.input = config;
        initializeLookups();

        this.pairs = generatePairs(config.teams());
        this.slots = buildSlots(config);
        this.working = new ArrayList<>();
        this.firstSolution = null;
        this.visitedNodes = 0;

        boolean found = backtrack(0);
        if (!found) {
            return infeasibleResult();
        }

        List<Assignment> best = new ArrayList<>(firstSolution);
        best = optimize(best);

        Map<String, Boolean> validation = validateHardConstraints(best);
        boolean allValid = validation.values().stream().allMatch(Boolean::booleanValue);

        List<Fixture> fixtures = new ArrayList<>();
        for (int i = 0; i < best.size(); i++) {
            Assignment a = best.get(i);
            fixtures.add(new Fixture(i + 1, a.homeTeam, a.awayTeam,
                    a.date.toString(), a.time.toString(), a.venue));
        }

        Score score = score(best);
        return new ScheduleResult(
                allValid ? "SUCCESS" : "VALIDATION_FAILED",
                config.leagueName(),
                config.teams().size(),
                pairs.size(),
                fixtures.size(),
                pairs.size() - fixtures.size(),
                allValid
                        ? "A complete single round-robin schedule was generated and all hard constraints passed."
                        : "A schedule was generated but final hard-constraint validation failed.",
                validation,
                fixtures,
                new ScheduleResult.OptimizationReport(
                        round(score.total, 2),
                        round(score.homeAway, 2),
                        round(score.travel, 2),
                        round(score.rest, 2),
                        "Backtracking + deterministic best-improvement local search",
                        "Soft constraints are optimized heuristically. The result is the best schedule found by the configured search, not a proof of global optimum."
                )
        );
    }

    // Checks whether the input data is correct and all required
    // information is available before generating the schedule.
    private void validateInput(InputConfig c) {
        if (c == null) throw new IllegalArgumentException("Input JSON is empty.");
        requireText(c.leagueName(), "leagueName");
        if (c.teams() == null || c.teams().size() < 2)
            throw new IllegalArgumentException("At least two teams are required.");
        if (c.availableDates() == null || c.availableDates().isEmpty())
            throw new IllegalArgumentException("availableDates must not be empty.");
        if (c.timeSlots() == null || c.timeSlots().isEmpty())
            throw new IllegalArgumentException("timeSlots must not be empty.");
        if (c.venues() == null || c.venues().isEmpty())
            throw new IllegalArgumentException("At least one venue is required.");
        if (c.venueDistancesKm() == null)
            throw new IllegalArgumentException("venueDistancesKm must be provided, including team home venues.");

        Set<String> teamNames = new HashSet<>();
        Set<String> venueNames = new HashSet<>();
        Set<LocalDate> dates = new HashSet<>();
        Set<LocalTime> times = new HashSet<>();

        for (InputConfig.TeamInput t : c.teams()) {
            if (t == null) throw new IllegalArgumentException("Team entries cannot be null.");
            requireText(t.name(), "team.name");
            requireText(t.homeVenue(), "team.homeVenue");
            if (!teamNames.add(t.name()))
                throw new IllegalArgumentException("Duplicate team name: " + t.name());
        }
        for (String d : c.availableDates()) {
            LocalDate parsed = parseDate(d);
            if (!dates.add(parsed))
                throw new IllegalArgumentException("Duplicate available date: " + d);
        }
        for (String t : c.timeSlots()) {
            LocalTime parsed = parseTime(t);
            if (!times.add(parsed))
                throw new IllegalArgumentException("Duplicate time slot: " + t);
        }
        for (InputConfig.VenueInput v : c.venues()) {
            if (v == null) throw new IllegalArgumentException("Venue entries cannot be null.");
            requireText(v.name(), "venue.name");
            if (!venueNames.add(v.name()))
                throw new IllegalArgumentException("Duplicate venue name: " + v.name());
            if (v.availableDates() == null || v.availableTimeSlots() == null)
                throw new IllegalArgumentException("Venue availability lists are required: " + v.name());
            for (String d : v.availableDates()) parseDate(d);
            for (String t : v.availableTimeSlots()) parseTime(t);
        }
        for (InputConfig.TeamInput t : c.teams()) {
            if (!venueNames.contains(t.homeVenue()))
                throw new IllegalArgumentException("Unknown home venue for team " + t.name() + ": " + t.homeVenue());
        }
        Set<String> suppliedDistancePairs = new HashSet<>();
        for (InputConfig.DistanceInput d : c.venueDistancesKm()) {
            if (d == null || !venueNames.contains(d.from()) || !venueNames.contains(d.to()))
                throw new IllegalArgumentException("Distance entries must reference configured venues.");
            if (!Double.isFinite(d.distanceKm()) || d.distanceKm() < 0)
                throw new IllegalArgumentException("Distances must be finite and non-negative.");
            suppliedDistancePairs.add(distanceKey(d.from(), d.to()));
            suppliedDistancePairs.add(distanceKey(d.to(), d.from()));
        }
        for (String from : venueNames) {
            for (String to : venueNames) {
                if (!suppliedDistancePairs.contains(distanceKey(from, to))) {
                    throw new IllegalArgumentException(
                            "Missing venue distance: " + from + " -> " + to
                                    + ". Supply a complete symmetric distance matrix.");
                }
            }
        }
        InputConfig.OptimizationWeights w = c.optimizationWeights();
        if (w == null || w.homeAway() < 0 || w.travel() < 0 || w.restFairness() < 0)
            throw new IllegalArgumentException("Optimization weights must be supplied and non-negative.");
    }

    // Prepares the required lookup data to make scheduling faster
    // and easier.
    private void initializeLookups() {
        teamByName = new LinkedHashMap<>();
        input.teams().forEach(t -> teamByName.put(t.name(), t));
        venueByName = new LinkedHashMap<>();
        input.venues().forEach(v -> venueByName.put(v.name(), v));
        distanceMap = new HashMap<>();
        for (InputConfig.DistanceInput d : input.venueDistancesKm()) {
            distanceMap.put(distanceKey(d.from(), d.to()), d.distanceKm());
            distanceMap.put(distanceKey(d.to(), d.from()), d.distanceKm());
        }
        for (String venue : venueByName.keySet()) {
            if (!distanceMap.containsKey(distanceKey(venue, venue)))
                distanceMap.put(distanceKey(venue, venue), 0.0);
        }
    }

    // Creates all possible team combinations so that every team
    // plays against every other team exactly once.
    private List<MatchPair> generatePairs(List<InputConfig.TeamInput> teams) {
        List<MatchPair> result = new ArrayList<>();
        for (int i = 0; i < teams.size(); i++) {
            for (int j = i + 1; j < teams.size(); j++) {
                result.add(new MatchPair(teams.get(i).name(), teams.get(j).name()));
            }
        }
        return result;
    }

    // Creates all possible match slots using the available dates,
    // time slots, and venues.
    private List<Slot> buildSlots(InputConfig c) {
        List<LocalDate> dates = c.availableDates().stream().map(ScheduleEngine::parseDate).sorted().toList();
        List<LocalTime> times = c.timeSlots().stream().map(ScheduleEngine::parseTime).sorted().toList();
        List<Slot> result = new ArrayList<>();
        for (LocalDate date : dates) {
            for (InputConfig.VenueInput venue : c.venues()) {
                Set<String> venueDates = new HashSet<>(venue.availableDates());
                Set<String> venueTimes = new HashSet<>(venue.availableTimeSlots());
                if (!venueDates.contains(date.toString())) continue;
                for (LocalTime time : times) {
                    if (venueTimes.contains(time.toString())) {
                        result.add(new Slot(date, time, venue.name()));
                    }
                }
            }
        }
        return result;
    }

    // Tries to assign matches to available slots one by one.
    // If a match cannot be scheduled, it goes back and tries
    // another available slot.
    private boolean backtrack(int index) {
        if (index == pairs.size()) {
            firstSolution = new ArrayList<>(working);
            return true;
        }
        if (++visitedNodes > MAX_BACKTRACK_NODES) return false;

        MatchPair pair = pairs.get(index);
        for (Slot slot : slots) {
            Assignment homeFirst = new Assignment(pair.first, pair.second,
                    slot.date, slot.time, slot.venue);
            if (canPlace(homeFirst, working)) {
                working.add(homeFirst);
                if (backtrack(index + 1)) return true;
                working.remove(working.size() - 1);
            }

            Assignment homeSecond = new Assignment(pair.second, pair.first,
                    slot.date, slot.time, slot.venue);
            if (canPlace(homeSecond, working)) {
                working.add(homeSecond);
                if (backtrack(index + 1)) return true;
                working.remove(working.size() - 1);
            }
        }
        return false;
    }

    // Checks whether a match can be assigned to a particular slot
    // without breaking any scheduling rules.
    private boolean canPlace(Assignment candidate, List<Assignment> current) {
        for (Assignment existing : current) {
            boolean sameDate = existing.date.equals(candidate.date);
            if (sameDate && (existing.homeTeam.equals(candidate.homeTeam)
                    || existing.awayTeam.equals(candidate.homeTeam)
                    || existing.homeTeam.equals(candidate.awayTeam)
                    || existing.awayTeam.equals(candidate.awayTeam))) {
                // Hard rule: no team plays more than once per day.
                return false;
            }
            if (sameDate && existing.time.equals(candidate.time)
                    && existing.venue.equals(candidate.venue)) {
                // One match per venue at a given date/time.
                return false;
            }
        }
        return isVenueAvailable(candidate);
    }

    // Checks whether the selected venue is available on the
    // given date and time.
    private boolean isVenueAvailable(Assignment a) {
        InputConfig.VenueInput venue = venueByName.get(a.venue);
        return venue != null
                && venue.availableDates().contains(a.date.toString())
                && venue.availableTimeSlots().contains(a.time.toString())
                && input.availableDates().contains(a.date.toString())
                && input.timeSlots().contains(a.time.toString());
    }

    // Improves the generated schedule by trying different
    // assignments and selecting better results.
    private List<Assignment> optimize(List<Assignment> starting) {
        List<Assignment> best = new ArrayList<>(starting);
        Score bestScore = score(best);

        for (int iteration = 0; iteration < MAX_LOCAL_SEARCH_ITERATIONS; iteration++) {
            List<Assignment> iterationBest = best;
            Score iterationBestScore = bestScore;

            for (int i = 0; i < best.size(); i++) {
                Assignment original = best.get(i);

                // Try reversing home and away.
                List<Assignment> flipped = new ArrayList<>(best);
                flipped.set(i, original.flipped());
                Score flippedScore = score(flipped);
                if (flippedScore.total + 1e-9 < iterationBestScore.total) {
                    iterationBest = flipped;
                    iterationBestScore = flippedScore;
                }

                // Try moving a fixture to every other available slot.
                for (Slot slot : slots) {
                    Assignment moved = new Assignment(original.homeTeam, original.awayTeam,
                            slot.date, slot.time, slot.venue);
                    List<Assignment> candidate = new ArrayList<>(best);
                    candidate.set(i, moved);
                    if (!isEntireScheduleValid(candidate)) continue;
                    Score candidateScore = score(candidate);
                    if (candidateScore.total + 1e-9 < iterationBestScore.total) {
                        iterationBest = candidate;
                        iterationBestScore = candidateScore;
                    }
                }
            }

            if (iterationBest == best) break;
            best = new ArrayList<>(iterationBest);
            bestScore = iterationBestScore;
        }
        return best;
    }

    private boolean isEntireScheduleValid(List<Assignment> schedule) {
        Set<String> teamDates = new HashSet<>();
        Set<String> venueSlots = new HashSet<>();
        Set<String> pairsSeen = new HashSet<>();

        for (Assignment a : schedule) {
            if (!isVenueAvailable(a)) return false;
            if (a.homeTeam.equals(a.awayTeam)) return false;

            String pairKey = pairKey(a.homeTeam, a.awayTeam);
            if (!pairsSeen.add(pairKey)) return false;

            if (!teamDates.add(a.homeTeam + "|" + a.date)
                    || !teamDates.add(a.awayTeam + "|" + a.date)) return false;

            if (!venueSlots.add(a.venue + "|" + a.date + "|" + a.time)) return false;
        }
        return pairsSeen.size() == pairs.size();
    }

   // Calculates the overall score of the schedule based on
   // home-away balance, travel distance, and rest days.
    private Score score(List<Assignment> schedule) {
        double homeAwayPenalty = calculateHomeAwayPenalty(schedule);
        double travel = calculateTravelDistance(schedule);
        double restPenalty = calculateRestFairnessPenalty(schedule);

        InputConfig.OptimizationWeights w = input.optimizationWeights();
        double total = homeAwayPenalty * w.homeAway()
                + travel * w.travel()
                + restPenalty * w.restFairness();
        return new Score(total, homeAwayPenalty, travel, restPenalty);
    }

    // Checks the home and away match distribution for each team
// and calculates a penalty for an unbalanced schedule.
    private double calculateHomeAwayPenalty(List<Assignment> schedule) {
        Map<String, List<Boolean>> roles = new HashMap<>();
        for (String team : teamByName.keySet()) roles.put(team, new ArrayList<>());

        for (Assignment a : schedule) {
            roles.get(a.homeTeam).add(true);
            roles.get(a.awayTeam).add(false);
        }

        double penalty = 0;
        for (List<Boolean> teamRoles : roles.values()) {
            long home = teamRoles.stream().filter(Boolean::booleanValue).count();
            long away = teamRoles.size() - home;
            penalty += Math.abs(home - away) * 2.0;
            for (int i = 1; i < teamRoles.size(); i++) {
                if (teamRoles.get(i).equals(teamRoles.get(i - 1))) penalty += 1.0;
            }
        }
        return penalty;
    }

    // Calculates the total travel distance for all teams
// based on their scheduled matches.
    private double calculateTravelDistance(List<Assignment> schedule) {
        double total = 0;
        for (String team : teamByName.keySet()) {
            List<Assignment> teamMatches = schedule.stream()
                    .filter(a -> a.homeTeam.equals(team) || a.awayTeam.equals(team))
                    .sorted(Comparator.comparing((Assignment a) -> a.date)
                            .thenComparing(a -> a.time))
                    .toList();

            String previousVenue = teamByName.get(team).homeVenue();
            for (Assignment match : teamMatches) {
                total += distance(previousVenue, match.venue);
                previousVenue = match.venue;
            }
            total += distance(previousVenue, teamByName.get(team).homeVenue());
        }
        return total;
    }

    // Checks the gaps between matches and calculates a penalty
// when the rest periods are not fairly distributed.
    private double calculateRestFairnessPenalty(List<Assignment> schedule) {
        List<Double> allRestGaps = new ArrayList<>();
        for (String team : teamByName.keySet()) {
            List<LocalDate> dates = schedule.stream()
                    .filter(a -> a.homeTeam.equals(team) || a.awayTeam.equals(team))
                    .map(a -> a.date).distinct().sorted().toList();
            for (int i = 1; i < dates.size(); i++) {
                allRestGaps.add((double) ChronoUnit.DAYS.between(dates.get(i - 1), dates.get(i)) - 1.0);
            }
        }
        if (allRestGaps.isEmpty()) return 0;
        double mean = allRestGaps.stream().mapToDouble(Double::doubleValue).average().orElse(0);
        return allRestGaps.stream().mapToDouble(v -> (v - mean) * (v - mean)).sum();
    }

    // Performs final checks to make sure every team plays each
// opponent exactly once and all scheduling rules are followed.
    private Map<String, Boolean> validateHardConstraints(List<Assignment> schedule) {
        Map<String, Boolean> result = new LinkedHashMap<>();
        Set<String> teamDates = new HashSet<>();
        Set<String> teamSlots = new HashSet<>();
        Set<String> venueSlots = new HashSet<>();
        Set<String> pairsSeen = new HashSet<>();

        boolean noSelf = true;
        boolean onePerTeamPerDay = true;
        boolean noTeamOverlap = true;
        boolean noVenueConflict = true;
        boolean availability = true;

        for (Assignment a : schedule) {
            if (a.homeTeam.equals(a.awayTeam)) noSelf = false;
            if (!teamDates.add(a.homeTeam + "|" + a.date)
                    || !teamDates.add(a.awayTeam + "|" + a.date)) onePerTeamPerDay = false;
            if (!teamSlots.add(a.homeTeam + "|" + a.date + "|" + a.time)
                    || !teamSlots.add(a.awayTeam + "|" + a.date + "|" + a.time)) noTeamOverlap = false;
            if (!venueSlots.add(a.venue + "|" + a.date + "|" + a.time)) noVenueConflict = false;
            if (!isVenueAvailable(a)) availability = false;
            if (!pairsSeen.add(pairKey(a.homeTeam, a.awayTeam))) noSelf = false;
        }

        int expected = input.teams().size() * (input.teams().size() - 1) / 2;
        result.put("noSelfMatches", noSelf);
        result.put("everyPairPlaysExactlyOnce", pairsSeen.size() == expected && schedule.size() == expected);
        result.put("oneMatchPerTeamPerDay", onePerTeamPerDay);
        result.put("noOverlappingMatchesForSameTeam", noTeamOverlap);
        result.put("onlyAvailableVenuesDatesAndSlots", availability);
        result.put("noVenueTimeSlotConflicts", noVenueConflict);
        return result;
    }

    // Prepares an INFEASIBLE result when no complete valid
// schedule can be found with the available dates and slots.
    private ScheduleResult infeasibleResult() {
        int required = input.teams().size() * (input.teams().size() - 1) / 2;
        Map<String, Boolean> checks = new LinkedHashMap<>();
        checks.put("completeScheduleFound", false);
        return new ScheduleResult(
                "INFEASIBLE", input.leagueName(), input.teams().size(),
                required, 0, required,
                "No complete valid schedule was found. Check available dates, venue availability, time slots and input constraints. Search nodes visited: " + visitedNodes,
                checks, List.of(),
                new ScheduleResult.OptimizationReport(0, 0, 0, 0,
                        "Backtracking", "Optimization is not run when no complete hard-constraint-valid schedule exists.")
        );
    }

    // Gets the distance between two venues from the distance map.
    private double distance(String from, String to) {
        Double value = distanceMap.get(distanceKey(from, to));
        if (value == null) {
            throw new IllegalArgumentException("Missing venue distance: " + from + " -> " + to);
        }
        return value;
    }

    // Creates a unique key using two venue names to store
// and retrieve the distance between them.
    private static String distanceKey(String from, String to) {
        return from + "||" + to;
    }

    // Creates the same key for a team pair regardless of
   // which team is listed first.
    private static String pairKey(String a, String b) {
        return a.compareTo(b) < 0 ? a + "||" + b : b + "||" + a;
    }

    // Converts the date string into LocalDate format
   // and throws an error if the date is invalid.
    private static LocalDate parseDate(String value) {
        try { return LocalDate.parse(value); }
        catch (Exception ex) { throw new IllegalArgumentException("Invalid date '" + value + "'. Use yyyy-MM-dd."); }
    }

    // Converts the time string into LocalTime format
    // and throws an error if the time is invalid.
    private static LocalTime parseTime(String value) {
        try { return LocalTime.parse(value); }
        catch (Exception ex) { throw new IllegalArgumentException("Invalid time '" + value + "'. Use HH:mm."); }
    }
  
    // Checks that the required text value is not null or empty.
    private static void requireText(String value, String field) {
        if (value == null || value.isBlank())
            throw new IllegalArgumentException(field + " must not be blank.");
    }

    // Rounds the given number to the required decimal places.
    private static double round(double value, int places) {
        double factor = Math.pow(10, places);
        return Math.round(value * factor) / factor;
    }

    private record MatchPair(String first, String second) {}
    private record Slot(LocalDate date, LocalTime time, String venue) {}
    private record Score(double total, double homeAway, double travel, double rest) {}

    private static final class Assignment {
        private final String homeTeam;
        private final String awayTeam;
        private final LocalDate date;
        private final LocalTime time;
        private final String venue;

        private Assignment(String homeTeam, String awayTeam, LocalDate date,
                           LocalTime time, String venue) {
            this.homeTeam = homeTeam;
            this.awayTeam = awayTeam;
            this.date = date;
            this.time = time;
            this.venue = venue;
        }
    // Creates a new match by swapping the home team and away team
    // while keeping the same date, time, and venue.
        private Assignment flipped() {
            return new Assignment(awayTeam, homeTeam, date, time, venue);
        }
    }
}
