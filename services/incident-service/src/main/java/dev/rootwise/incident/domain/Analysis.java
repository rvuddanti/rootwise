package dev.rootwise.incident.domain;

import java.util.List;

/** Evidence and ranked hypotheses produced by ai-service for one incident. */
public record Analysis(
        String mode,
        String model,
        List<Evidence> evidence,
        List<Hypothesis> hypotheses,
        int promptTokens,
        int completionTokens,
        long durationMs) {

    public record Evidence(String id, String kind, String service, String text) {}

    public record Hypothesis(
            String title,
            String service,
            String category,
            double confidence,
            List<String> evidence,
            String reasoning) {}
}
