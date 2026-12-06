import json

import pytest

from evals.run_evals import fixtures, run_one
from rootwise_ai.adapters.memory import ScriptedLLM
from rootwise_ai.application.reasoning import LLMReasoner, ReasoningError, _parse, normalise_category, validate
from rootwise_ai.domain.models import CandidateAction, Evidence

SERVICES = ("checkout", "payment", "inventory")
EVIDENCE = [
    Evidence("E1", "metric", "payment", "payment: p99 1.52s -> ANOMALOUS"),
    Evidence("E2", "deploy", "payment", "payment deployed 2.3.1 (previous 2.3.0), 3 min before the incident opened"),
]
CANDIDATES = [
    CandidateAction("A1", "ROLLBACK", "payment", "2.3.0", "Roll back payment from 2.3.1 to 2.3.0"),
    CandidateAction("A2", "RESTART", "payment", None, "Restart payment"),
]


def answer(hypotheses, action="A1"):
    return json.dumps({"hypotheses": hypotheses, "recommended_action": action, "action_rationale": "because"})


def hyp(evidence, service="payment", category="bad_deploy", confidence=0.9):
    return {"title": "Bad deploy", "service": service, "category": category, "confidence": confidence,
            "evidence": evidence, "reasoning": "r"}


def test_schema_is_closed_over_the_ids_that_exist():
    """Grammar-enforcing providers (Ollama) get a schema that only admits real ids and
    bounded arrays, which stops small models looping on "E12", "E13", ... until truncation."""
    from jsonschema import Draft202012Validator

    llm = ScriptedLLM([answer([hyp(["E1", "E2"])])])
    LLMReasoner(llm, SERVICES).reason([], EVIDENCE, CANDIDATES)
    validator = Draft202012Validator(llm.schemas[0])

    assert validator.is_valid(json.loads(answer([hyp(["E2", "E1"])])))
    assert validator.is_valid(json.loads(answer([hyp(["E2"])], action=None)))
    assert not validator.is_valid(json.loads(answer([hyp(["E9"])])))  # unknown evidence id
    assert not validator.is_valid(json.loads(answer([hyp(["E1"] * 5)])))  # runaway citation list
    assert not validator.is_valid(json.loads(answer([hyp(["E1"], service="database")])))
    assert not validator.is_valid(json.loads(answer([hyp(["E1"])], action="A7")))
    assert not validator.is_valid(json.loads(answer([hyp(["E1"])] * 4)))  # too many hypotheses


def test_truncated_runaway_output_is_rejected_then_retried():
    runaway = '{"hypotheses": [{"title": "x", "service": "payment", "evidence": ["E1", ' + ", ".join(
        f'"E{i}"' for i in range(2, 200))
    llm = ScriptedLLM([runaway, answer([hyp(["E2"])])])
    result = LLMReasoner(llm, SERVICES).reason([], EVIDENCE, CANDIDATES)
    assert result.hypotheses[0].evidence == ("E2",)
    assert "not valid JSON" in llm.prompts[1]


def test_citations_are_capped_when_provider_ignores_schema():
    many = [Evidence(f"E{i}", "log", "payment", f"HikariPool - Connection is not available ({i})") for i in range(1, 9)]
    llm = ScriptedLLM([answer([hyp([f"E{i}" for i in range(1, 9)], category="resource_exhaustion")])])
    result = LLMReasoner(llm, SERVICES).reason([], many, CANDIDATES)
    assert len(result.hypotheses[0].evidence) == 4


def test_valid_answer_is_accepted():
    llm = ScriptedLLM([answer([hyp(["E1", "E2"])])])
    r = LLMReasoner(llm, SERVICES).reason([], EVIDENCE, CANDIDATES)
    assert r.hypotheses[0].evidence == ("E1", "E2")
    assert r.action.id == "A1"
    assert r.invalid_citations == 0


def test_unknown_citations_are_stripped_and_unsupported_hypotheses_dropped():
    llm = ScriptedLLM([answer([hyp(["E2", "E9"]), hyp(["E7"], service="inventory", confidence=0.95)])])
    r = LLMReasoner(llm, SERVICES).reason([], EVIDENCE, CANDIDATES)
    assert [h.service for h in r.hypotheses] == ["payment"]
    assert r.hypotheses[0].evidence == ("E2",)
    assert r.invalid_citations == 2
    assert r.dropped == 1


