# ADR-006: Human approval, closed action set and policy validation as the safety boundary

**Status:** accepted

## Context
LLMs can hallucinate and can be steered by text in the data they read (prompt injection via log lines).
An incident tool that writes to production must stay safe even when the model is wrong or compromised.

## Decision
Defence in depth, where each layer is enough on its own to stop an unsafe action:
1. **Closed action set:** only `ROLLBACK`, `RESTART`, `SET_FLAG`. Candidates are generated in code from evidence;
   the model can only choose an id from that list.
2. **Untrusted data fencing:** evidence goes inside `<evidence>` with an explicit instruction not to obey it.
3. **Policy validation in Java:** known service, allow-listed flag, rollback only to a previously deployed
   version that is not the current one. Violations are stored as `INVALID` and audited.
4. **Human approval:** only the `RESPONDER` role can approve. The AI identity can never approve or execute.
5. **Audit log** of every proposal, decision and execution.

The browser session uses a `SameSite=Strict`, `HttpOnly` cookie, and the API accepts JSON only, so CSRF tokens
are disabled. Re-enable them if the UI is ever served from a different site.

## Consequences
- Proven by tests: `SecurityRulesTest`, `RemediationPolicyTest`, `AnalysisEventHandlerTest`,
  `test_reasoning.py`, and eval fixture `05-prompt-injection`.
- Slower mitigation than full automation, which is deliberate for a first deployment. Auto-approval for low-risk
  actions could be added later behind the same policy.
