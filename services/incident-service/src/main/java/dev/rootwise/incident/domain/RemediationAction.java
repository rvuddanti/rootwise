package dev.rootwise.incident.domain;

/** The only write actions Rootwise can ever perform. Anything else is rejected. */
public enum RemediationAction {
    ROLLBACK,
    RESTART,
    SET_FLAG
}
