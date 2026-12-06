import { useCallback, useEffect, useState } from "react";
import { api, subscribe, Unauthorized } from "./api";
import type { Incident, Me } from "./types";
import { Login } from "./Login";
import { IncidentList } from "./IncidentList";
import { IncidentDetail } from "./IncidentDetail";
import { NotificationBell } from "./NotificationBell";
import { Reports } from "./Reports";

type View = "incidents" | "reports";

function viewFromHash(): View {
  return window.location.hash.startsWith("#/reports") ? "reports" : "incidents";
}

function selectedFromHash(): string | null {
  const m = /^#\/incidents\/([0-9a-f-]{36})$/.exec(window.location.hash);
  return m ? m[1] : null;
}

export default function App() {
  const [me, setMe] = useState<Me | null>(null);
  const [checked, setChecked] = useState(false);
  const [incidents, setIncidents] = useState<Incident[]>([]);
  const [view, setView] = useState<View>(viewFromHash());
  const [selected, setSelected] = useState<string | null>(selectedFromHash());
  const [error, setError] = useState<string | null>(null);
  const [changes, setChanges] = useState(0);

  useEffect(() => {
    api.me().then(setMe).catch(() => setMe(null)).finally(() => setChecked(true));
  }, []);

  const signedOut = useCallback(() => setMe(null), []);

  const loadIncidents = useCallback(() => {
    api.incidents()
      .then((list) => {
        setIncidents(list);
        setError(null);
      })
      .catch((e) => (e instanceof Unauthorized ? setMe(null) : setError(String(e.message ?? e))));
  }, []);

  useEffect(() => {
    if (!me) return;
    loadIncidents();
    const unsubscribe = subscribe("/api/stream", () => {
      loadIncidents();
      setChanges((c) => c + 1);
    });
    const timer = window.setInterval(loadIncidents, 15000);
    return () => {
      unsubscribe();
      window.clearInterval(timer);
    };
  }, [me, loadIncidents]);

  useEffect(() => {
    const onHash = () => {
      setView(viewFromHash());
      setSelected(selectedFromHash());
    };
    window.addEventListener("hashchange", onHash);
    return () => window.removeEventListener("hashchange", onHash);
  }, []);

  useEffect(() => {
    if (view === "incidents" && !selected && incidents.length) window.location.hash = `#/incidents/${incidents[0].id}`;
  }, [view, selected, incidents]);

  if (!checked) return null;
  if (!me) return <Login onLogin={setMe} />;

  const canApprove = me.roles.includes("RESPONDER");
  return (
    <div className="app">
      <header className="topbar">
        <div className="topbar-left">
          <div className="brand">
            <span className="logo" aria-hidden>◆</span> Rootwise <span className="muted">AI incident response</span>
          </div>
          <nav className="tabs">
            <a href={selected ? `#/incidents/${selected}` : "#/"} className={view === "incidents" ? "on" : ""}>
              Incidents
            </a>
            <a href="#/reports" className={view === "reports" ? "on" : ""}>
              Reports
            </a>
          </nav>
        </div>
        <div className="user">
          <NotificationBell refreshKey={changes} />
          <span>
            {me.username} · {canApprove ? "responder" : "viewer"}
          </span>
          <button className="link" onClick={() => api.logout().finally(() => setMe(null))}>
            Sign out
          </button>
        </div>
      </header>
      {error && <div className="banner error">{error}</div>}
      {view === "reports" ? (
        <main className="page">
          <Reports canSendDigest={canApprove} onUnauthorized={signedOut} />
        </main>
      ) : (
        <main className="layout">
          <IncidentList incidents={incidents} selected={selected} />
          {selected ? (
            <IncidentDetail key={selected} id={selected} canApprove={canApprove} onUnauthorized={signedOut} />
          ) : (
            <section className="detail empty">
              <h2>No incidents yet</h2>
              <p className="muted">
                Inject a fault to see Rootwise at work: <code>./scripts/chaos.sh bad-deploy</code>
              </p>
            </section>
          )}
        </main>
      )}
    </div>
  );
}
