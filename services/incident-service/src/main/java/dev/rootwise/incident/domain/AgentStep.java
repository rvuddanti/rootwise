package dev.rootwise.incident.domain;

import java.time.Instant;

/** One step of the AI analysis, as reported by ai-service. */
public record AgentStep(String step, String status, String summary, Long durationMs, Instant recordedAt) {}
