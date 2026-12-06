"""Prometheus metrics for cost, latency and quality of the AI path."""
from prometheus_client import Counter, Histogram

LLM_TOKENS = Counter("rootwise_llm_tokens", "LLM tokens consumed", ["kind"])
LLM_FAILURES = Counter("rootwise_llm_failures", "LLM reasoning attempts that fell back to heuristics", ["reason"])
INVALID_CITATIONS = Counter("rootwise_llm_invalid_citations", "Evidence ids cited by the model that do not exist")
ANALYSES = Counter("rootwise_analyses", "Completed incident analyses", ["mode"])
ANALYSIS_DURATION = Histogram(
    "rootwise_analysis_duration_seconds",
    "Time from IncidentOpened to hypotheses published",
    buckets=(5, 10, 20, 30, 45, 60, 90, 120, 180, 240, 300, 420, 600),
)
