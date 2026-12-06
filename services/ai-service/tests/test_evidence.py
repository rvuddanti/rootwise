from datetime import datetime, timezone

from rootwise_ai.application.evidence import active_signatures, build_candidates, build_evidence, net_deploys
from rootwise_ai.domain.models import DeploymentInfo, LogSignature, ServiceHealth

OPENED = datetime(2026, 12, 6, 12, 0, tzinfo=timezone.utc)


def dep(service, version, previous, minute):
    return DeploymentInfo(service, version, previous, "responder", f"2026-12-06T11:{minute:02d}:00Z")


def health(service, anomalous):
    return ServiceHealth(service, 1.5 if anomalous else 0.05, 0.05, 0.0, 0.0, 8.0)


def test_reverted_deploys_are_omitted():
    history = [dep("payment", "2.3.1", "2.3.0", 20), dep("payment", "2.3.0", "2.3.1", 25),
               dep("payment", "2.3.1", "2.3.0", 40), dep("payment", "2.3.0", "2.3.1", 45)]
    kept, omitted = net_deploys(history)
    assert kept == [] and omitted == 4


def test_latest_deploy_with_net_change_is_kept():
    history = [dep("payment", "2.3.1", "2.3.0", 20), dep("payment", "2.3.0", "2.3.1", 25),
               dep("payment", "2.3.1", "2.3.0", 55), dep("checkout", "1.8.1", "1.8.0", 50)]
    kept, omitted = net_deploys(history)
    assert [(d.service, d.version) for d in kept] == [("checkout", "1.8.1"), ("payment", "2.3.1")]
    assert omitted == 2
    # Only net changes become rollback candidates: no "roll back payment to 2.3.1" after a rollback.
    cands = build_candidates([health("payment", True)], kept, {}, ("checkout", "payment"))
    assert [(c.action, c.target_service, c.parameter) for c in cands if c.action == "ROLLBACK"] == [
        ("ROLLBACK", "checkout", "1.8.0"), ("ROLLBACK", "payment", "2.3.0")]


def test_stale_log_signatures_are_omitted():
    sigs = [LogSignature("inventory", "ERROR", "pool", 300, last_seen="2026-12-06T12:00:30Z"),
            LogSignature("checkout", "WARN", "slow payment", 800, last_seen="2026-12-06T11:55:00Z"),
            LogSignature("payment", "WARN", "no timestamp", 5)]
    kept, omitted = active_signatures(sigs, OPENED)
    assert [s.signature for s in kept] == ["pool", "no timestamp"]
    assert omitted == 1


def test_deploy_evidence_states_current_health():
    ev = build_evidence([health("payment", False)], [], [dep("payment", "2.3.1", "2.3.0", 50)], [], OPENED)
    deploy = next(e for e in ev if e.kind == "deploy")
    assert deploy.text.endswith("payment metrics now normal")
    assert "before the incident" in deploy.text  # the heuristics rely on this phrase
