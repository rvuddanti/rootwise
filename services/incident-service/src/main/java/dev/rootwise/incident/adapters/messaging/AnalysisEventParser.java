package dev.rootwise.incident.adapters.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rootwise.incident.application.AnalysisEventHandler;
import dev.rootwise.incident.domain.AgentStep;
import dev.rootwise.incident.domain.Analysis;
import dev.rootwise.incident.domain.ProposedRemediation;
import dev.rootwise.incident.domain.RemediationAction;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Translates wire events (contracts/events) into application calls. */
@Component
public class AnalysisEventParser {

    private static final Logger log = LoggerFactory.getLogger(AnalysisEventParser.class);

    private final ObjectMapper json;
    private final AnalysisEventHandler handler;

    public AnalysisEventParser(ObjectMapper json, AnalysisEventHandler handler) {
        this.json = json;
        this.handler = handler;
    }

    public void dispatch(String raw) throws JsonProcessingException {
        JsonNode root = json.readTree(raw);
        String type = root.path("type").asText();
        UUID eventId = UUID.fromString(root.path("eventId").asText());
        UUID incidentId = UUID.fromString(root.path("incidentId").asText());
        Instant occurredAt = Instant.parse(root.path("occurredAt").asText());
        JsonNode p = root.path("payload");

        switch (type) {
            case "AgentStepRecorded" -> handler.onStep(eventId, incidentId, new AgentStep(
                    p.path("step").asText(),
                    p.path("status").asText(),
                    p.path("summary").asText(),
                    p.hasNonNull("durationMs") ? p.get("durationMs").asLong() : null,
                    occurredAt));
            case "AnalysisFailed" -> handler.onStep(eventId, incidentId, new AgentStep(
                    "analysis", "failed", p.path("reason").asText(), null, occurredAt));
            case "HypothesesProposed" -> handler.onHypotheses(eventId, incidentId, analysis(p));
            case "RemediationProposed" -> handler.onProposal(eventId, incidentId, new ProposedRemediation(
                    action(p.path("action").asText()),
                    p.path("targetService").asText(null),
                    p.hasNonNull("parameter") ? p.get("parameter").asText() : null,
                    p.path("rationale").asText("")));
            case "PostmortemDrafted" -> handler.onPostmortem(eventId, incidentId, p.path("markdown").asText());
            default -> log.warn("ignoring unknown event type {}", type);
        }
    }

    Analysis analysis(JsonNode p) {
        List<Analysis.Evidence> evidence = new ArrayList<>();
        for (JsonNode e : p.path("evidence")) {
            evidence.add(new Analysis.Evidence(e.path("id").asText(), e.path("kind").asText(),
                    e.hasNonNull("service") ? e.get("service").asText() : null, e.path("text").asText()));
        }
        List<Analysis.Hypothesis> hypotheses = new ArrayList<>();
        for (JsonNode h : p.path("hypotheses")) {
            List<String> cites = new ArrayList<>();
            h.path("evidence").forEach(c -> cites.add(c.asText()));
            hypotheses.add(new Analysis.Hypothesis(h.path("title").asText(), h.path("service").asText(),
                    h.path("category").asText(), h.path("confidence").asDouble(), cites, h.path("reasoning").asText()));
        }
        JsonNode usage = p.path("usage");
        return new Analysis(
                p.path("mode").asText(),
                p.hasNonNull("model") ? p.get("model").asText() : null,
                evidence,
                hypotheses,
                usage.path("promptTokens").asInt(),
                usage.path("completionTokens").asInt(),
                p.path("durationMs").asLong());
    }

    private static RemediationAction action(String value) {
        try {
            return RemediationAction.valueOf(value);
        } catch (IllegalArgumentException e) {
            return null; // the policy rejects it with a clear reason
        }
    }
}
