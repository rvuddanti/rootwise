package dev.rootwise.incident.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IncidentStatusTest {

    private final Instant now = Instant.parse("2026-01-01T10:00:00Z");

    @Test
    void happyPathLifecycle() {
        Incident i = Incident.open(UUID.randomUUID(), "t", "payment", "critical", now);
        i = i.transitionTo(IncidentStatus.ANALYZING, now)
                .transitionTo(IncidentStatus.PROPOSED, now)
                .transitionTo(IncidentStatus.MITIGATING, now)
                .transitionTo(IncidentStatus.MITIGATED, now)
                .transitionTo(IncidentStatus.RESOLVED, now.plusSeconds(60));
        assertThat(i.status()).isEqualTo(IncidentStatus.RESOLVED);
        assertThat(i.resolvedAt()).isEqualTo(now.plusSeconds(60));
        assertThat(i.isActive()).isFalse();
    }

    @Test
    void cannotMitigateWithoutApprovalStep() {
        Incident i = Incident.open(UUID.randomUUID(), "t", "payment", "critical", now);
        assertThatThrownBy(() -> i.transitionTo(IncidentStatus.MITIGATING, now)).isInstanceOf(DomainException.class);
    }

    @Test
    void resolvedIsTerminal() {
        for (IncidentStatus next : IncidentStatus.values()) {
            assertThat(IncidentStatus.RESOLVED.canTransitionTo(next)).isFalse();
        }
    }

    @Test
    void anyActiveStateCanResolve() {
        for (IncidentStatus s : IncidentStatus.values()) {
            if (s != IncidentStatus.RESOLVED) {
                assertThat(s.canTransitionTo(IncidentStatus.RESOLVED)).as(s.name()).isTrue();
            }
        }
    }
}
