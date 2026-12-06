import { useCallback, useEffect, useLayoutEffect, useRef, useState } from "react";
import type { FocusEvent, PointerEvent, RefObject } from "react";
import { api, Unauthorized } from "./api";
import { CATEGORY_LABELS, dateTime } from "./format";
import type { Bucket, Report } from "./types";

const PRESETS = [7, 30, 90] as const;

const OUTCOME_LABELS: Record<string, string> = {
  EXECUTED: "Executed",
  APPROVED: "Approved, executing",
  PENDING: "Awaiting approval",
  REJECTED: "Rejected by responder",
  INVALID: "Blocked by policy",
  FAILED: "Execution failed",
  NO_PROPOSAL: "No proposal",
};

export function secs(s: number | null | undefined): string {
  if (s == null) return "–";
  if (s < 60) return `${Math.round(s)}s`;
  if (s < 3600) return `${Math.round(s / 60)}m`;
  if (s < 86400) return `${(s / 3600).toFixed(1)}h`;
  return `${(s / 86400).toFixed(1)}d`;
}

const pct = (r: number | null | undefined) => (r == null ? "–" : `${Math.round(r * 100)}%`);
const num = (n: number) => n.toLocaleString();

// ---------------------------------------------------------------- tooltip

interface Tip {
  x: number;
  y: number;
  value: string;
  label: string;
  extra?: string;
}

function Tooltip({ tip }: { tip: Tip | null }) {
  if (!tip) return null;
  return (
    <div className="viz-tip" style={{ left: tip.x, top: tip.y }} role="status">
      <strong>{tip.value}</strong>
      <span>{tip.label}</span>
      {tip.extra && <span>{tip.extra}</span>}
    </div>
  );
}

function tipAt(e: { clientX: number; clientY: number } | DOMRect, t: Omit<Tip, "x" | "y">): Tip {
  if ("clientX" in e) return { x: e.clientX + 14, y: e.clientY + 14, ...t };
  return { x: e.left + e.width / 2, y: e.top - 8, ...t };
}

// ---------------------------------------------------------------- per-day columns

function useWidth<T extends HTMLElement>(): [RefObject<T>, number] {
  const ref = useRef<T>(null);
  const [width, setWidth] = useState(640);
  useLayoutEffect(() => {
    if (!ref.current) return;
    const ro = new ResizeObserver(([entry]) => setWidth(Math.max(280, Math.floor(entry.contentRect.width))));
    ro.observe(ref.current);
    return () => ro.disconnect();
  }, []);
  return [ref, width];
}

/** Every UTC day in the window, zero-filled (the query only returns days that had incidents). */
function fillDays(report: Report): Bucket[] {
  const byKey = new Map(report.perDay.map((b) => [b.key, b]));
  const out: Bucket[] = [];
  const end = new Date(new Date(report.to).getTime() - 1);
  for (let d = new Date(report.from.slice(0, 10) + "T00:00:00Z"); d <= end; d = new Date(d.getTime() + 86400000)) {
    const key = d.toISOString().slice(0, 10);
    out.push(byKey.get(key) ?? { key, count: 0, mttrP50: null });
  }
  return out;
}

function niceMax(max: number): { top: number; step: number } {
  if (max <= 4) return { top: Math.max(1, max), step: 1 };
  const raw = max / 4;
  const mag = 10 ** Math.floor(Math.log10(raw));
  const step = [1, 2, 2.5, 5, 10].map((m) => m * mag).find((s) => s >= raw) ?? 10 * mag;
  return { top: Math.ceil(max / step) * step, step };
}

const dayLabel = (key: string) =>
  new Date(key + "T00:00:00Z").toLocaleDateString([], { month: "short", day: "numeric", timeZone: "UTC" });

