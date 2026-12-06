package dev.rootwise.incident.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RemediationProposalTest {

    private final Instant now = Instant.parse("2026-01-01T10:00:00Z");
    private final RemediationProposal pending = RemediationProposal.pending(UUID.randomUUID(),
            new ProposedRemediation(RemediationAction.ROLLBACK, "payment", "2.3.0", "r"), now);

    @Test
    void cannotExecuteWithoutApproval() {
        assertThatThrownBy(pending::executed).isInstanceOf(DomainException.class);
    }

    @Test
    void cannotApproveTwice() {
        RemediationProposal approved = pending.approve("alice", now);
        assertThat(approved.decidedBy()).isEqualTo("alice");
        assertThatThrownBy(() -> approved.approve("bob", now)).isInstanceOf(DomainException.class);
    }

    @Test
    void cannotApproveRejected() {
        RemediationProposal rejected = pending.reject("alice", "not convinced", now);
        assertThatThrownBy(() -> rejected.approve("bob", now)).isInstanceOf(DomainException.class);
    }

    @Test
    void describesAction() {
        assertThat(pending.describe()).isEqualTo("Roll back payment to 2.3.0");
    }
}
