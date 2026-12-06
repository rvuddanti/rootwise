package dev.rootwise.incident.adapters.web;

import dev.rootwise.incident.application.IncidentQueryService;
import dev.rootwise.incident.application.RemediationService;
import dev.rootwise.incident.domain.Incident;
import dev.rootwise.incident.domain.IncidentView;
import dev.rootwise.incident.domain.RemediationProposal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api")
public class IncidentController {

    public record RejectRequest(String reason) {}

    private final IncidentQueryService queries;
    private final RemediationService remediation;
    private final SseHub sse;

    public IncidentController(IncidentQueryService queries, RemediationService remediation, SseHub sse) {
        this.queries = queries;
        this.remediation = remediation;
        this.sse = sse;
    }

    @GetMapping("/incidents")
    public List<Incident> list() {
        return queries.recent();
    }

    @GetMapping("/incidents/{id}")
    public IncidentView get(@PathVariable UUID id) {
        return queries.view(id);
    }

    @PostMapping("/incidents/{id}/proposals/{proposalId}/approve")
    public RemediationProposal approve(@PathVariable UUID id, @PathVariable UUID proposalId, Authentication auth) {
        return remediation.approve(id, proposalId, auth.getName());
    }

    @PostMapping("/incidents/{id}/proposals/{proposalId}/reject")
    public RemediationProposal reject(@PathVariable UUID id, @PathVariable UUID proposalId,
                                      @RequestBody(required = false) RejectRequest body, Authentication auth) {
        return remediation.reject(id, proposalId, auth.getName(), body == null ? null : body.reason());
    }

    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamAll() {
        return sse.subscribe(null);
    }

    @GetMapping(path = "/incidents/{id}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamOne(@PathVariable UUID id) {
        return sse.subscribe(id);
    }
}
