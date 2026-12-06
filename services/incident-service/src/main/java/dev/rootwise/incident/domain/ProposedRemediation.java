package dev.rootwise.incident.domain;

/** A remediation as suggested by ai-service, before policy validation. */
public record ProposedRemediation(RemediationAction action, String targetService, String parameter, String rationale) {}