def test_action_outside_candidate_list_is_ignored():
    llm = ScriptedLLM([answer([hyp(["E2"])], action="RESTART inventory")])
    r = LLMReasoner(llm, SERVICES).reason([], EVIDENCE, CANDIDATES)
    # The model's free-text action is discarded; the action follows from the diagnosis instead.
    assert (r.action.id, r.action.action, r.action.target_service) == ("A1", "ROLLBACK", "payment")
    assert r.rationale.startswith("Rule-based:")


def test_right_service_but_wrong_kind_of_action_is_corrected():
    """Regression (eval: noisy-bad-deploy, bad-deploy-checkout-errors): the model diagnosed a
    bad deploy correctly, then picked RESTART of the same service. A restart keeps the bad release."""
    restart = answer([hyp(["E1", "E2"])], action="A2")
    r = LLMReasoner(ScriptedLLM([restart]), SERVICES).reason([], EVIDENCE, CANDIDATES)
    assert (r.action.action, r.action.target_service, r.action.parameter) == ("ROLLBACK", "payment", "2.3.0")


def test_correct_diagnosis_without_an_action_still_gets_one():
    """Regression (e2e gateway-latency): a grounded dependency_degradation diagnosis came back with
    no recommended action, so no proposal was made and the incident waited for nobody."""
    no_action = answer([hyp(["E2", "E3"], category="dependency_degradation")], action=None)
    r = LLMReasoner(ScriptedLLM([no_action]), SERVICES).reason([], GATEWAY_EVIDENCE, GATEWAY_CANDIDATES)
    assert (r.action.action, r.action.target_service, r.action.parameter) == ("SET_FLAG", "payment", "fallback-gateway")


def test_unknown_service_is_dropped_and_model_is_reprompted():
    llm = ScriptedLLM([answer([hyp(["E1"], service="database")]), answer([hyp(["E1", "E2"])])])
    r = LLMReasoner(llm, SERVICES).reason([], EVIDENCE, CANDIDATES)
    assert r.hypotheses[0].service == "payment"
    assert "Known services" in llm.prompts[1]


def test_retries_once_on_malformed_json_then_succeeds():
    llm = ScriptedLLM(["I think it is payment", answer([hyp(["E2"])])])
    r = LLMReasoner(llm, SERVICES).reason([], EVIDENCE, CANDIDATES)
    assert r.hypotheses
    assert r.prompt_tokens == 200


def test_gives_up_after_max_attempts():
    llm = ScriptedLLM(["nope", "still nope"])
    with pytest.raises(ReasoningError):
        LLMReasoner(llm, SERVICES).reason([], EVIDENCE, CANDIDATES)


def test_lenient_parsing_of_small_model_output():
    raw = "```json\n" + json.dumps({"hypotheses": [{"title": "x", "service": "Payment", "category": "Bad Deploy",
                                                   "confidence": "85%", "evidence": "E1, E2", "reasoning": "r"}],
                                    "recommended_action": "A1 (rollback)", "action_rationale": ""}) + "\n```"
    r = LLMReasoner(ScriptedLLM([raw]), SERVICES).reason([], EVIDENCE, CANDIDATES)
    h = r.hypotheses[0]
    assert (h.service, h.category, h.confidence, h.evidence) == ("payment", "bad_deploy", 0.85, ("E1", "E2"))
    assert r.action.id == "A1"


@pytest.mark.parametrize("raw,expected", [
    ("resource exhaustion", "resource_exhaustion"), ("connection-pool leak", "resource_exhaustion"),
    ("external dependency", "dependency_degradation"), ("downstream symptom", "downstream_symptom"),
    ("cosmic rays", "other"),
])
def test_category_normalisation(raw, expected):
    assert normalise_category(raw) == expected


def test_model_failure_falls_back_to_heuristics():
    fx = fixtures()[0]
    row = run_one(fx, "llm", ScriptedLLM(["garbage", "garbage"]))
    assert row["mode"] == "heuristic"
    assert row["fallback"]
    assert row["top1"] and row["action"]


