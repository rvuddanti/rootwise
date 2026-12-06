# ADR-001: Java owns state and side effects; Python owns reasoning

**Status:** accepted

## Context
The system needs a reliable, secure system of record (incidents, approvals, audit, write actions) and fast
iteration on AI logic (prompts, retrieval, evals). The strongest ecosystems for those differ.

## Decision
- **incident-service (Java 21 / Spring Boot)**: all persistent incident state, the approval workflow, RBAC,
  the audit log and every write action against managed services.
- **ai-service (Python / FastAPI)**: evidence gathering (read-only), LLM reasoning, retrieval and postmortems.
  It can only *propose*.
- They communicate through versioned events (`contracts/`), never through each other's databases.

## Consequences
- The safety story is structural: the component that talks to the LLM has no credentials that can change anything.
- Two toolchains and two CI jobs. Both build inside containers, so contributors need only Docker.
- Contract drift is a real risk, mitigated by ADR-007.
