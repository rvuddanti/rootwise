"""Renders notifications for people. Titles, messages and facts can contain text that an
LLM derived from attacker-influenced logs, so the HTML part escapes everything."""
from __future__ import annotations

import html

from rootwise_notify.domain import Notification

LABELS = {"opened": "Incident opened", "approval_required": "Approval required", "executed": "Remediation executed",
          "failed": "Remediation failed", "resolved": "Resolved", "digest": "Daily digest"}


def subject(n: Notification) -> str:
    title = " ".join(n.title.split())[:180]  # no header injection via newlines
    return f"[Rootwise][{n.severity.upper()}] {title}"


def text_body(n: Notification) -> str:
    lines = [n.message, ""]
    lines += [f"{k}: {v}" for k, v in n.facts.items() if v is not None]
    lines += ["", f"Open in Rootwise: {n.url}", "", f"Event {n.event_id} - {LABELS.get(n.kind, n.kind)} - {n.service}"]
    return "\n".join(lines)


def html_body(n: Notification) -> str:
    e = html.escape
    color = {"critical": "#b42318", "warning": "#b54708", "info": "#175cd3"}.get(n.severity, "#475467")
    rows = "".join(f"<tr><td style='padding:2px 12px 2px 0;color:#475467'>{e(str(k))}</td><td>{e(str(v))}</td></tr>"
                   for k, v in n.facts.items() if v is not None)
    url = n.url if n.url.startswith(("http://", "https://")) else "#"
    return (f"<div style='font-family:system-ui,sans-serif;font-size:14px;color:#101828'>"
            f"<div style='color:{color};font-weight:600;text-transform:uppercase;font-size:12px'>"
            f"{e(LABELS.get(n.kind, n.kind))} &middot; {e(n.severity)} &middot; {e(n.service)}</div>"
            f"<h2 style='margin:6px 0 10px;font-size:18px'>{e(n.title)}</h2>"
            f"<p>{e(n.message)}</p><table style='border-collapse:collapse;margin:8px 0 14px'>{rows}</table>"
            f"<a href='{e(url)}' style='background:#101828;color:#fff;padding:8px 14px;border-radius:6px;"
            f"text-decoration:none'>Open in Rootwise</a>"
            f"<p style='color:#98a2b3;font-size:12px;margin-top:18px'>Event {e(n.event_id)}</p></div>")
