package dev.rootwise.incident.domain;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The safety boundary between AI suggestions and real changes. Whatever the model
 * proposes, only allow-listed actions on known services with verifiable parameters
 * can ever reach a human for approval.
 */
public record RemediationPolicy(Set<String> services, Map<String, Set<String>> flags) {

    /** @return empty if the proposal is acceptable, otherwise the reason it is not. */
    public Optional<String> violation(ProposedRemediation p, List<Deployment> historyOfTarget, String currentVersion) {
        if (p.action() == null) {
            return Optional.of("unknown action");
        }
        if (p.targetService() == null || !services.contains(p.targetService())) {
            return Optional.of("service '" + p.targetService() + "' is not managed by Rootwise");
        }
        return switch (p.action()) {
            case RESTART -> Optional.empty();
            case SET_FLAG -> flags.getOrDefault(p.targetService(), Set.of()).contains(p.parameter())
                    ? Optional.empty()
                    : Optional.of("flag '" + p.parameter() + "' is not allow-listed for " + p.targetService());
            case ROLLBACK -> rollbackViolation(p, historyOfTarget, currentVersion);
        };
    }

    private Optional<String> rollbackViolation(ProposedRemediation p, List<Deployment> history, String currentVersion) {
        if (p.parameter() == null || p.parameter().isBlank()) {
            return Optional.of("rollback needs a target version");
        }
        if (p.parameter().equals(currentVersion)) {
            return Optional.of(p.targetService() + " is already running " + currentVersion);
        }
        boolean previouslyDeployed = history.stream().anyMatch(d -> d.version().equals(p.parameter()));
        return previouslyDeployed
                ? Optional.empty()
                : Optional.of("version " + p.parameter() + " was never deployed for " + p.targetService());
    }
}
