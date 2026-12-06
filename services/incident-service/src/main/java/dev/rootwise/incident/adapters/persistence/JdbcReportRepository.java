package dev.rootwise.incident.adapters.persistence;

import static dev.rootwise.incident.adapters.persistence.Sql.ts;

import dev.rootwise.incident.application.port.ReportRepository;
import dev.rootwise.incident.domain.Report;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Report aggregates computed in Postgres (percentiles, buckets) rather than in the JVM. */
@Repository
public class JdbcReportRepository implements ReportRepository {

    /** Incidents in the window, with their latest proposal (if any). */
    private static final String WINDOW = """
            WITH inc AS (
                SELECT i.*, p.action AS p_action, p.target_service AS p_target, p.parameter AS p_parameter,
                       p.status AS p_status, p.decided_by AS p_decided_by, p.decided_at AS p_decided_at,
                       p.created_at AS p_created_at
                FROM incidents i
                LEFT JOIN LATERAL (
                    SELECT * FROM remediation_proposals rp WHERE rp.incident_id = i.id
                    ORDER BY rp.created_at DESC LIMIT 1) p ON true
                WHERE i.opened_at >= :from AND i.opened_at < :to)
            """;
    private static final String TTR = "extract(epoch FROM resolved_at - opened_at)::float8";

    private final JdbcClient jdbc;

    public JdbcReportRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Report compute(int days, Instant from, Instant to) {
        long start = System.nanoTime();
        Map<String, Object> window = Map.of("from", ts(from), "to", ts(to));

        Report.Totals totals = jdbc.sql(WINDOW + """
                SELECT count(*) AS total,
                       count(*) FILTER (WHERE status = 'RESOLVED') AS resolved
                FROM inc""").params(window)
                .query((rs, n) -> new Report.Totals(rs.getLong("total"), rs.getLong("resolved"),
                        rs.getLong("total") - rs.getLong("resolved")))
                .single();

        Report.Durations durations = jdbc.sql(WINDOW + """
                SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY %1$s) FILTER (WHERE resolved_at IS NOT NULL) AS mttr50,
                       percentile_cont(0.9) WITHIN GROUP (ORDER BY %1$s) FILTER (WHERE resolved_at IS NOT NULL) AS mttr90,
                       percentile_cont(0.5) WITHIN GROUP (ORDER BY extract(epoch FROM p_created_at - opened_at)::float8)
                           FILTER (WHERE p_created_at IS NOT NULL) AS to_proposal50,
                       percentile_cont(0.5) WITHIN GROUP (ORDER BY extract(epoch FROM p_decided_at - p_created_at)::float8)
                           FILTER (WHERE p_decided_at IS NOT NULL AND p_status <> 'INVALID') AS to_decision50
                FROM inc""".formatted(TTR)).params(window)
                .query((rs, n) -> new Report.Durations(dbl(rs, "mttr50"), dbl(rs, "mttr90"),
                        dbl(rs, "to_proposal50"), dbl(rs, "to_decision50")))
                .single();

        Report.Ai ai = jdbc.sql(WINDOW + """
                SELECT count(*) FILTER (WHERE analysis->>'mode' = 'llm') AS llm,
                       count(*) FILTER (WHERE analysis->>'mode' = 'heuristic') AS heuristic,
                       coalesce(sum(coalesce((analysis->>'promptTokens')::bigint, 0)
                                  + coalesce((analysis->>'completionTokens')::bigint, 0)), 0) AS tokens,
                       count(*) FILTER (WHERE p_status IN ('APPROVED', 'EXECUTED', 'FAILED')) AS approved,
                       count(*) FILTER (WHERE p_status IN ('APPROVED', 'EXECUTED', 'FAILED', 'REJECTED')) AS decided,
                       count(*) FILTER (WHERE p_status = 'EXECUTED') AS executed,
                       count(*) FILTER (WHERE p_status = 'EXECUTED' AND resolved_at IS NOT NULL
                                        AND resolved_at - p_decided_at <= interval '5 minutes') AS verified
                FROM inc""").params(window)
                .query((rs, n) -> {
                    long llm = rs.getLong("llm"), heuristic = rs.getLong("heuristic");
                    return new Report.Ai(llm, heuristic, ratio(llm, llm + heuristic), rs.getLong("tokens"),
                            ratio(rs.getLong("approved"), rs.getLong("decided")),
                            ratio(rs.getLong("verified"), rs.getLong("executed")));
                })
                .single();

        List<Report.Bucket> perDay = jdbc.sql(WINDOW + """
                SELECT to_char(date_trunc('day', opened_at AT TIME ZONE 'UTC'), 'YYYY-MM-DD') AS key, count(*) AS n,
                       percentile_cont(0.5) WITHIN GROUP (ORDER BY %s) FILTER (WHERE resolved_at IS NOT NULL) AS mttr
                FROM inc GROUP BY 1 ORDER BY 1""".formatted(TTR)).params(window).query(this::bucket).list();

        List<Report.Bucket> byService = jdbc.sql(WINDOW + """
                SELECT primary_service AS key, count(*) AS n,
                       percentile_cont(0.5) WITHIN GROUP (ORDER BY %s) FILTER (WHERE resolved_at IS NOT NULL) AS mttr
                FROM inc GROUP BY 1 ORDER BY n DESC, key""".formatted(TTR)).params(window).query(this::bucket).list();

        List<Report.Bucket> byCategory = jdbc.sql(WINDOW + """
                SELECT coalesce(analysis->'hypotheses'->0->>'category', 'not analysed') AS key, count(*) AS n,
                       percentile_cont(0.5) WITHIN GROUP (ORDER BY %s) FILTER (WHERE resolved_at IS NOT NULL) AS mttr
                FROM inc GROUP BY 1 ORDER BY n DESC, key""".formatted(TTR)).params(window).query(this::bucket).list();

        List<Report.Bucket> outcomes = jdbc.sql(WINDOW + """
                SELECT coalesce(p_status, 'NO_PROPOSAL') AS key, count(*) AS n, NULL::float8 AS mttr
                FROM inc GROUP BY 1 ORDER BY n DESC, key""").params(window).query(this::bucket).list();

        long computeMillis = (System.nanoTime() - start) / 1_000_000;
        return new Report(days, from, to, Instant.now(), computeMillis, totals, durations, ai,
                perDay, byService, byCategory, outcomes);
    }

