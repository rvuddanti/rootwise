import dataclasses

import pytest

from rootwise_notify.adapters.memory import MemoryLedger, RecordingChannel
from rootwise_notify.application.deliver import DeliverNotification, Outcome
from rootwise_notify.domain import Notification


def note(kind="approval_required", event_id="e1", service="payment", severity="critical") -> Notification:
    return Notification(event_id=event_id, occurred_at="2026-01-01T10:00:00Z", incident_id="i1", kind=kind,
                        severity=severity, service=service, title="t", message="m", url="http://x/#/incidents/i1")


def make(failures=0):
    email = RecordingChannel("email", failures)
    deliver = DeliverNotification({"email": email}, MemoryLedger(), throttle_s=300, dedup_ttl_s=3600)
    return deliver, email


def test_sends_once_even_when_redelivered():
    deliver, email = make()
    assert deliver("email", note()) is Outcome.SENT
    assert deliver("email", note()) is Outcome.DUPLICATE  # at-least-once redelivery
    assert len(email.delivered) == 1


def test_failed_send_is_not_marked_and_can_be_retried():
    deliver, email = make(failures=1)
    with pytest.raises(ConnectionError):
        deliver("email", note())
    assert deliver("email", note()) is Outcome.SENT
    assert len(email.delivered) == 1


def test_opened_is_throttled_per_service_but_other_kinds_are_not():
    deliver, email = make()
    assert deliver("email", note("opened", "o1")) is Outcome.SENT
    assert deliver("email", note("opened", "o2")) is Outcome.THROTTLED  # flapping alert
    assert deliver("email", note("opened", "o3", service="checkout")) is Outcome.SENT
    assert deliver("email", note("approval_required", "a1")) is Outcome.SENT
    assert deliver("email", note("resolved", "r1")) is Outcome.SENT
    assert [n.event_id for n in email.delivered] == ["o1", "o3", "a1", "r1"]


def test_retry_of_the_throttle_owner_is_not_throttled_by_itself():
    deliver, email = make(failures=1)
    with pytest.raises(ConnectionError):
        deliver("email", note("opened", "o1"))
    assert deliver("email", note("opened", "o1")) is Outcome.SENT


def test_channels_are_deduplicated_independently():
    email, inapp = RecordingChannel("email"), RecordingChannel("inapp")
    deliver = DeliverNotification({"email": email, "inapp": inapp}, MemoryLedger(), 300, 3600)
    n = note()
    assert deliver("email", n) is Outcome.SENT
    assert deliver("inapp", dataclasses.replace(n)) is Outcome.SENT
