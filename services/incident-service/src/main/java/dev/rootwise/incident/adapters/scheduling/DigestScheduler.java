package dev.rootwise.incident.adapters.scheduling;

import dev.rootwise.incident.application.ReportService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Daily digest. ReportService's Redis run-once guard keeps it to one per day across replicas. */
@Component
public class DigestScheduler {

    private static final Logger log = LoggerFactory.getLogger(DigestScheduler.class);

    private final ReportService reports;

    public DigestScheduler(ReportService reports) {
        this.reports = reports;
    }

    @Scheduled(cron = "${rootwise.reports.digest-cron}", zone = "UTC")
    public void daily() {
        try {
            reports.sendDigest(false).ifPresentOrElse(
                    id -> log.info("daily digest queued as {}", id),
                    () -> log.info("daily digest already sent today by another instance"));
        } catch (RuntimeException e) {
            log.warn("daily digest failed: {}", e.getMessage());
        }
    }
}
