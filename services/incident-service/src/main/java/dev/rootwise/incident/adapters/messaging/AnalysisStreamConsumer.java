package dev.rootwise.incident.adapters.messaging;

import dev.rootwise.incident.application.Streams;
import dev.rootwise.incident.config.RootwiseProperties;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.stream.StreamMessageListenerContainer;
import org.springframework.stereotype.Component;

/**
 * Consumes rootwise.analysis with a consumer group. Messages are acknowledged only
 * after the handler's transaction commits. On start-up the consumer first replays its
 * own pending (delivered but unacknowledged) messages, which covers crashes mid-batch.
 */
@Component
public class AnalysisStreamConsumer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(AnalysisStreamConsumer.class);
    private static final String GROUP = "incident-service";

    private final StringRedisTemplate redis;
    private final RedisConnectionFactory connections;
    private final AnalysisEventParser parser;
    private final String consumerName;
    private StreamMessageListenerContainer<String, MapRecord<String, String, String>> container;
    private volatile boolean running;

    public AnalysisStreamConsumer(StringRedisTemplate redis, RedisConnectionFactory connections,
                                  AnalysisEventParser parser, RootwiseProperties props) {
        this.redis = redis;
        this.connections = connections;
        this.parser = parser;
        this.consumerName = props.consumerName();
    }

    @Override
    public void start() {
        running = true;
        Thread.ofVirtual().name("analysis-consumer-start").start(this::startWithRetry);
    }

    private void startWithRetry() {
        while (running) {
            try {
                ensureGroup();
                replayPending();
                var options = StreamMessageListenerContainer.StreamMessageListenerContainerOptions.builder()
                        .pollTimeout(Duration.ofSeconds(1))
                        .batchSize(10)
                        .build();
                container = StreamMessageListenerContainer.create(connections, options);
                container.register(
                        StreamMessageListenerContainer.StreamReadRequest
                                .builder(StreamOffset.create(Streams.ANALYSIS, ReadOffset.lastConsumed()))
                                .consumer(Consumer.from(GROUP, consumerName))
                                .autoAcknowledge(false)
                                .cancelOnError(t -> false)
                                .errorHandler(t -> log.warn("stream read error: {}", t.getMessage()))
                                .build(),
                        this::handle);
                container.start();
                log.info("consuming {} as {}/{}", Streams.ANALYSIS, GROUP, consumerName);
                return;
            } catch (RuntimeException e) {
                log.warn("cannot start stream consumer yet ({}), retrying in 3s", e.getMessage());
                sleep(3000);
            }
        }
    }

    private void ensureGroup() {
        try {
            redis.execute((RedisCallback<Object>) c -> {
                c.streamCommands().xGroupCreate(Streams.ANALYSIS.getBytes(StandardCharsets.UTF_8), GROUP, ReadOffset.from("0"), true);
                return null;
            });
        } catch (RuntimeException e) {
            if (e.getMessage() == null || !e.getMessage().contains("BUSYGROUP")) {
                Throwable cause = e.getCause();
                if (cause == null || cause.getMessage() == null || !cause.getMessage().contains("BUSYGROUP")) {
                    throw e;
                }
            }
        }
    }

    private void replayPending() {
        List<MapRecord<String, Object, Object>> pending = redis.opsForStream().read(
                Consumer.from(GROUP, consumerName),
                StreamReadOptions.empty().count(500),
                StreamOffset.create(Streams.ANALYSIS, ReadOffset.from("0")));
        if (pending == null || pending.isEmpty()) {
            return;
        }
        log.info("replaying {} pending analysis events", pending.size());
        for (MapRecord<String, Object, Object> r : pending) {
            Object event = r.getValue().get("event");
            if (event != null && process(event.toString())) {
                redis.opsForStream().acknowledge(GROUP, r);
            }
        }
    }

    private void handle(MapRecord<String, String, String> record) {
        String event = record.getValue().get("event");
        if (event == null || process(event)) {
            redis.opsForStream().acknowledge(GROUP, record);
        }
    }

    private boolean process(String event) {
        try {
            parser.dispatch(event);
            return true;
        } catch (Exception e) {
            log.error("failed to process analysis event, leaving it pending: {}", e.getMessage(), e);
            return false;
        }
    }

    @Override
    public void stop() {
        running = false;
        if (container != null) {
            container.stop();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
