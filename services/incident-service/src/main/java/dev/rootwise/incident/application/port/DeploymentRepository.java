package dev.rootwise.incident.application.port;

import dev.rootwise.incident.domain.Deployment;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface DeploymentRepository {

    void insert(Deployment deployment);

    List<Deployment> since(Instant since);

    List<Deployment> history(String service);

    Optional<String> currentVersion(String service);
}
