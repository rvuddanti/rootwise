"""SMTP email channel. Locally it delivers to Mailpit (web inbox at http://localhost:8025)."""
from __future__ import annotations

import smtplib
from email.message import EmailMessage
from email.utils import make_msgid

from rootwise_notify.application import render
from rootwise_notify.domain import Notification


class EmailChannel:
    name = "email"

    def __init__(self, host: str, port: int, sender: str, recipient: str, timeout_s: float = 10):
        self.host, self.port, self.sender, self.recipient, self.timeout_s = host, port, sender, recipient, timeout_s

    def build(self, n: Notification) -> EmailMessage:
        msg = EmailMessage()
        msg["Subject"] = render.subject(n)
        msg["From"] = self.sender
        msg["To"] = self.recipient
        msg["Message-ID"] = make_msgid(idstring=n.event_id, domain="rootwise.local")
        msg["X-Rootwise-Event"] = n.event_id
        msg["X-Rootwise-Kind"] = n.kind
        if n.incident_id:
            # Thread every email about one incident together in mail clients.
            msg["References"] = f"<incident-{n.incident_id}@rootwise.local>"
        msg.set_content(render.text_body(n))
        msg.add_alternative(render.html_body(n), subtype="html")
        return msg

    def send(self, n: Notification) -> None:
        with smtplib.SMTP(self.host, self.port, timeout=self.timeout_s) as smtp:
            smtp.send_message(self.build(n))
