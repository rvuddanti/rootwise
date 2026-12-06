package dev.rootwise.incident.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.rootwise.incident.application.port.EventOutbox;
import dev.rootwise.incident.application.port.ReportCache;
import dev.rootwise.incident.application.port.ReportRepository;
import dev.rootwise.incident.domain.Report;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ReportServiceTest {

    private final Instant now = Instant.parse("2026-01-01T10:00:30Z");
    private final ReportRepository repository = mock(ReportRepository.class);
    private final EventOutbox outbox = mock(EventOutbox.class);
    private final InMemoryCache cache = new InMemoryCache();
    private ReportService service;

    @BeforeEach
    void setUp() {
        service = new ReportService(repository, cache, outbox, Clock.fixed(now, ZoneOffset.UTC), Duration.ofSeconds(60),
                "http://ui");
        when(repository.compute(anyInt(), any(), any())).thenAnswer(i -> report(i.getArgument(0)));
    }

    @Test
    void firstRequestComputesAndCachesSecondIsServedFromCache() {
        assertThat(service.summary(30, false).cacheHit()).isFalse();
        assertThat(service.summary(30, false).cacheHit()).isTrue();
        verify(repository, times(1)).compute(anyInt(), any(), any());
        assertThat(cache.ttls).containsEntry("reports:summary:v1:30", Duration.ofSeconds(60));
    }

    @Test
    void refreshBypassesTheCacheAndReplacesTheEntry() {
        service.summary(30, false);
        assertThat(service.summary(30, true).cacheHit()).isFalse();
        verify(repository, times(2)).compute(anyInt(), any(), any());
    }

    @Test
    void windowIsMinuteAlignedAndDaysAreClamped() {
        service.summary(9999, false);
        Instant to = Instant.parse("2026-01-01T10:01:00Z");
        verify(repository).compute(365, to.minus(Duration.ofDays(365)), to);
    }

    @Test
    void cacheOutageOnlyMakesItSlower() {
        ReportCache broken = new InMemoryCache() {
            @Override public Optional<Report> get(String key) { return Optional.empty(); }
            @Override public void put(String key, Report report, Duration ttl) { }
        };
        var s = new ReportService(repository, broken, outbox, Clock.fixed(now, ZoneOffset.UTC), Duration.ofSeconds(60), "u");
        assertThat(s.summary(7, false).report().days()).isEqualTo(7);
        assertThat(s.summary(7, false).cacheHit()).isFalse();
    }

    @Test
    void scheduledDigestIsSentOncePerDayAcrossReplicas() {
        assertThat(service.sendDigest(false)).isPresent();
        assertThat(service.sendDigest(false)).isEmpty(); // second replica / second run the same day
        assertThat(service.sendDigest(true)).isPresent(); // manual "send now" always sends
        verify(outbox, times(2)).enqueue(eq("amqp:digest.info.all"), any());
    }

    @Test
    void digestIsNotSentWhenTheGuardIsHeld() {
        cache.acquireOnce("reports:digest:2026-01-01", Duration.ofHours(1));
        assertThat(service.sendDigest(false)).isEmpty();
        verify(outbox, never()).enqueue(any(), any());
    }

    private static Report report(int days) {
        return new Report(days, Instant.EPOCH, Instant.EPOCH, Instant.EPOCH, 12,
                new Report.Totals(10, 9, 1), new Report.Durations(300.0, 900.0, 60.0, 120.0),
                new Report.Ai(7, 3, 0.7, 12000, 0.8, 0.75), List.of(), List.of(), List.of(), List.of());
    }

    static class InMemoryCache implements ReportCache {
        final Map<String, Report> values = new HashMap<>();
        final Map<String, Duration> ttls = new HashMap<>();
        final Map<String, Boolean> guards = new HashMap<>();

        @Override public Optional<Report> get(String key) { return Optional.ofNullable(values.get(key)); }

        @Override public void put(String key, Report report, Duration ttl) {
            values.put(key, report);
            ttls.put(key, ttl);
        }

        @Override public boolean acquireOnce(String key, Duration ttl) { return guards.putIfAbsent(key, true) == null; }
    }
}
