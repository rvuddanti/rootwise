package dev.rootwise.incident.application;

import dev.rootwise.incident.application.port.IncidentRepository;
import dev.rootwise.incident.domain.Incident;
import dev.rootwise.incident.domain.IncidentView;
import dev.rootwise.incident.domain.NotFoundException;
import java.util.List;
import java.util.UUID;

public class IncidentQueryService {

    private final IncidentRepository incidents;

    public IncidentQueryService(IncidentRepository incidents) {
        this.incidents = incidents;
    }

    public List<Incident> recent() {
        return incidents.findRecent(50);
    }

    public IncidentView view(UUID id) {
        Incident incident = incidents.findById(id).orElseThrow(() -> new NotFoundException("incident " + id));
        return new IncidentView(
                incident,
                incidents.alerts(id),
                incidents.steps(id),
                incidents.analysis(id).orElse(null),
                incidents.proposals(id),
                incidents.postmortem(id).orElse(null));
    }
}
