package dev.rootwise.incident.application.port;

import dev.rootwise.incident.domain.Report;
import java.time.Duration;
import java.util.Optional;

/**
 * Cache-aside store for computed reports. Implementations must degrade to a miss
 * (never throw) when the cache is unavailable: reports stay correct, only slower.
 */
public interface ReportCache {

    Optional<Report> get(String key);

    void put(String key, Report report, Duration ttl);

    /**
     * Run-once guard across replicas (e.g. the daily digest). Returns true for exactly one
     * caller per key until it expires.
     */
    boolean acquireOnce(String key, Duration ttl);
}
