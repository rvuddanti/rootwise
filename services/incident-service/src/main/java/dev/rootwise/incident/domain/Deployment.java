package dev.rootwise.incident.domain;

import java.time.Instant;

public record Deployment(Long id, String service, String version, String previousVersion, String deployedBy, Instant deployedAt) {}
