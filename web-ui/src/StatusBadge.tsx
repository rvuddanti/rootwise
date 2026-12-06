import type { IncidentStatus } from "./types";

const LABELS: Record<IncidentStatus, string> = {
  OPEN: "Open",
  ANALYZING: "Analyzing",
  PROPOSED: "Awaiting approval",
  MITIGATING: "Mitigating",
  MITIGATED: "Mitigated",
  RESOLVED: "Resolved",
};

export function StatusBadge({ status }: { status: IncidentStatus }) {
  return <span className={`badge status-${status.toLowerCase()}`}>{LABELS[status]}</span>;
}

export const LIFECYCLE: IncidentStatus[] = ["OPEN", "ANALYZING", "PROPOSED", "MITIGATING", "MITIGATED", "RESOLVED"];

export function Lifecycle({ status }: { status: IncidentStatus }) {
  const current = LIFECYCLE.indexOf(status);
  return (
    <ol className="lifecycle" aria-label="Incident lifecycle">
      {LIFECYCLE.map((s, i) => (
        <li key={s} className={i < current ? "done" : i === current ? "current" : undefined}>
          {LABELS[s]}
        </li>
      ))}
    </ol>
  );
}
