package dev.rootwise.incident.application;

import dev.rootwise.incident.application.port.EventOutbox;
import dev.rootwise.incident.application.port.ReportCache;
import dev.rootwise.incident.application.port.ReportRepository;
import dev.rootwise.incident.domain.Report;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Operational reports with cache-aside caching. Aggregating thousands of incidents takes
 * tens of milliseconds in Postgres; the cached copy is served for {@code ttl}. Windows are
 * aligned to the minute, so every request in the same minute shares one cache entry.
 */
public class ReportService {

    public record Result(Report report, boolean cacheHit) {}

    static final int MAX_DAYS = 365;

    private final ReportRepository repository;
    private final ReportCache cache;
    private final EventOutbox outbox;
    private final Clock clock;
    private final Duration ttl;
    private final String uiBaseUrl;

    public ReportService(ReportRepository repository, ReportCache cache, EventOutbox outbox, Clock clock,
                         Duration ttl, String uiBaseUrl) {
        this.repository = repository;
        this.cache = cache;
        this.outbox = outbox;
        this.clock = clock;
        this.ttl = ttl;
        this.uiBaseUrl = uiBaseUrl;
    }

    public Result summary(int days, boolean refresh) {
        int d = clamp(days);
        String key = "reports:summary:v1:" + d;
        if (!refresh) {
            Optional<Report> cached = cache.get(key);
            if (cached.isPresent()) {
                return new Result(cached.get(), true);
            }
        }
        Instant to = clock.instant().truncatedTo(ChronoUnit.MINUTES).plus(Duration.ofMinutes(1));
        Report report = repository.compute(d, to.minus(Duration.ofDays(d)), to);
        cache.put(key, report, ttl);
        return new Result(report, false);
    }

    public void exportIncidents(int days, ReportRepository.RowSink sink) throws IOException {
        Instant to = clock.instant();
        repository.exportIncidents(to.minus(Duration.ofDays(clamp(days))), to, sink);
    }

    /** Daily digest; at most one per UTC day across replicas unless {@code force}. Returns the event id, or empty if skipped. */
    public Optional<UUID> sendDigest(boolean force) {
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        if (!force && !cache.acquireOnce("reports:digest:" + today, Duration.ofHours(23))) {
            return Optional.empty();
        }
        Report r = summary(1, true).report();
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("incidents", r.totals().incidents());
        facts.put("resolved", r.totals().resolved());
        facts.put("active", r.totals().active());
        facts.put("mttrP50Minutes", minutes(r.durations().mttrP50()));
        facts.put("toProposalP50Seconds", round(r.durations().toProposalP50()));
        facts.put("approvalRate", percent(r.ai().approvalRate()));
        facts.put("verifiedFixRate", percent(r.ai().verifiedFixRate()));
        facts.put("llmShare", percent(r.ai().llmShare()));
        String message = r.totals().incidents() == 0
                ? "No incidents in the last 24 hours."
                : String.format("%d incidents in the last 24 hours (%d resolved, %d active). Median time to resolve: %s min.",
                        r.totals().incidents(), r.totals().resolved(), r.totals().active(), minutes(r.durations().mttrP50()));
        Notifications.Notification n = Notifications.digest("Rootwise daily digest for " + today, message, facts,
                uiBaseUrl, clock.instant());
        outbox.enqueue(n.destination(), n.event());
        return Optional.of(n.event().eventId());
    }

    static int clamp(int days) {
        return Math.max(1, Math.min(MAX_DAYS, days));
    }

    private static Double minutes(Double seconds) {
        return seconds == null ? null : Math.round(seconds / 6.0) / 10.0;
    }

    private static Double round(Double v) {
        return v == null ? null : Math.round(v * 10) / 10.0;
    }

    private static String percent(Double ratio) {
        return ratio == null ? null : Math.round(ratio * 100) + "%";
    }
}
