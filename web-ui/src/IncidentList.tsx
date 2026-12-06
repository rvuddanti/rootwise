import type { Incident } from "./types";
import { dateTime, duration } from "./format";
import { StatusBadge } from "./StatusBadge";

export function IncidentList({ incidents, selected }: { incidents: Incident[]; selected: string | null }) {
  return (
    <nav className="list" aria-label="Incidents">
      <h2>Incidents</h2>
      {incidents.length === 0 && <p className="muted small">Nothing has broken yet.</p>}
      <ul>
        {incidents.map((i) => (
          <li key={i.id}>
            <a href={`#/incidents/${i.id}`} className={i.id === selected ? "active" : undefined}>
              <div className="row">
                <StatusBadge status={i.status} />
                <span className="muted small">{dateTime(i.openedAt)}</span>
              </div>
              <div className="title">{i.title}</div>
              <div className="muted small">
                {i.primaryService} · {duration(i.openedAt, i.resolvedAt)}
              </div>
            </a>
          </li>
        ))}
      </ul>
    </nav>
  );
}
