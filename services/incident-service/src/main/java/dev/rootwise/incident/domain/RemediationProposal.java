package dev.rootwise.incident.domain;

import java.time.Instant;
import java.util.UUID;

public record RemediationProposal(
        UUID id,
        UUID incidentId,
        RemediationAction action,
        String targetService,
        String parameter,
        String rationale,
        Status status,
        String statusReason,
        String decidedBy,
        Instant decidedAt,
        Instant createdAt) {

    public enum Status { PENDING, APPROVED, REJECTED, INVALID, EXECUTED, FAILED }

    public static RemediationProposal pending(UUID incidentId, ProposedRemediation p, Instant now) {
        return new RemediationProposal(UUID.randomUUID(), incidentId, p.action(), p.targetService(), p.parameter(),
                p.rationale(), Status.PENDING, null, null, null, now);
    }

    public static RemediationProposal invalid(UUID incidentId, ProposedRemediation p, String reason, Instant now) {
        return new RemediationProposal(UUID.randomUUID(), incidentId, p.action(), p.targetService(), p.parameter(),
                p.rationale(), Status.INVALID, reason, "policy", now, now);
    }

    public RemediationProposal approve(String actor, Instant now) {
        require(Status.PENDING);
        return with(Status.APPROVED, null, actor, now);
    }

    public RemediationProposal reject(String actor, String reason, Instant now) {
        require(Status.PENDING);
        return with(Status.REJECTED, reason, actor, now);
    }

    public RemediationProposal executed() {
        require(Status.APPROVED);
        return with(Status.EXECUTED, null, decidedBy, decidedAt);
    }

    public RemediationProposal failed(String reason) {
        require(Status.APPROVED);
        return with(Status.FAILED, reason, decidedBy, decidedAt);
    }

    public String describe() {
        return switch (action) {
            case ROLLBACK -> "Roll back " + targetService + " to " + parameter;
            case RESTART -> "Restart " + targetService;
            case SET_FLAG -> "Enable flag " + parameter + " on " + targetService;
        };
    }

    private void require(Status expected) {
        if (status != expected) {
            throw new DomainException("Proposal " + id + " is " + status + ", expected " + expected);
        }
    }

    private RemediationProposal with(Status s, String reason, String actor, Instant at) {
        return new RemediationProposal(id, incidentId, action, targetService, parameter, rationale, s, reason, actor, at, createdAt);
    }
}
