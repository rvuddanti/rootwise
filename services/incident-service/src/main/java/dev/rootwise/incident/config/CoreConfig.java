package dev.rootwise.incident.config;

import dev.rootwise.incident.application.AlertIngestionService;
import dev.rootwise.incident.application.AnalysisEventHandler;
import dev.rootwise.incident.application.DeploymentService;
import dev.rootwise.incident.application.IncidentQueryService;
import dev.rootwise.incident.application.RemediationService;
import dev.rootwise.incident.application.ReportService;
import dev.rootwise.incident.application.port.ReportCache;
import dev.rootwise.incident.application.port.ReportRepository;
import dev.rootwise.incident.application.port.AuditLog;
import dev.rootwise.incident.application.port.DeploymentRepository;
import dev.rootwise.incident.application.port.EventOutbox;
import dev.rootwise.incident.application.port.IncidentNotifier;
import dev.rootwise.incident.application.port.IncidentRepository;
import dev.rootwise.incident.application.port.ProcessedEvents;
import dev.rootwise.incident.application.port.RemediationExecutor;
import dev.rootwise.incident.domain.RemediationPolicy;
import java.time.Clock;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionOperations;

/** Composition root: wires framework-free application services to their adapters. */
@Configuration
public class CoreConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    RemediationPolicy remediationPolicy(RootwiseProperties props) {
        Map<String, Set<String>> flags = props.flags() == null ? Map.of()
                : props.flags().entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> Set.copyOf(e.getValue())));
        return new RemediationPolicy(Set.copyOf(props.services()), flags);
    }

    @Bean
    IncidentQueryService incidentQueryService(IncidentRepository incidents) {
        return new IncidentQueryService(incidents);
    }

    @Bean
    AlertIngestionService alertIngestionService(IncidentRepository incidents, EventOutbox outbox, IncidentNotifier notifier,
                                                IncidentQueryService queries, Clock clock, RootwiseProperties props) {
        return new AlertIngestionService(incidents, outbox, notifier, queries, clock, props.correlationWindow(),
                props.uiBaseUrl());
    }

    @Bean
    AnalysisEventHandler analysisEventHandler(IncidentRepository incidents, DeploymentRepository deployments,
                                              ProcessedEvents processed, IncidentNotifier notifier, AuditLog audit,
                                              RemediationPolicy policy, Clock clock, EventOutbox outbox,
                                              RootwiseProperties props) {
        return new AnalysisEventHandler(incidents, deployments, processed, notifier, audit, policy, clock, outbox,
                props.uiBaseUrl());
    }

    @Bean
    ReportService reportService(ReportRepository repository, ReportCache cache, EventOutbox outbox, Clock clock,
                                RootwiseProperties props) {
        return new ReportService(repository, cache, outbox, clock, props.reports().cacheTtl(), props.uiBaseUrl());
    }

    @Bean
    DeploymentService deploymentService(DeploymentRepository deployments, RemediationExecutor executor,
                                        RemediationPolicy policy, Clock clock) {
        return new DeploymentService(deployments, executor, policy, clock);
    }

    @Bean
    RemediationService remediationService(IncidentRepository incidents, RemediationExecutor executor,
                                          DeploymentService deployments, AuditLog audit, IncidentNotifier notifier,
                                          TransactionOperations tx, Clock clock, EventOutbox outbox,
                                          RootwiseProperties props) {
        return new RemediationService(incidents, executor, deployments, audit, notifier, tx, clock, outbox,
                props.uiBaseUrl());
    }
}