    @Override
    public void exportIncidents(Instant from, Instant to, RowSink sink) throws IOException {
        try {
            jdbc.sql(WINDOW + """
                    SELECT id, opened_at, resolved_at, round((%s / 60)::numeric, 1) AS minutes, primary_service,
                           severity, status, analysis->'hypotheses'->0->>'category' AS category,
                           analysis->'hypotheses'->0->>'title' AS hypothesis, analysis->>'mode' AS mode,
                           p_action, p_target, p_parameter, p_status, p_decided_by
                    FROM inc ORDER BY opened_at""".formatted(TTR))
                    .params(Map.of("from", ts(from), "to", ts(to)))
                    .query(rs -> {
                        List<Object> row = new ArrayList<>(15);
                        row.add(rs.getString("id"));
                        row.add(instant(rs, "opened_at"));
                        row.add(instant(rs, "resolved_at"));
                        row.add(rs.getBigDecimal("minutes"));
                        for (String c : List.of("primary_service", "severity", "status", "category", "hypothesis", "mode",
                                "p_action", "p_target", "p_parameter", "p_status", "p_decided_by")) {
                            row.add(rs.getString(c));
                        }
                        try {
                            sink.accept(row);
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private Report.Bucket bucket(ResultSet rs, int n) throws SQLException {
        return new Report.Bucket(rs.getString("key"), rs.getLong("n"), dbl(rs, "mttr"));
    }

    private static Double dbl(ResultSet rs, String column) throws SQLException {
        double v = rs.getDouble(column);
        return rs.wasNull() ? null : Math.round(v * 10) / 10.0;
    }

    private static Double ratio(long part, long whole) {
        return whole == 0 ? null : Math.round(1000.0 * part / whole) / 1000.0;
    }

    private static String instant(ResultSet rs, String column) throws SQLException {
        var t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant().toString();
    }
}