function PerDayChart({ report, onTip }: { report: Report; onTip: (t: Tip | null) => void }) {
  const [ref, width] = useWidth<HTMLDivElement>();
  const days = fillDays(report);
  const [hover, setHover] = useState<number | null>(null);
  const m = { top: 18, right: 8, bottom: 26, left: 40 };
  const height = 220;
  const plotW = width - m.left - m.right;
  const plotH = height - m.top - m.bottom;
  const max = Math.max(0, ...days.map((d) => d.count));
  const { top, step } = niceMax(max);
  const band = plotW / Math.max(1, days.length);
  const barW = Math.max(2, Math.min(24, band - 2)); // 2px surface gap between neighbours
  const y = (v: number) => m.top + plotH - (v / top) * plotH;
  const ticks: number[] = [];
  for (let v = 0; v <= top + 1e-9; v += step) ticks.push(v);
  const labelEvery = Math.ceil(days.length / Math.max(2, Math.floor(plotW / 64)));
  const peak = days.reduce((best, d, i) => (d.count > (days[best]?.count ?? -1) ? i : best), 0);

  const show = (i: number, e: PointerEvent | FocusEvent) => {
    const d = days[i];
    setHover(i);
    const at = "clientX" in e ? e : (e.currentTarget as Element).getBoundingClientRect();
    onTip(tipAt(at, {
      value: `${num(d.count)} incident${d.count === 1 ? "" : "s"}`,
      label: dayLabel(d.key),
      extra: d.mttrP50 != null ? `median time to resolve ${secs(d.mttrP50)}` : undefined,
    }));
  };
  const hide = () => {
    setHover(null);
    onTip(null);
  };

  return (
    <div ref={ref} className="viz-plot">
      <svg width={width} height={height} role="img" aria-label={`Incidents per day, last ${report.days} days, peak ${max}`}>
        {ticks.map((v) => (
          <g key={v}>
            <line x1={m.left} x2={width - m.right} y1={y(v)} y2={y(v)} className={v === 0 ? "viz-axis" : "viz-grid"} />
            <text x={m.left - 8} y={y(v)} dy="0.32em" textAnchor="end" className="viz-tick">
              {num(v)}
            </text>
          </g>
        ))}
        {days.map((d, i) => {
          const cx = m.left + band * i + band / 2;
          const h = (d.count / top) * plotH;
          const r = Math.min(4, barW / 2, h);
          const x0 = cx - barW / 2;
          const y0 = m.top + plotH;
          return (
            <g key={d.key}>
              {d.count > 0 && (
                <path
                  className={`viz-bar${hover === i ? " hover" : ""}`}
                  d={`M${x0},${y0} V${y0 - h + r} Q${x0},${y0 - h} ${x0 + r},${y0 - h} H${x0 + barW - r} Q${x0 + barW},${y0 - h} ${x0 + barW},${y0 - h + r} V${y0} Z`}
                />
              )}
              {i % labelEvery === 0 && (
                <text x={cx} y={height - 8} textAnchor="middle" className="viz-tick">
                  {dayLabel(d.key)}
                </text>
              )}
              {/* hit target: the whole day band, not just the painted column */}
              <rect
                x={m.left + band * i}
                y={m.top}
                width={band}
                height={plotH}
                fill="transparent"
                tabIndex={0}
                aria-label={`${dayLabel(d.key)}: ${d.count} incidents`}
                onPointerMove={(e) => show(i, e)}
                onPointerLeave={hide}
                onFocus={(e) => show(i, e)}
                onBlur={hide}
              />
            </g>
          );
        })}
        {max > 0 && (
          <text x={m.left + band * peak + band / 2} y={y(days[peak].count) - 6} textAnchor="middle" className="viz-label">
            {num(days[peak].count)}
          </text>
        )}
      </svg>
    </div>
  );
}

// ---------------------------------------------------------------- horizontal bars

function Bars({
  buckets,
  label,
  onTip,
}: {
  buckets: Bucket[];
  label: (key: string) => string;
  onTip: (t: Tip | null) => void;
}) {
  const total = buckets.reduce((s, b) => s + b.count, 0);
  const max = Math.max(1, ...buckets.map((b) => b.count));
  if (!buckets.length) return <p className="muted small">No incidents in this window.</p>;
  return (
    <ul className="hbars">
      {buckets.map((b) => {
        const tip = (e: PointerEvent | FocusEvent) =>
          onTip(tipAt("clientX" in e ? e : (e.currentTarget as Element).getBoundingClientRect(), {
            value: `${num(b.count)} (${pct(total ? b.count / total : null)})`,
            label: label(b.key),
            extra: b.mttrP50 != null ? `median time to resolve ${secs(b.mttrP50)}` : undefined,
          }));
        return (
          <li
            key={b.key}
            tabIndex={0}
            aria-label={`${label(b.key)}: ${b.count}`}
            onPointerMove={tip}
            onFocus={tip}
            onPointerLeave={() => onTip(null)}
            onBlur={() => onTip(null)}
          >
            <span className="hbar-name">{label(b.key)}</span>
            <span className="hbar-track">
              <span className="hbar" style={{ width: `${(b.count / max) * 100}%` }} />
              <span className="hbar-value">{num(b.count)}</span>
            </span>
          </li>
        );
      })}
    </ul>
  );
}

