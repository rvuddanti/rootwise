package dev.rootwise.incident.adapters.web;

import dev.rootwise.incident.application.DeploymentService;
import dev.rootwise.incident.domain.Deployment;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/deployments")
public class DeploymentController {

    public record DeployRequest(String service, String version) {}

    private final DeploymentService deployments;

    public DeploymentController(DeploymentService deployments) {
        this.deployments = deployments;
    }

    @GetMapping
    public List<Deployment> since(@RequestParam(required = false) Instant since) {
        return deployments.since(since != null ? since : Instant.now().minus(Duration.ofHours(24)));
    }

    @PostMapping
    public Deployment deploy(@RequestBody DeployRequest req, Authentication auth) {
        return deployments.deploy(req.service(), req.version(), auth.getName());
    }
}
