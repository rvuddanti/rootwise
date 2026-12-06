import { useCallback, useEffect, useMemo, useState } from "react";
import { api, subscribe, Unauthorized } from "./api";
import type { AgentStep, Evidence, IncidentView, Proposal } from "./types";
import { CATEGORY_LABELS, STEP_LABELS, dateTime, duration, seconds, time } from "./format";
import { Lifecycle, StatusBadge } from "./StatusBadge";
import { Markdown } from "./Markdown";

interface Props {
  id: string;
  canApprove: boolean;
  onUnauthorized: () => void;
}

export function IncidentDetail({ id, canApprove, onUnauthorized }: Props) {
  const [view, setView] = useState<IncidentView | null>(null);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(() => {
    api.incident(id)
      .then((v) => {
        setView(v);
        setError(null);
      })
      .catch((e) => (e instanceof Unauthorized ? onUnauthorized() : setError(String(e.message ?? e))));
  }, [id, onUnauthorized]);

  useEffect(() => {
    load();
    return subscribe(`/api/incidents/${id}/stream`, load);
  }, [id, load]);

  if (error) return <section className="detail"><div className="banner error">{error}</div></section>;
  if (!view) return <section className="detail"><p className="muted">Loading…</p></section>;

  const { incident, analysis } = view;
  return (
    <section className="detail">
      <div className="detail-head">
        <div>
          <h1>{incident.title}</h1>
          <div className="muted">
            {incident.primaryService} · opened {dateTime(incident.openedAt)} · {duration(incident.openedAt, incident.resolvedAt)}
            {incident.resolvedAt ? " total" : " so far"}
          </div>
        </div>
        <StatusBadge status={incident.status} />
      </div>
      <Lifecycle status={incident.status} />

      <div className="grid">
        <div className="col">
          <Remediation view={view} canApprove={canApprove} onChange={load} />
          <Hypotheses view={view} />
          {view.postmortem && (
            <div className="card">
              <h2>Postmortem draft</h2>
              <Markdown source={view.postmortem} />
            </div>
          )}
        </div>
        <div className="col side">
          <Activity steps={view.steps} />
          {analysis && (
            <div className="card small">
              <h2>Analysis</h2>
              <dl className="meta">
                <dt>Mode</dt>
                <dd>{analysis.mode === "llm" ? `LLM (${analysis.model})` : "Rule-based (no AI)"}</dd>
                <dt>Tokens</dt>
                <dd>{analysis.promptTokens + analysis.completionTokens} ({analysis.promptTokens} in / {analysis.completionTokens} out)</dd>
                <dt>Cost</dt>
                <dd>$0.00 (local model)</dd>
                <dt>Time to hypothesis</dt>
                <dd>{seconds(analysis.durationMs)}</dd>
              </dl>
            </div>
          )}
          <Alerts view={view} />
        </div>
      </div>
    </section>
  );
}

function Activity({ steps }: { steps: AgentStep[] }) {
  const latest = useMemo(() => {
    const byStep = new Map<string, AgentStep>();
    for (const s of steps) byStep.set(s.step, s);
    return [...byStep.values()];
  }, [steps]);
  return (
    <div className="card">
      <h2>Agent activity</h2>
      {latest.length === 0 && <p className="muted small">Waiting for ai-service to pick up the incident…</p>}
      <ol className="steps">
        {latest.map((s) => (
          <li key={s.step} className={`step ${s.status}`}>
            <div className="row">
              <strong>{STEP_LABELS[s.step] ?? s.step}</strong>
              <span className="muted small">
                {s.status === "started" ? "running…" : `${time(s.recordedAt)} · ${seconds(s.durationMs)}`}
              </span>
            </div>
            <div className="small">{s.summary}</div>
          </li>
        ))}
      </ol>
    </div>
  );
}

