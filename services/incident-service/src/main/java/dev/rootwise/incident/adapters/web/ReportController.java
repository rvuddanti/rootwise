package dev.rootwise.incident.adapters.web;

import dev.rootwise.incident.application.ReportService;
import dev.rootwise.incident.application.port.ReportRepository;
import dev.rootwise.incident.domain.Report;
import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/api/reports")
public class ReportController {

    private final ReportService reports;

    public ReportController(ReportService reports) {
        this.reports = reports;
    }

    /** X-Cache tells whether Redis served it; refresh=true recomputes and re-caches. */
    @GetMapping("/summary")
    public ResponseEntity<Report> summary(@RequestParam(defaultValue = "30") int days,
                                          @RequestParam(defaultValue = "false") boolean refresh) {
        ReportService.Result r = reports.summary(days, refresh);
        return ResponseEntity.ok()
                .header("X-Cache", r.cacheHit() ? "HIT" : "MISS")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(r.report());
    }

    /** Streams one row per incident, so memory stays flat however large the window. */
    @GetMapping(value = "/incidents.csv", produces = "text/csv")
    public ResponseEntity<StreamingResponseBody> csv(@RequestParam(defaultValue = "30") int days) {
        StreamingResponseBody body = out -> {
            Writer w = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
            w.write(String.join(",", ReportRepository.EXPORT_COLUMNS));
            w.write("\r\n");
            reports.exportIncidents(days, row -> {
                w.write(row.stream().map(ReportController::csvField).collect(Collectors.joining(",")));
                w.write("\r\n");
            });
            w.flush();
        };
        String filename = "rootwise-incidents-" + LocalDate.now() + "-" + days + "d.csv";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(body);
    }

    /** Sends the digest now (responders only). The scheduled one runs once a day. */
    @PostMapping("/digest")
    public ResponseEntity<Map<String, Object>> digest() {
        return reports.sendDigest(true)
                .<ResponseEntity<Map<String, Object>>>map(id -> ResponseEntity.status(HttpStatus.ACCEPTED)
                        .body(Map.of("eventId", id, "status", "queued")))
                .orElseGet(() -> ResponseEntity.ok(Map.of("status", "skipped")));
    }

    /**
     * RFC 4180 quoting, plus a guard against CSV/formula injection: a value starting with
     * = + - @ (or tab/CR) would be executed by spreadsheet apps, so it gets a leading quote.
     * Hypothesis text comes from an LLM reading attacker-influenced logs, so this matters.
     */
    static String csvField(Object value) {
        if (value == null) {
            return "";
        }
        String s = value.toString();
        if (!(value instanceof Number) && !s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) {
            s = "'" + s;
        }
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            s = "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }
}
