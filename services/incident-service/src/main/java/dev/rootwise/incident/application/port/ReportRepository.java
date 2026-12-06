package dev.rootwise.incident.application.port;

import dev.rootwise.incident.domain.Report;
import java.io.IOException;
import java.time.Instant;
import java.util.List;

public interface ReportRepository {

    /** Aggregates over incidents opened in [from, to). */
    Report compute(int days, Instant from, Instant to);

    /** One flat row per incident opened in [from, to), streamed in opened order. */
    void exportIncidents(Instant from, Instant to, RowSink sink) throws IOException;

    @FunctionalInterface
    interface RowSink {
        void accept(List<Object> row) throws IOException;
    }

    List<String> EXPORT_COLUMNS = List.of("incident_id", "opened_at", "resolved_at", "minutes_to_resolve",
            "primary_service", "severity", "status", "top_category", "top_hypothesis", "analysis_mode",
            "proposal_action", "proposal_target", "proposal_parameter", "proposal_status", "decided_by");
}