function Hypotheses({ view }: { view: IncidentView }) {
  const [open, setOpen] = useState<string | null>(null);
  const evidence = useMemo(() => new Map((view.analysis?.evidence ?? []).map((e) => [e.id, e])), [view.analysis]);
  if (!view.analysis) {
    return (
      <div className="card">
        <h2>Root-cause hypotheses</h2>
        <p className="muted small">Collecting evidence…</p>
      </div>
    );
  }
  return (
    <div className="card">
      <h2>Root-cause hypotheses</h2>
      {view.analysis.hypotheses.length === 0 && <p className="muted">No hypothesis was supported by the evidence.</p>}
      {view.analysis.hypotheses.map((h, i) => (
        <div className={`hypothesis ${i === 0 ? "top" : ""}`} key={i}>
          <div className="row">
            <strong>
              {i + 1}. {h.title}
            </strong>
            <span className="chip">{CATEGORY_LABELS[h.category] ?? h.category}</span>
          </div>
          <div className="confidence" title={`confidence ${Math.round(h.confidence * 100)}%`}>
            <span style={{ width: `${Math.round(h.confidence * 100)}%` }} />
          </div>
          <p className="small">{h.reasoning}</p>
          <div className="evidence-chips">
            {h.evidence.map((id) => (
              <button key={id} className={`chip ev ${open === id ? "on" : ""}`} onClick={() => setOpen(open === id ? null : id)}>
                {id} · {evidence.get(id)?.kind ?? "?"}
              </button>
            ))}
          </div>
          {open && h.evidence.includes(open) && <EvidenceItem item={evidence.get(open)} />}
        </div>
      ))}
      <details>
        <summary className="small">All evidence ({view.analysis.evidence.length})</summary>
        {view.analysis.evidence.map((e) => (
          <EvidenceItem key={e.id} item={e} />
        ))}
      </details>
    </div>
  );
}

function EvidenceItem({ item }: { item: Evidence | undefined }) {
  if (!item) return null;
  return (
    <div className="evidence">
      <span className="chip">{item.id}</span> <span className="muted small">{item.kind}{item.service ? ` · ${item.service}` : ""}</span>
      <div className="mono small">{item.text}</div>
    </div>
  );
}

function describe(p: Proposal): string {
  if (p.action === "ROLLBACK") return `Roll back ${p.targetService} to ${p.parameter}`;
  if (p.action === "RESTART") return `Restart ${p.targetService}`;
  return `Enable flag ${p.parameter} on ${p.targetService}`;
}

function Remediation({ view, canApprove, onChange }: { view: IncidentView; canApprove: boolean; onChange: () => void }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  if (view.proposals.length === 0) return null;

  const act = async (fn: () => Promise<unknown>) => {
    setBusy(true);
    setError(null);
    try {
      await fn();
      onChange();
    } catch (e) {
      setError(String((e as Error).message ?? e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="card remediation">
      <h2>Proposed remediation</h2>
      {view.proposals.map((p) => (
        <div key={p.id} className={`proposal ${p.status.toLowerCase()}`}>
          <div className="row">
            <strong>{describe(p)}</strong>
            <span className={`badge proposal-${p.status.toLowerCase()}`}>{p.status}</span>
          </div>
          <p className="small">{p.rationale}</p>
          {p.statusReason && <p className="small muted">Reason: {p.statusReason}</p>}
          {p.decidedBy && p.status !== "INVALID" && (
            <p className="small muted">
              {p.status === "REJECTED" ? "Rejected" : "Approved"} by {p.decidedBy} at {time(p.decidedAt)}
            </p>
          )}
          {p.status === "PENDING" &&
            (canApprove ? (
              <div className="actions">
                <button className="primary" disabled={busy} onClick={() => act(() => api.approve(view.incident.id, p.id))}>
                  Approve &amp; execute
                </button>
                <button disabled={busy} onClick={() => act(() => api.reject(view.incident.id, p.id, "Rejected by responder"))}>
                  Reject
                </button>
              </div>
            ) : (
              <p className="small muted">Only a responder can approve this action.</p>
            ))}
        </div>
      ))}
      {error && <div className="banner error">{error}</div>}
      <p className="small muted">Rootwise never changes production without a human approval.</p>
    </div>
  );
}

function Alerts({ view }: { view: IncidentView }) {
  return (
    <div className="card small">
      <h2>Alerts</h2>
      <table>
        <tbody>
          {view.alerts.map((a) => (
            <tr key={a.fingerprint}>
              <td>
                <span className={`dot ${a.status === "FIRING" ? "firing" : "ok"}`} /> {a.alertname}
              </td>
              <td>{a.service}</td>
              <td className="muted">{time(a.startsAt)}{a.endsAt ? ` → ${time(a.endsAt)}` : ""}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