function TableView({ rows, keyLabel, label }: { rows: Bucket[]; keyLabel: string; label: (k: string) => string }) {
  return (
    <details className="table-view">
      <summary>Table view</summary>
      <table>
        <thead>
          <tr>
            <th>{keyLabel}</th>
            <th className="num">Incidents</th>
            <th className="num">Median time to resolve</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((r) => (
            <tr key={r.key}>
              <td>{label(r.key)}</td>
              <td className="num">{num(r.count)}</td>
              <td className="num">{secs(r.mttrP50)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </details>
  );
}

// ---------------------------------------------------------------- page

function Tile({ label, value, sub }: { label: string; value: string; sub?: string }) {
  return (
    <div className="tile">
      <div className="tile-label">{label}</div>
      <div className="tile-value">{value}</div>
      {sub && <div className="tile-sub">{sub}</div>}
    </div>
  );
}

export function Reports({ canSendDigest, onUnauthorized }: { canSendDigest: boolean; onUnauthorized: () => void }) {
  const [days, setDays] = useState<number>(30);
  const [report, setReport] = useState<Report | null>(null);
  const [cache, setCache] = useState<string>("");
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [tip, setTip] = useState<Tip | null>(null);

  const load = useCallback(
    (refresh: boolean) => {
      setLoading(true);
      api
        .report(days, refresh)
        .then((r) => {
          setReport(r.report);
          setCache(r.cache);
          setError(null);
        })
        .catch((e) => (e instanceof Unauthorized ? onUnauthorized() : setError(String(e.message ?? e))))
        .finally(() => setLoading(false));
    },
    [days, onUnauthorized],
  );

  useEffect(() => load(false), [load]);

  const digest = () => {
    setNotice(null);
    api
      .sendDigest()
      .then((r) =>
        setNotice(r.status === "queued" ? "Digest queued via RabbitMQ. It lands in Mailpit (localhost:8025)." : "Digest skipped."),
      )
      .catch((e) => setError(String(e.message ?? e)));
  };

  const categoryLabel = (k: string) => (!k || k === "not analysed" ? "Not analysed" : CATEGORY_LABELS[k] ?? k);
  const outcomeLabel = (k: string) => OUTCOME_LABELS[k] ?? k;
  const serviceLabel = (k: string) => k;

  return (
    <section className="reports">
      <div className="filters">
        <div className="segmented" role="group" aria-label="Time range">
          {PRESETS.map((p) => (
            <button key={p} className={p === days ? "on" : ""} aria-pressed={p === days} onClick={() => setDays(p)}>
              Last {p} days
            </button>
          ))}
        </div>
        <div className="filters-right">
          {report && (
            <span className="cache small" title="Reports are cached in Redis (cache-aside, short TTL)">
              <span className={`cache-dot ${cache === "HIT" ? "hit" : "miss"}`} aria-hidden />
              {cache === "HIT" ? "Redis cache hit" : `Computed in ${report.computeMillis} ms`} · {dateTime(report.generatedAt)}
            </span>
          )}
          <button onClick={() => load(true)} disabled={loading}>
            Recompute
          </button>
          <a className="button" href={api.csvUrl(days)} download>
            Export CSV
          </a>
          {canSendDigest && (
            <button className="primary" onClick={digest}>
              Send digest now
            </button>
          )}
        </div>
      </div>
      {error && <div className="banner error">{error}</div>}
      {notice && <div className="banner info">{notice}</div>}

      {report && (
        <div className={loading ? "reports-body stale" : "reports-body"}>
          <div className="tiles">
            <Tile
              label="Incidents"
              value={num(report.totals.incidents)}
              sub={`${num(report.totals.resolved)} resolved · ${num(report.totals.active)} active`}
            />
            <Tile label="Median time to resolve" value={secs(report.durations.mttrP50)} sub={`p90 ${secs(report.durations.mttrP90)}`} />
            <Tile label="Median time to AI proposal" value={secs(report.durations.toProposalP50)} sub="from incident opened" />
            <Tile label="Median time to human decision" value={secs(report.durations.toDecisionP50)} sub="from proposal" />
            <Tile label="Proposals approved" value={pct(report.ai.approvalRate)} sub="of proposals decided" />
            <Tile
              label="Verified fixes"
              value={pct(report.ai.verifiedFixRate)}
              sub={`recovered ≤5 min · LLM analyses ${pct(report.ai.llmShare)}`}
            />
          </div>

          <div className="card">
            <h2>Incidents per day</h2>
            <PerDayChart report={report} onTip={setTip} />
            <TableView rows={fillDays(report)} keyLabel="Day (UTC)" label={dayLabel} />
          </div>

          <div className="report-grid">
            <div className="card">
              <h2>By service</h2>
              <Bars buckets={report.byService} label={serviceLabel} onTip={setTip} />
              <TableView rows={report.byService} keyLabel="Service" label={serviceLabel} />
            </div>
            <div className="card">
              <h2>By root-cause category</h2>
              <Bars buckets={report.byCategory} label={categoryLabel} onTip={setTip} />
              <TableView rows={report.byCategory} keyLabel="Category" label={categoryLabel} />
            </div>
            <div className="card">
              <h2>Remediation outcome</h2>
              <Bars buckets={report.outcomes} label={outcomeLabel} onTip={setTip} />
              <TableView rows={report.outcomes} keyLabel="Outcome" label={outcomeLabel} />
            </div>
          </div>
          <p className="muted small">
            Window {dateTime(report.from)} – {dateTime(report.to)} (UTC days). Tokens used by the LLM: {num(report.ai.tokens)}.
          </p>
        </div>
      )}
      <Tooltip tip={tip} />
    </section>
  );
}
