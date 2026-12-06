package dev.rootwise.incident.application.port;

import java.util.UUID;

public interface AuditLog {
    void record(String actor, String action, UUID incidentId, String detail);
}
