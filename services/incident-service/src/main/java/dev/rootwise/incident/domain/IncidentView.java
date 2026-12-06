package dev.rootwise.incident.domain;

import java.util.List;

/** Read model of an incident with everything the UI and the postmortem need. */
public record IncidentView(
        Incident incident,
        List<AlertRecord> alerts,
        List<AgentStep> steps,
        Analysis analysis,
        List<RemediationProposal> proposals,
        String postmortem) {}