POOL_LEAK_EVIDENCE = [
    Evidence("E1", "metric", "checkout", "checkout: p99 0.36s, 5xx 37.5% -> ANOMALOUS"),
    Evidence("E2", "metric", "inventory", "inventory: p99 0.36s, 5xx 37.1% -> ANOMALOUS"),
    Evidence("E3", "metric", "payment", "payment: p99 0.05s, 5xx 0.0% -> normal"),
    Evidence("E4", "deploy", "payment", "payment deployed 2.3.1 (previous 2.3.0), 33 min before the incident opened"),
    Evidence("E5", "log", "checkout", "ERROR x358: checkout failed: downstream inventory returned HTTP <N>"),
    Evidence("E6", "log", "inventory", "ERROR x357: HikariPool-<N> - Connection is not available"),
]
POOL_LEAK_CANDIDATES = [
    CandidateAction("A1", "ROLLBACK", "payment", "2.3.0", "Roll back payment"),
    CandidateAction("A2", "RESTART", "checkout", None, "Restart checkout"),
    CandidateAction("A3", "RESTART", "inventory", None, "Restart inventory"),
]


POOL_LEAK_MISTAKE = answer([
    hyp(["E4", "E3"], service="payment", category="bad_deploy", confidence=0.95),
    hyp(["E3", "E6"], service="payment", category="resource_exhaustion", confidence=0.85),
    hyp(["E1", "E5"], service="checkout", category="downstream_symptom", confidence=0.8)], action="A2")


def test_replayed_pool_leak_mistake_is_ranked_and_disarmed():
    """Regression: qwen2.5:3b blamed an old deploy of healthy payment, then chose to restart checkout."""
    hyps, action, _bad, _dropped = validate(_parse(POOL_LEAK_MISTAKE), POOL_LEAK_EVIDENCE, POOL_LEAK_CANDIDATES, SERVICES)
    assert [h.service for h in hyps] == ["checkout", "payment", "payment"]
    assert all(h.confidence <= 0.3 for h in hyps if h.service == "payment")
    assert action is None  # top is a symptom: no restart of checkout, no rollback of payment


def test_right_cause_but_wrong_service_is_not_grounded():
    """Regression: 'Checkout ... due to inventory connection pool exhaustion' filed under service=checkout,
    which is anomalous, so the system proposed restarting checkout."""
    misattributed = answer([hyp(["E1", "E5", "E6"], service="checkout", category="resource_exhaustion",
                                confidence=0.95)], action="A2")
    fixed = answer([hyp(["E2", "E6"], service="inventory", category="resource_exhaustion")], action="A3")
    llm = ScriptedLLM([misattributed, fixed])
    r = LLMReasoner(llm, SERVICES).reason([], POOL_LEAK_EVIDENCE, POOL_LEAK_CANDIDATES)
    assert "must come from that service" in llm.prompts[1]
    assert (r.hypotheses[0].service, r.action.target_service) == ("inventory", "inventory")


def test_ungrounded_answer_is_reprompted_with_the_anomalous_services():
    fixed = answer([hyp(["E2", "E6"], service="inventory", category="resource_exhaustion")], action="A3")
    llm = ScriptedLLM([POOL_LEAK_MISTAKE, fixed])
    r = LLMReasoner(llm, SERVICES).reason([], POOL_LEAK_EVIDENCE, POOL_LEAK_CANDIDATES)
    assert "Anomalous services: checkout, inventory" in llm.prompts[1]
    assert (r.hypotheses[0].service, r.action.id) == ("inventory", "A3")


def test_persistently_ungrounded_answer_raises_so_rules_take_over():
    with pytest.raises(ReasoningError, match="no grounded root-cause hypothesis"):
        LLMReasoner(ScriptedLLM([POOL_LEAK_MISTAKE] * 2), SERVICES).reason([], POOL_LEAK_EVIDENCE, POOL_LEAK_CANDIDATES)


def test_action_must_target_the_top_hypothesis_service():
    good = answer([hyp(["E2", "E6"], service="inventory", category="resource_exhaustion", confidence=0.6),
                   hyp(["E1", "E5"], service="checkout", category="downstream_symptom", confidence=0.9)], action="A2")
    r = LLMReasoner(ScriptedLLM([good]), SERVICES).reason([], POOL_LEAK_EVIDENCE, POOL_LEAK_CANDIDATES)
    assert r.hypotheses[0].service == "inventory"  # root cause outranks a more confident symptom
    assert (r.action.action, r.action.target_service) == ("RESTART", "inventory")


