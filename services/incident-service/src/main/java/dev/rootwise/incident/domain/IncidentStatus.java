package dev.rootwise.incident.domain;

/**
 * Incident lifecycle.
 *
 * <pre>
 * OPEN -> ANALYZING -> PROPOSED -> MITIGATING -> MITIGATED
 *                        ^  |          |
 *                        |  v          v (execution failed)
 *                      ANALYZING     PROPOSED
 * any non-resolved state -> RESOLVED (all alerts resolved)
 * </pre>
 */
public enum IncidentStatus {
    OPEN, ANALYZING, PROPOSED, MITIGATING, MITIGATED, RESOLVED;

    public boolean canTransitionTo(IncidentStatus next) {
        if (next == RESOLVED) {
            return this != RESOLVED;
        }
        return switch (this) {
            case OPEN -> next == ANALYZING || next == PROPOSED;
            case ANALYZING -> next == PROPOSED;
            case PROPOSED -> next == MITIGATING || next == ANALYZING;
            case MITIGATING -> next == MITIGATED || next == PROPOSED;
            case MITIGATED, RESOLVED -> false;
        };
    }
}
