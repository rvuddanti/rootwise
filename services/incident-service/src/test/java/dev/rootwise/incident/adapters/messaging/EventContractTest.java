package dev.rootwise.incident.adapters.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import dev.rootwise.incident.application.AnalysisEventHandler;
import dev.rootwise.incident.application.EventEnvelope;
import dev.rootwise.incident.application.IncidentEvents;
import dev.rootwise.incident.application.Notifications;
import dev.rootwise.incident.domain.AgentStep;
import dev.rootwise.incident.domain.AlertRecord;
import dev.rootwise.incident.domain.Analysis;
import dev.rootwise.incident.domain.Incident;
import dev.rootwise.incident.domain.IncidentStatus;
import dev.rootwise.incident.domain.IncidentView;
import dev.rootwise.incident.domain.ProposedRemediation;
import dev.rootwise.incident.domain.RemediationAction;
import dev.rootwise.incident.domain.RemediationProposal;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Pins both directions of the Java/Python boundary to contracts/events:
 * events we publish must validate, and the samples ai-service publishes (validated
 * by ai-service's own tests against the same schemas) must parse here.
 */
class EventContractTest {

    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final JsonSchemaFactory schemas = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
    private final Instant now = Instant.parse("2026-01-01T10:00:00Z");

    @Test
    void incidentOpenedMatchesContract() throws Exception {
        Incident incident = Incident.open(UUID.randomUUID(), "p99 latency above 1s on payment", "payment", "critical", now);
        AlertRecord alert = new AlertRecord("abc", "HighLatencyP99", "payment", "critical", "p99 latency above 1s on payment",
                AlertRecord.Status.FIRING, now, null);
        assertValid("events/incident-opened.schema.json", IncidentEvents.opened(incident, List.of(alert), now));
    }

    @Test
    void incidentResolvedMatchesContract() throws Exception {
        Incident incident = Incident.open(UUID.randomUUID(), "t", "payment", "critical", now)
                .transitionTo(IncidentStatus.RESOLVED, now.plusSeconds(300));
        AlertRecord alert = new AlertRecord("abc", "HighLatencyP99", "payment", "critical", null,
                AlertRecord.Status.RESOLVED, now, now.plusSeconds(290));
        Analysis analysis = new Analysis("llm", "qwen2.5:3b",
                List.of(new Analysis.Evidence("E1", "deploy", "payment", "deploy 2.3.1")),
                List.of(new Analysis.Hypothesis("Bad deploy", "payment", "bad_deploy", 0.9, List.of("E1"), "r")),
                100, 50, 1000);
        RemediationProposal proposal = RemediationProposal.pending(incident.id(),
                new ProposedRemediation(RemediationAction.ROLLBACK, "payment", "2.3.0", "r"), now).approve("responder", now).executed();
        IncidentView view = new IncidentView(incident, List.of(alert),
                List.of(new AgentStep("collect_metrics", "completed", "ok", 120L, now)), analysis, List.of(proposal), null);
        assertValid("events/incident-resolved.schema.json", IncidentEvents.resolved(view, now));
    }

    @Test
    void parsesHypothesesSampleFromAiService() throws Exception {
        String raw = resource("samples/hypotheses-proposed.json");
        assertThat(validate("events/hypotheses-proposed.schema.json", json.readTree(raw))).isEmpty();

        AnalysisEventHandler handler = mock(AnalysisEventHandler.class);
        new AnalysisEventParser(json, handler).dispatch(raw);

        ArgumentCaptor<Analysis> captured = ArgumentCaptor.forClass(Analysis.class);
        verify(handler).onHypotheses(any(), eq(UUID.fromString("2b0d0c0e-6c1a-4f3e-9d43-5a0f3c1e9b10")), captured.capture());
        Analysis a = captured.getValue();
        assertThat(a.mode()).isEqualTo("llm");
        assertThat(a.hypotheses()).hasSize(2);
        assertThat(a.hypotheses().get(0).evidence()).containsExactly("E1", "E3");
        assertThat(a.promptTokens()).isEqualTo(812);
    }

    @Test
    void parsesRemediationSampleFromAiService() throws Exception {
        String raw = resource("samples/remediation-proposed.json");
        assertThat(validate("events/remediation-proposed.schema.json", json.readTree(raw))).isEmpty();

        AnalysisEventHandler handler = mock(AnalysisEventHandler.class);
        new AnalysisEventParser(json, handler).dispatch(raw);
        verify(handler).onProposal(any(), any(), eq(new ProposedRemediation(RemediationAction.ROLLBACK, "payment", "2.3.0",
                "Latency started right after payment 2.3.1 was deployed.")));
    }

    @Test
    void everyNotificationMatchesContractAndRoutesByKindSeverityService() throws Exception {
        String ui = "http://localhost:8080";
        Incident incident = Incident.open(UUID.randomUUID(), "p99 latency above 1s on payment", "payment", "critical", now);
        RemediationProposal pending = RemediationProposal.pending(incident.id(),
                new ProposedRemediation(RemediationAction.ROLLBACK, "payment", "2.3.0", "Latency began after 2.3.1"), now);
        RemediationProposal done = pending.approve("responder", now).executed();
        Incident resolved = incident.transitionTo(IncidentStatus.RESOLVED, now.plusSeconds(600));

        var cases = List.of(
                Notifications.opened(incident, ui, now),
                Notifications.approvalRequired(incident, pending, ui, now),
                Notifications.executed(incident, done, ui, now),
                Notifications.failed(incident, pending.approve("responder", now).failed("HTTP 503"), "HTTP 503", ui, now),
                Notifications.resolved(resolved, ui, now),
                Notifications.digest("Rootwise daily digest", "3 incidents", java.util.Map.of("incidents", 3L), ui, now));
        for (Notifications.Notification n : cases) {
            assertValid("events/notification-requested.schema.json", n.event());
        }
        assertThat(cases.stream().map(Notifications.Notification::destination)).containsExactly(
                "amqp:opened.critical.payment", "amqp:approval_required.critical.payment", "amqp:executed.info.payment",
                "amqp:failed.critical.payment", "amqp:resolved.info.payment", "amqp:digest.info.all");
        assertThat(cases.get(1).event().payload().get("url")).isEqualTo(ui + "/#/incidents/" + incident.id());
    }

    @Test
    void notificationSampleUsedByNotificationServiceIsValid() throws Exception {
        assertThat(validate("events/notification-requested.schema.json",
                json.readTree(resource("samples/notification-requested.json")))).isEmpty();
    }

    private void assertValid(String schema, EventEnvelope event) throws Exception {
        JsonNode node = json.readTree(json.writeValueAsString(event));
        assertThat(validate(schema, node)).as(node.toPrettyString()).isEmpty();
    }

    private Set<ValidationMessage> validate(String schemaPath, JsonNode node) throws Exception {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(schemaPath)) {
            JsonSchema schema = schemas.getSchema(in);
            return schema.validate(node);
        }
    }

    private String resource(String path) throws Exception {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(path)) {
            return new String(in.readAllBytes());
        }
    }
}
