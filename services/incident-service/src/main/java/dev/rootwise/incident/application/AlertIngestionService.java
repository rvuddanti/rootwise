package dev.rootwise.incident.application;

import dev.rootwise.incident.application.port.EventOutbox;
import dev.rootwise.incident.application.port.IncidentNotifier;
import dev.rootwise.incident.application.port.IncidentRepository;
import dev.rootwise.incident.domain.AlertRecord;
import dev.rootwise.incident.domain.Incident;
import dev.rootwise.incident.domain.IncidentStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

/**
 * Turns alerts into incidents. Alerts that fire within the correlation window of an
 * active incident are attached to it instead of opening a new one, so one bad deploy
 * that breaks two services yields one incident.
 */
public class AlertIngestionService {

    private static final Logger log = LoggerFactory.getLogger(AlertIngestionService.class);

    private final IncidentRepository incidents;
    private final EventOutbox outbox;
    private final IncidentNotifier notifier;
    private final IncidentQueryService queries;
    private final Clock clock;
    private final Duration correlationWindow;
    private final String uiBaseUrl;

    public AlertIngestionService(IncidentRepository incidents, EventOutbox outbox, IncidentNotifier notifier,
                                 IncidentQueryService queries, Clock clock, Duration correlationWindow, String uiBaseUrl) {
        this.incidents = incidents;
        this.outbox = outbox;
        this.notifier = notifier;
        this.queries = queries;
        this.clock = clock;
        this.correlationWindow = correlationWindow;
        this.uiBaseUrl = uiBaseUrl;
    }

    @Transactional
    public void ingest(List<IncomingAlert> alerts) {
        // Alertmanager sends one webhook per alert group, often concurrently; without this
        // the "find active incident, else open one" check below races and splits one fault
        // into several incidents.
        incidents.lockAlertIngestion();
        for (IncomingAlert alert : alerts) {
            if (alert.firing()) {
                onFiring(alert);
            } else {
                onResolved(alert);
            }
        }
    }

    private void onFiring(IncomingAlert a) {
        if (incidents.findIncidentWithFiringAlert(a.fingerprint()).isPresent()) {
            return; // repeat notification for an alert we already track
        }
        Instant now = clock.instant();
        Optional<Incident> active = incidents.findLatestActiveOpenedSince(now.minus(correlationWindow));
        Incident incident;
        boolean created = active.isEmpty();
        if (created) {
            String title = a.summary() != null && !a.summary().isBlank() ? a.summary() : a.alertname() + " on " + a.service();
            incident = Incident.open(UUID.randomUUID(), title, a.service(), a.severity() == null ? "critical" : a.severity(), now);
            incidents.insert(incident);
        } else {
            incident = active.get();
        }
        incidents.addAlert(incident.id(), new AlertRecord(a.fingerprint(), a.alertname(), a.service(), a.severity(),
                a.summary(), AlertRecord.Status.FIRING, a.startsAt() != null ? a.startsAt() : now, null));
        if (created) {
            outbox.enqueue(Streams.INCIDENTS, IncidentEvents.opened(incident, incidents.alerts(incident.id()), now));
            enqueue(Notifications.opened(incident, uiBaseUrl, now));
            log.info("opened incident {} for {} on {}", incident.id(), a.alertname(), a.service());
        } else {
            log.info("correlated {} on {} with incident {}", a.alertname(), a.service(), incident.id());
        }
        notifier.incidentChanged(incident.id());
    }

    private void onResolved(IncomingAlert a) {
        Optional<UUID> incidentId = incidents.findIncidentWithFiringAlert(a.fingerprint());
        if (incidentId.isEmpty()) {
            return;
        }
        UUID id = incidentId.get();
        Instant now = clock.instant();
        incidents.resolveAlert(id, a.fingerprint(), a.endsAt() != null ? a.endsAt() : now);
        if (incidents.countFiringAlerts(id) == 0) {
            Incident incident = incidents.findById(id).orElseThrow();
            if (incident.status().canTransitionTo(IncidentStatus.RESOLVED)) {
                Incident resolved = incident.transitionTo(IncidentStatus.RESOLVED, now);
                incidents.update(resolved);
                outbox.enqueue(Streams.INCIDENTS, IncidentEvents.resolved(queries.view(id), now));
                enqueue(Notifications.resolved(resolved, uiBaseUrl, now));
                log.info("resolved incident {}", id);
            }
        }
        notifier.incidentChanged(id);
    }

    private void enqueue(Notifications.Notification n) {
        outbox.enqueue(n.destination(), n.event());
    }
}
