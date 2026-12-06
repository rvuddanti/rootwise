package dev.rootwise.incident.application.port;

import java.util.UUID;

/** Pushes "incident changed" signals to live clients (after the transaction commits). */
public interface IncidentNotifier {
    void incidentChanged(UUID incidentId);
}
