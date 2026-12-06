package dev.rootwise.demo;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * The business endpoints of the three demo services. Every instance exposes all
 * of them, but each service only receives traffic on its own endpoint:
 * checkout -> /api/checkout, payment -> /api/charge, inventory -> /api/reserve.
 */
@RestController
public class BusinessController {

    private static final Logger log = LoggerFactory.getLogger(BusinessController.class);
    private static final String BAD_PAYMENT_VERSION = "2.3.1";
    private static final String BAD_CHECKOUT_VERSION = "1.8.1";

    private final DemoState state;
    private final DemoProperties props;
    private final RestClient rest;

    public BusinessController(DemoState state, DemoProperties props) {
        this.state = state;
        this.props = props;
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(3));
        this.rest = RestClient.builder().requestFactory(factory).build();
    }

    @PostMapping("/api/checkout")
    public ResponseEntity<Map<String, Object>> checkout() {
        String orderId = UUID.randomUUID().toString().substring(0, 8);
        if (BAD_CHECKOUT_VERSION.equals(state.version()) && ThreadLocalRandom.current().nextInt(100) < 25) {
            log.error("checkout failed for order {}: java.lang.NullPointerException: Cannot invoke \"Cart.getPromotions()\" because \"cart\" is null", orderId);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("order", orderId, "status", "error"));
        }
        String current = "inventory";
        try {
            callPeer("inventory", "/api/reserve");
            current = "payment";
            long start = System.nanoTime();
            callPeer("payment", "/api/charge");
            long ms = (System.nanoTime() - start) / 1_000_000;
            if (ms > 800) {
                log.warn("slow downstream call to payment took {}ms for order {}", ms, orderId);
            }
            return ResponseEntity.ok(Map.of("order", orderId, "status", "confirmed"));
        } catch (RestClientResponseException e) {
            log.error("checkout failed for order {}: downstream {} returned HTTP {}", orderId, current, e.getStatusCode().value());
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("order", orderId, "status", "failed"));
        } catch (ResourceAccessException e) {
            log.error("checkout failed for order {}: timeout calling {}", orderId, current);
            return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).body(Map.of("order", orderId, "status", "timeout"));
        }
    }

    @PostMapping("/api/charge")
    public ResponseEntity<Map<String, Object>> charge() throws InterruptedException {
        var rnd = ThreadLocalRandom.current();
        Thread.sleep(15 + rnd.nextInt(35));

        if (BAD_PAYMENT_VERSION.equals(state.version())) {
            long extra = 1100 + rnd.nextInt(500);
            Thread.sleep(extra);
            if (rnd.nextInt(100) < 30) {
                log.warn("fraud-check: risk payload serialization took {}ms (risk-schema v5)", extra);
            }
        }

        if (state.fault("gateway-latency") && !state.flag("fallback-gateway")) {
            Thread.sleep(1900 + rnd.nextInt(400));
            if (rnd.nextInt(100) < 25) {
                log.error("card-gateway: read timeout after 2000ms calling https://card-gateway.example/authorize, giving up");
                return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).body(Map.of("status", "gateway-timeout"));
            }
            log.warn("card-gateway: read timeout after 2000ms, retry 1/1 succeeded");
        }
        return ResponseEntity.ok(Map.of("status", "charged"));
    }

    @PostMapping("/api/reserve")
    public ResponseEntity<Map<String, Object>> reserve() throws InterruptedException {
        var rnd = ThreadLocalRandom.current();
        Thread.sleep(5 + rnd.nextInt(20));
        if (state.fault("pool-leak")) {
            int leaked = state.leakConnection();
            if (leaked >= DemoState.POOL_SIZE) {
                Thread.sleep(300);
                log.error("HikariPool-1 - Connection is not available, request timed out after 300ms (total={}, active={}, idle=0, waiting={})",
                        DemoState.POOL_SIZE, DemoState.POOL_SIZE, 5 + rnd.nextInt(30));
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("status", "pool-exhausted"));
            }
            if (leaked >= DemoState.POOL_SIZE - 3) {
                log.warn("HikariPool-1 - Connection leak detection triggered for connection on thread {}, stack trace follows", Thread.currentThread().getName());
            }
        }
        return ResponseEntity.ok(Map.of("status", "reserved"));
    }

    private void callPeer(String peer, String path) {
        rest.post().uri(props.peerUrl(peer) + path).retrieve().toBodilessEntity();
    }
}
