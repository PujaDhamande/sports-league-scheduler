package com.example.scheduler.model;

public record Fixture(
        int matchNumber,
        String homeTeam,
        String awayTeam,
        String date,
        String time,
        String venue
) {}
