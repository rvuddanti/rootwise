export type IncidentStatus = "OPEN" | "ANALYZING" | "PROPOSED" | "MITIGATING" | "MITIGATED" | "RESOLVED";

export interface Incident {
  id: string;
  title: string;
  primaryService: string;
  severity: string;
  status: IncidentStatus;
  openedAt: string;
  updatedAt: string;
  resolvedAt: string | null;
}

export interface AlertRecord {
  fingerprint: string;
  alertname: string;
  service: string;
  severity: string | null;
  summary: string | null;
  status: "FIRING" | "RESOLVED";
  startsAt: string;
  endsAt: string | null;
}

export interface AgentStep {
  step: string;
  status: "started" | "completed" | "failed";
  summary: string;
  durationMs: number | null;
  recordedAt: string;
}

export interface Evidence {
  id: string;
  kind: "metric" | "log" | "deploy" | "knowledge";
  service: string | null;
  text: string;
}

export interface Hypothesis {
  title: string;
  service: string;
  category: string;
  confidence: number;
  evidence: string[];
  reasoning: string;
}

export interface Analysis {
  mode: "llm" | "heuristic";
  model: string | null;
  evidence: Evidence[];
  hypotheses: Hypothesis[];
  promptTokens: number;
  completionTokens: number;
  durationMs: number;
}

export interface Proposal {
  id: string;
  incidentId: string;
  action: "ROLLBACK" | "RESTART" | "SET_FLAG";
  targetService: string;
  parameter: string | null;
  rationale: string;
  status: "PENDING" | "APPROVED" | "REJECTED" | "INVALID" | "EXECUTED" | "FAILED";
  statusReason: string | null;
  decidedBy: string | null;
  decidedAt: string | null;
  createdAt: string;
}

export interface IncidentView {
  incident: Incident;
  alerts: AlertRecord[];
  steps: AgentStep[];
  analysis: Analysis | null;
  proposals: Proposal[];
  postmortem: string | null;
}

export interface Bucket {
  key: string;
  count: number;
  mttrP50: number | null;
}

export interface Report {
  days: number;
  from: string;
  to: string;
  generatedAt: string;
  computeMillis: number;
  totals: { incidents: number; resolved: number; active: number };
  durations: { mttrP50: number | null; mttrP90: number | null; toProposalP50: number | null; toDecisionP50: number | null };
  ai: {
    llm: number;
    heuristic: number;
    llmShare: number | null;
    tokens: number;
    approvalRate: number | null;
    verifiedFixRate: number | null;
  };
  perDay: Bucket[];
  byService: Bucket[];
  byCategory: Bucket[];
  outcomes: Bucket[];
}

export interface ReportResult {
  report: Report;
  cache: "HIT" | "MISS" | string;
}

export type NotificationKind = "opened" | "approval_required" | "executed" | "failed" | "resolved" | "digest";

export interface FeedItem {
  eventId: string;
  occurredAt: string;
  incidentId: string | null;
  kind: NotificationKind;
  severity: "critical" | "warning" | "info";
  service: string;
  title: string;
  message: string;
  url: string;
}

export interface Me {
  username: string;
  roles: string[];
}
