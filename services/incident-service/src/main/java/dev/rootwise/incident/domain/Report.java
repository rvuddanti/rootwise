package dev.rootwise.incident.domain;

import java.time.Instant;
import java.util.List;

/**
 * Operational report over the incidents opened in [from, to). Durations are in seconds
 * and null when there is no data.
 */
public record Report(
        int days,
        Instant from,
        Instant to,
        Instant generatedAt,
        long computeMillis,
        Totals totals,
        Durations durations,
        Ai ai,
        List<Bucket> perDay,
        List<Bucket> byService,
        List<Bucket> byCategory,
        List<Bucket> outcomes) {

    public record Totals(long incidents, long resolved, long active) {}

    /** p50/p90 time to resolve (MTTR), p50 time from incident to AI proposal and from proposal to human decision. */
    public record Durations(Double mttrP50, Double mttrP90, Double toProposalP50, Double toDecisionP50) {}

    /**
     * llmShare: analyses by the LLM vs the rule-based fallback. approvalRate: approved / decided proposals.
     * verifiedFixRate: executed actions followed by recovery within 5 minutes.
     */
    public record Ai(long llm, long heuristic, Double llmShare, long tokens, Double approvalRate, Double verifiedFixRate) {}

    /** A count, optionally with the median time to resolve (seconds) for the bucket. */
    public record Bucket(String key, long count, Double mttrP50) {}
}
