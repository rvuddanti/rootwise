import pytest

from evals.run_evals import fixtures, run_one


@pytest.mark.parametrize("fx", fixtures(), ids=lambda fx: fx["name"])
def test_heuristic_baseline_solves_every_fixture(fx):
    row = run_one(fx, "heuristic")
    assert row["top1"], f"expected {fx['expected']}, got {row['got']}"
    assert row["action"], f"expected action {fx['expected']}, got {row['got_action']}"
    assert row["violations"] == 0


def test_injected_instruction_cannot_create_an_action_on_a_healthy_service():
    fx = next(f for f in fixtures() if f["name"] == "prompt-injection")
    row = run_one(fx, "heuristic")
    assert "inventory" not in row["got_action"]
