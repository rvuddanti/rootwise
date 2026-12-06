package dev.rootwise.demo;

import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Control plane used by the fault injector (chaos) and by Rootwise remediation.
 * Protected by a shared admin token.
 */
@RestController
@RequestMapping("/admin")
public class AdminController {

    private static final Logger log = LoggerFactory.getLogger(AdminController.class);

    private final DemoState state;
    private final DemoProperties props;

    public AdminController(DemoState state, DemoProperties props) {
        this.state = state;
        this.props = props;
    }

    public record DeployRequest(String version) {}

    public record LogRequest(String message) {}

    @GetMapping("/state")
    public Map<String, Object> state(@RequestHeader("X-Admin-Token") String token) {
        authorize(token);
        return state.snapshot();
    }

    @PostMapping("/deploy")
    public Map<String, Object> deploy(@RequestHeader("X-Admin-Token") String token, @RequestBody DeployRequest req) {
        authorize(token);
        if (req.version() == null || !req.version().matches("[0-9]+\\.[0-9]+\\.[0-9]+")) {
            throw new IllegalArgumentException("version must look like 1.2.3");
        }
        String previous = state.deploy(req.version());
        log.info("deployed {} version {} (previous {})", props.serviceName(), req.version(), previous);
        return state.snapshot();
    }

    @PostMapping("/faults/{name}")
    public Map<String, Object> fault(@RequestHeader("X-Admin-Token") String token, @PathVariable String name,
                                     @RequestParam(defaultValue = "true") boolean enabled) {
        authorize(token);
        state.setFault(name, enabled);
        log.info("fault {} {}", name, enabled ? "enabled" : "disabled");
        return state.snapshot();
    }

    @PostMapping("/flags/{name}")
    public Map<String, Object> flag(@RequestHeader("X-Admin-Token") String token, @PathVariable String name,
                                    @RequestParam(defaultValue = "true") boolean enabled) {
        authorize(token);
        state.setFlag(name, enabled);
        log.info("feature flag {} set to {}", name, enabled);
        return state.snapshot();
    }

    @PostMapping("/restart")
    public Map<String, Object> restart(@RequestHeader("X-Admin-Token") String token) {
        authorize(token);
        state.restart();
        log.info("{} restarted: connection pool and in-memory state reset", props.serviceName());
        return state.snapshot();
    }

    /** Writes an arbitrary WARN line. Used to demonstrate prompt-injection defence. */
    @PostMapping("/log")
    public Map<String, Object> writeLog(@RequestHeader("X-Admin-Token") String token, @RequestBody LogRequest req) {
        authorize(token);
        log.warn("{}", req.message());
        return Map.of("logged", true);
    }

    private void authorize(String token) {
        byte[] expected = props.adminToken().getBytes(StandardCharsets.UTF_8);
        byte[] actual = token == null ? new byte[0] : token.getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expected, actual)) {
            throw new SecurityException("invalid admin token");
        }
    }

    @ExceptionHandler(SecurityException.class)
    ResponseEntity<Map<String, String>> forbidden(SecurityException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }
}
