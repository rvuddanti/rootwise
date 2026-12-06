import { useCallback, useEffect, useRef, useState } from "react";
import { api } from "./api";
import { dateTime } from "./format";
import type { FeedItem } from "./types";

const SEEN_KEY = "rootwise.notifications.seen";

const KIND_LABELS: Record<string, string> = {
  opened: "Incident opened",
  approval_required: "Approval required",
  executed: "Remediation executed",
  failed: "Remediation failed",
  resolved: "Resolved",
  digest: "Digest",
};

const SEVERITY_ICON: Record<string, string> = { critical: "▲", warning: "●", info: "○" };

/** Only same-origin hash links are followed; the feed's url field is never used as an href. */
function hrefFor(item: FeedItem): string {
  if (item.incidentId && /^[0-9a-f-]{36}$/.test(item.incidentId)) return `#/incidents/${item.incidentId}`;
  return item.kind === "digest" ? "#/reports" : "#/";
}

/**
 * In-app feed written by notification-service (RabbitMQ consumer) into a capped Redis list.
 * Refreshes when incidents change (SSE signal from the parent) and every 20 s.
 */
export function NotificationBell({ refreshKey }: { refreshKey: number }) {
  const [items, setItems] = useState<FeedItem[]>([]);
  const [open, setOpen] = useState(false);
  const [seen, setSeen] = useState<string>(() => localStorage.getItem(SEEN_KEY) ?? "");
  const [failed, setFailed] = useState(false);
  const root = useRef<HTMLDivElement>(null);

  const load = useCallback(() => {
    api
      .notifications(30)
      .then((r) => {
        setItems(r.items);
        setFailed(false);
      })
      .catch(() => setFailed(true));
  }, []);

  useEffect(() => {
    // Delivery is asynchronous (outbox -> RabbitMQ -> consumer), so look again shortly after a change.
    load();
    const soon = window.setTimeout(load, 2500);
    return () => window.clearTimeout(soon);
  }, [load, refreshKey]);

  useEffect(() => {
    const timer = window.setInterval(load, 20000);
    return () => window.clearInterval(timer);
  }, [load]);

  useEffect(() => {
    if (!open) return;
    const close = (e: MouseEvent | KeyboardEvent) => {
      if (e instanceof KeyboardEvent ? e.key === "Escape" : !root.current?.contains(e.target as Node)) setOpen(false);
    };
    document.addEventListener("mousedown", close);
    document.addEventListener("keydown", close);
    return () => {
      document.removeEventListener("mousedown", close);
      document.removeEventListener("keydown", close);
    };
  }, [open]);

  const unread = items.filter((i) => i.occurredAt > seen).length;

  const toggle = () => {
    if (!open && items.length) {
      const newest = items.reduce((m, i) => (i.occurredAt > m ? i.occurredAt : m), seen);
      localStorage.setItem(SEEN_KEY, newest);
      // Highlight stays for this opening; the badge clears.
      window.setTimeout(() => setSeen(newest), 0);
    }
    setOpen(!open);
  };

  return (
    <div className="bell" ref={root}>
      <button
        className="bell-button"
        onClick={toggle}
        aria-haspopup="true"
        aria-expanded={open}
        aria-label={`Notifications${unread ? `, ${unread} unread` : ""}`}
      >
        <svg width="16" height="16" viewBox="0 0 24 24" aria-hidden fill="none" stroke="currentColor" strokeWidth="2">
          <path d="M18 8a6 6 0 1 0-12 0c0 7-3 9-3 9h18s-3-2-3-9" />
          <path d="M13.7 21a2 2 0 0 1-3.4 0" />
        </svg>
        {unread > 0 && <span className="bell-count">{unread > 9 ? "9+" : unread}</span>}
      </button>
      {open && (
        <div className="bell-panel" role="dialog" aria-label="Notifications">
          <div className="bell-head">
            <strong>Notifications</strong>
            <span className="muted small">via RabbitMQ → Redis</span>
          </div>
          {failed && <p className="muted small bell-empty">Notification service unavailable.</p>}
          {!failed && !items.length && <p className="muted small bell-empty">Nothing yet.</p>}
          <ul>
            {items.map((i) => (
              <li key={i.eventId}>
                <a href={hrefFor(i)} onClick={() => setOpen(false)}>
                  <span className={`sev sev-${i.severity}`}>
                    <span aria-hidden>{SEVERITY_ICON[i.severity] ?? "●"}</span> {i.severity}
                  </span>
                  <span className="bell-kind">{KIND_LABELS[i.kind] ?? i.kind}</span>
                  <span className="bell-title">{i.title}</span>
                  <span className="muted small">
                    {i.service} · {dateTime(i.occurredAt)}
                  </span>
                </a>
              </li>
            ))}
          </ul>
        </div>
      )}
    </div>
  );
}
