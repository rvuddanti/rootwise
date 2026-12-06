package dev.rootwise.incident.config;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("rootwise")
public record RootwiseProperties(
        List<String> services,
        Map<String, List<String>> flags,
        String adminToken,
        String alertWebhookToken,
        Duration correlationWindow,
        String serviceUrlTemplate,
        String consumerName,
        Users users,
        String uiBaseUrl,
        Reports reports) {

    public record Users(String viewerPassword, String responderPassword, String aiServicePassword) {}

    public record Reports(Duration cacheTtl, String digestCron) {}
}
