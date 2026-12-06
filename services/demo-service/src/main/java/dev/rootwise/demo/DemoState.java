package dev.rootwise.demo;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;

/**
 * Runtime state that the fault injector and remediation actions change:
 * the "deployed" version, active faults and feature flags.
 */
@Component
public class DemoState {

    public static final Set<String> KNOWN_FAULTS = Set.of("gateway-latency", "pool-leak");
    public static final Set<String> KNOWN_FLAGS = Set.of("fallback-gateway");
    public static final int POOL_SIZE = 10;

    private final AtomicReference<String> version;
    private final Set<String> faults = ConcurrentHashMap.newKeySet();
    private final Set<String> flags = ConcurrentHashMap.newKeySet();
    private final AtomicInteger leakedConnections = new AtomicInteger();

    public DemoState(DemoProperties props) {
        this.version = new AtomicReference<>(props.version());
    }

    public String version() {
        return version.get();
    }

    public String deploy(String newVersion) {
        return version.getAndSet(newVersion);
    }

    public boolean fault(String name) {
        return faults.contains(name);
    }

    public void setFault(String name, boolean enabled) {
        if (!KNOWN_FAULTS.contains(name)) {
            throw new IllegalArgumentException("unknown fault " + name);
        }
        if (enabled) {
            faults.add(name);
        } else {
            faults.remove(name);
            if (name.equals("pool-leak")) {
                leakedConnections.set(0);
            }
        }
    }

    public boolean flag(String name) {
        return flags.contains(name);
    }

    public void setFlag(String name, boolean enabled) {
        if (!KNOWN_FLAGS.contains(name)) {
            throw new IllegalArgumentException("unknown flag " + name);
        }
        if (enabled) {
            flags.add(name);
        } else {
            flags.remove(name);
        }
    }

    /** Leaks one pooled connection and returns how many are now leaked (capped at the pool size). */
    public int leakConnection() {
        return leakedConnections.updateAndGet(n -> Math.min(POOL_SIZE, n + 1));
    }

    public void restart() {
        faults.clear();
        leakedConnections.set(0);
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> m = new TreeMap<>();
        m.put("version", version());
        m.put("faults", Set.copyOf(faults));
        m.put("flags", Set.copyOf(flags));
        m.put("leakedConnections", leakedConnections.get());
        return m;
    }
}
