import json
import os
from pathlib import Path

import jsonschema
import pytest

from rootwise_notify.application.render import html_body, subject, text_body
from rootwise_notify.domain import InvalidMessage, parse

CONTRACTS = Path(os.environ.get("CONTRACTS_DIR") or Path(__file__).resolve().parents[3] / "contracts")
SAMPLE = CONTRACTS / "samples" / "notification-requested.json"
SCHEMA = CONTRACTS / "events" / "notification-requested.schema.json"


def sample() -> dict:
    return json.loads(SAMPLE.read_text(encoding="utf-8"))


def test_sample_matches_the_contract_and_parses():
    jsonschema.validate(sample(), json.loads(SCHEMA.read_text(encoding="utf-8")))
    n = parse(json.dumps(sample()).encode())
    assert n.routing_key == "approval_required.critical.payment"
    assert n.facts["proposedAction"] == "ROLLBACK payment 2.3.0"


@pytest.mark.parametrize("mutate", [
    lambda e: e.update(type="IncidentOpened"),
    lambda e: e["payload"].update(kind="paged"),
    lambda e: e["payload"].update(service="Payment Service"),
    lambda e: e["payload"].pop("title"),
    lambda e: e.pop("eventId"),
])
def test_malformed_messages_are_poison(mutate):
    env = sample()
    mutate(env)
    with pytest.raises(InvalidMessage):
        parse(json.dumps(env))


def test_garbage_is_poison():
    with pytest.raises(InvalidMessage):
        parse(b"\xff not json")
    with pytest.raises(InvalidMessage):
        parse(b"[1, 2]")


def test_rendering_escapes_untrusted_text_and_blocks_header_injection():
    env = sample()
    env["payload"]["title"] = "Bad <script>alert(1)</script>\r\nBcc: attacker@example.com"
    env["payload"]["url"] = "javascript:alert(1)"
    env["payload"]["facts"] = {"log": "<img src=x onerror=alert(1)>", "skipped": None}
    n = parse(json.dumps(env))
    assert "\n" not in subject(n) and "\r" not in subject(n)
    assert subject(n).startswith("[Rootwise][CRITICAL] ")
    body = html_body(n)
    assert "<script>" not in body and "<img" not in body
    assert "javascript:" not in body
    assert "skipped" not in text_body(n)
