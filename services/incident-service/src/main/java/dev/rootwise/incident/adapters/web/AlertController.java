package dev.rootwise.incident.adapters.web;

import dev.rootwise.incident.application.AlertIngestionService;
import dev.rootwise.incident.application.IncomingAlert;
import dev.rootwise.incident.config.RootwiseProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Alertmanager webhook receiver (payload version 4). */
@RestController
public class AlertController {

    public record AlertmanagerWebhook(String status, List<AmAlert> alerts) {}

    public record AmAlert(String status, Map<String, String> labels, Map<String, String> annotations,
                          Instant startsAt, Instant endsAt, String fingerprint) {}

    private final AlertIngestionService ingestion;
    private final RootwiseProperties props;

    public AlertController(AlertIngestionService ingestion, RootwiseProperties props) {
        this.ingestion = ingestion;
        this.props = props;
    }

    @PostMapping("/api/alerts/alertmanager")
    public ResponseEntity<Map<String, Object>> receive(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody AlertmanagerWebhook webhook) {
        if (!tokenMatches(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        List<IncomingAlert> alerts = webhook.alerts() == null ? List.of() : webhook.alerts().stream().map(this::toIncoming).toList();
        ingestion.ingest(alerts);
        return ResponseEntity.accepted().body(Map.of("received", alerts.size()));
    }

    private IncomingAlert toIncoming(AmAlert a) {
        Map<String, String> labels = a.labels() == null ? Map.of() : a.labels();
        Map<String, String> annotations = a.annotations() == null ? Map.of() : a.annotations();
        String service = labels.getOrDefault("application", labels.getOrDefault("service", "unknown"));
        boolean firing = "firing".equalsIgnoreCase(a.status());
        return new IncomingAlert(
                a.fingerprint(),
                labels.getOrDefault("alertname", "unknown"),
                service,
                labels.get("severity"),
                annotations.get("summary"),
                firing,
                a.startsAt(),
                firing ? null : a.endsAt());
    }

    private boolean tokenMatches(String authorization) {
        String expected = "Bearer " + props.alertWebhookToken();
        byte[] actual = authorization == null ? new byte[0] : authorization.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), actual);
    }
}
