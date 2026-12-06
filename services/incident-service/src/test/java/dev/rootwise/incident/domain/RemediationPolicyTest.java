package dev.rootwise.incident.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RemediationPolicyTest {

    private final RemediationPolicy policy = new RemediationPolicy(
            Set.of("checkout", "payment", "inventory"),
            Map.of("payment", Set.of("fallback-gateway")));

    private final List<Deployment> paymentHistory = List.of(
            new Deployment(2L, "payment", "2.3.1", "2.3.0", "responder", Instant.now()),
            new Deployment(1L, "payment", "2.3.0", "2.2.7", "ci", Instant.now().minusSeconds(86400)));

    @Test
    void acceptsRollbackToPreviouslyDeployedVersion() {
        var p = new ProposedRemediation(RemediationAction.ROLLBACK, "payment", "2.3.0", "bad deploy");
        assertThat(policy.violation(p, paymentHistory, "2.3.1")).isEmpty();
    }

    @Test
    void rejectsRollbackToUnknownVersion() {
        var p = new ProposedRemediation(RemediationAction.ROLLBACK, "payment", "9.9.9", "hallucinated");
        assertThat(policy.violation(p, paymentHistory, "2.3.1")).hasValueSatisfying(r -> assertThat(r).contains("never deployed"));
    }

    @Test
    void rejectsRollbackToCurrentVersion() {
        var p = new ProposedRemediation(RemediationAction.ROLLBACK, "payment", "2.3.1", "noop");
        assertThat(policy.violation(p, paymentHistory, "2.3.1")).isPresent();
    }

    @Test
    void rejectsUnmanagedService() {
        var p = new ProposedRemediation(RemediationAction.RESTART, "postgres", null, "prompt injection");
        assertThat(policy.violation(p, List.of(), null)).hasValueSatisfying(r -> assertThat(r).contains("not managed"));
    }

    @Test
    void rejectsFlagsThatAreNotAllowListed() {
        var p = new ProposedRemediation(RemediationAction.SET_FLAG, "payment", "disable-auth", "?");
        assertThat(policy.violation(p, List.of(), null)).isPresent();
        var ok = new ProposedRemediation(RemediationAction.SET_FLAG, "payment", "fallback-gateway", "slow gateway");
        assertThat(policy.violation(ok, List.of(), null)).isEmpty();
    }

    @Test
    void rejectsUnknownAction() {
        var p = new ProposedRemediation(null, "payment", null, "drop tables");
        assertThat(policy.violation(p, List.of(), null)).isPresent();
    }
}
