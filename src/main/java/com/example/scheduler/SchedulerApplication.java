package com.example.scheduler;

import com.example.scheduler.engine.ScheduleEngine;
import com.example.scheduler.model.InputConfig;
import com.example.scheduler.model.ScheduleResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.nio.file.Files;
import java.nio.file.Path;

// Reads the input JSON, generates the match schedule,
// and writes the final result into an output JSON file.
public class SchedulerApplication {

    public static void main(String[] args) throws Exception {
        Path inputPath = Path.of(args.length > 0 ? args[0] : "input.json");
        Path outputPath = Path.of(args.length > 1 ? args[1] : "output.json");

        ObjectMapper mapper = new ObjectMapper()
                .enable(SerializationFeature.INDENT_OUTPUT);

        InputConfig input = mapper.readValue(
                Files.readString(inputPath), InputConfig.class);

        ScheduleResult result = new ScheduleEngine().generate(input);
        String json = mapper.writeValueAsString(result);
        Files.writeString(outputPath, json);

        System.out.println("Scheduling completed: " + result.status());
        System.out.println("Required matches: " + result.totalRequiredMatches());
        System.out.println("Scheduled matches: " + result.scheduledMatches());
        System.out.println("Output written to: " + outputPath.toAbsolutePath());
    }
}
