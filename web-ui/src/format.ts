export function time(iso: string | null | undefined): string {
  if (!iso) return "-";
  return new Date(iso).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit", second: "2-digit" });
}

export function dateTime(iso: string | null | undefined): string {
  if (!iso) return "-";
  return new Date(iso).toLocaleString([], { month: "short", day: "numeric", hour: "2-digit", minute: "2-digit" });
}

export function duration(fromIso: string, toIso?: string | null): string {
  const ms = (toIso ? new Date(toIso).getTime() : Date.now()) - new Date(fromIso).getTime();
  const s = Math.max(0, Math.round(ms / 1000));
  if (s < 60) return `${s}s`;
  const m = Math.floor(s / 60);
  return m < 60 ? `${m}m ${s % 60}s` : `${Math.floor(m / 60)}h ${m % 60}m`;
}

export function seconds(ms: number | null | undefined): string {
  if (ms == null) return "";
  return ms < 1000 ? `${ms} ms` : `${(ms / 1000).toFixed(1)} s`;
}

export const STEP_LABELS: Record<string, string> = {
  collect_metrics: "Metrics",
  search_logs: "Logs",
  recent_deploys: "Deployments",
  retrieve_knowledge: "Past incidents",
  reason: "Root-cause reasoning",
  propose_remediation: "Remediation",
  analysis: "Analysis",
};

export const CATEGORY_LABELS: Record<string, string> = {
  bad_deploy: "Bad deploy",
  resource_exhaustion: "Resource exhaustion",
  dependency_degradation: "Dependency degradation",
  downstream_symptom: "Downstream symptom",
  other: "Other",
};
