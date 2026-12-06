package dev.rootwise.incident.application;

import dev.rootwise.incident.application.port.DeploymentRepository;
import dev.rootwise.incident.application.port.RemediationExecutor;
import dev.rootwise.incident.domain.Deployment;
import dev.rootwise.incident.domain.RemediationPolicy;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

/** Records deployments, acting as the demo's stand-in for a CD pipeline. */
public class DeploymentService {

    private final DeploymentRepository deployments;
    private final RemediationExecutor executor;
    private final RemediationPolicy policy;
    private final Clock clock;

    public DeploymentService(DeploymentRepository deployments, RemediationExecutor executor, RemediationPolicy policy, Clock clock) {
        this.deployments = deployments;
        this.executor = executor;
        this.policy = policy;
        this.clock = clock;
    }

    public Deployment deploy(String service, String version, String actor) {
        if (!policy.services().contains(service)) {
            throw new IllegalArgumentException("unknown service " + service);
        }
        if (version == null || !version.matches("[0-9]+\\.[0-9]+\\.[0-9]+")) {
            throw new IllegalArgumentException("version must look like 1.2.3");
        }
        String previous = deployments.currentVersion(service).orElse(null);
        executor.deploy(service, version);
        Deployment d = new Deployment(null, service, version, previous, actor, clock.instant());
        deployments.insert(d);
        return d;
    }

    public List<Deployment> since(Instant since) {
        return deployments.since(since);
    }
}
