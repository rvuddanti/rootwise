package dev.rootwise.incident.adapters.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rootwise.incident.application.port.ReportCache;
import dev.rootwise.incident.domain.Report;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Reports cached as JSON strings with a TTL (SET key value EX ttl). Keys carry a version
 * ("v1"), so a change to the report shape never reads an old entry. The Redis instance
 * runs with maxmemory-policy volatile-lru: only keys with a TTL (this cache) are evicted
 * under memory pressure, never the event streams. Any Redis error is a cache miss.
 */
@Component
public class RedisReportCache implements ReportCache {

    private static final Logger log = LoggerFactory.getLogger(RedisReportCache.class);
    private static final String PREFIX = "rootwise:";

    private final StringRedisTemplate redis;
    private final ObjectMapper json;

    public RedisReportCache(StringRedisTemplate redis, ObjectMapper json) {
        this.redis = redis;
        this.json = json;
    }

    @Override
    public Optional<Report> get(String key) {
        try {
            String value = redis.opsForValue().get(PREFIX + key);
            return value == null ? Optional.empty() : Optional.of(json.readValue(value, Report.class));
        } catch (Exception e) {
            log.warn("report cache read failed, computing instead: {}", e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public void put(String key, Report report, Duration ttl) {
        try {
            redis.opsForValue().set(PREFIX + key, json.writeValueAsString(report), ttl);
        } catch (Exception e) {
            log.warn("report cache write failed: {}", e.getMessage());
        }
    }

    @Override
    public boolean acquireOnce(String key, Duration ttl) {
        try {
            return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(PREFIX + key, "1", ttl));
        } catch (Exception e) {
            // Without Redis we cannot coordinate replicas; one instance runs here, so go ahead.
            log.warn("run-once guard unavailable ({}), proceeding", e.getMessage());
            return true;
        }
    }
}