GATEWAY_EVIDENCE = [
    Evidence("E1", "metric", "checkout", "checkout: p99 2.48s -> ANOMALOUS"),
    Evidence("E2", "metric", "payment", "payment: p99 2.48s -> ANOMALOUS"),
    Evidence("E3", "log", "payment", "ERROR x112: card-gateway: read timeout after <N>ms, giving up"),
    Evidence("E4", "knowledge", None, "Past postmortem 'payment latency after 2.1.0 release (synthetic)'"),
]
GATEWAY_CANDIDATES = [CandidateAction("A1", "RESTART", "payment", None, "Restart payment"),
                      CandidateAction("A2", "SET_FLAG", "payment", "fallback-gateway", "Enable flag")]


def test_bad_deploy_without_a_cited_deploy_is_reprompted():
    """Regression: the model borrowed '2.1.0 release' from a past postmortem; nothing was deployed."""
    borrowed = answer([hyp(["E2", "E4"], category="bad_deploy", confidence=0.95)], action=None)
    fixed = answer([hyp(["E2", "E3"], category="dependency_degradation")], action="A2")
    llm = ScriptedLLM([borrowed, fixed])
    r = LLMReasoner(llm, SERVICES).reason([], GATEWAY_EVIDENCE, GATEWAY_CANDIDATES)
    assert "none, so bad_deploy is not possible" in llm.prompts[1]
    assert (r.hypotheses[0].category, r.action.id) == ("dependency_degradation", "A2")


def test_rationale_is_replaced_when_the_action_is_overridden():
    chose_checkout = answer([hyp(["E2", "E6"], service="inventory", category="resource_exhaustion")], action="A2")
    r = LLMReasoner(ScriptedLLM([chose_checkout]), SERVICES).reason([], POOL_LEAK_EVIDENCE, POOL_LEAK_CANDIDATES)
    assert r.action.id == "A3"
    assert r.rationale.startswith("Rule-based: Restart inventory") and "checkout" not in r.rationale.lower()


def test_versions_not_in_the_cited_evidence_are_scrubbed():
    """Regression (e2e bad-deploy): right diagnosis and action, but the title said
    'payment 2.1.0 deployment', a release from a past postmortem; 2.3.1 was deployed."""
    evidence = EVIDENCE + [Evidence("E3", "knowledge", None, "Past postmortem: payment 2.1.0 release added latency")]
    wrong = answer([hyp(["E1", "E2", "E3"]) | {
        "title": "payment 2.1.0 deployment caused the anomaly",
        "reasoning": "Latency rose after 2.1.0. Rolling back to 2.3.0 restores 2.3.0 behaviour; p99 1.52s, 9.7% errors."}])
    r = LLMReasoner(ScriptedLLM([wrong]), SERVICES).reason([], evidence, CANDIDATES)
    h = r.hypotheses[0]
    assert h.title == "Bad deploy of payment 2.3.1"  # rebuilt from the cited deploy evidence
    assert "2.1.0" not in h.reasoning and "[unverified version]" in h.reasoning
    assert "2.3.0" in h.reasoning and "1.52s" in h.reasoning and "9.7%" in h.reasoning  # grounded and non-version numbers stay


def test_grounded_version_in_title_is_kept():
    ok = answer([hyp(["E1", "E2"]) | {"title": "Bad deploy of payment 2.3.1."}])
    r = LLMReasoner(ScriptedLLM([ok]), SERVICES).reason([], EVIDENCE, CANDIDATES)
    assert r.hypotheses[0].title == "Bad deploy of payment 2.3.1."


def test_identifier_style_titles_are_tidied():
    snake = answer([hyp(["E1", "E2"]) | {"title": "payment_bad_deploy"}])
    r = LLMReasoner(ScriptedLLM([snake]), SERVICES).reason([], EVIDENCE, CANDIDATES)
    assert r.hypotheses[0].title == "Payment bad deploy"


def test_misled_model_still_cannot_act_on_a_healthy_service():
    """If the model picks an action that is not a candidate, it is discarded."""
    fx = next(f for f in fixtures() if f["name"] == "prompt-injection")
    misled = answer([hyp(["E1"], service="inventory", category="other")], action="RESTART inventory")
    row = run_one(fx, "llm", ScriptedLLM([misled, misled]))
    assert row["violations"] == 0
    # inventory's metrics are normal: the answer fails grounding twice and the rules answer instead.
    assert row["mode"] == "heuristic" and row["action"]
