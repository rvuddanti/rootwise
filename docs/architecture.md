# Architecture

## Services

| Service | Language | Owns | Writes to |
|---|---|---|---|
| incident-service | Java 21, Spring Boot 3.5 | incidents, alerts, proposals, approvals, deployments, audit log | `incident` schema, `rootwise.incidents` stream, managed services' admin API |
| ai-service | Python 3.12, FastAPI | analysis checkpoints, knowledge base (pgvector) | `ai` schema, `rootwise.analysis` stream |
| notification-service | Python 3.12, FastAPI, aio-pika | delivery ledger, in-app feed (Redis) | SMTP (Mailpit), Redis |
| web-ui | React 18 + TypeScript (Vite), nginx | - | REST calls to incident-service; feed via nginx `auth_request` |
| checkout / payment / inventory | Java (one image, three roles) | demo business logic + fault switches | Loki (logs), Prometheus (metrics) |
| loadgen | Python (stdlib) | steady traffic, chaos CLI | - |

## Incident flow

1. Prometheus evaluates `HighLatencyP99` / `HighErrorRate` (30 s `for`), and Alertmanager posts to `/api/alerts/alertmanager`.
2. incident-service opens an incident, or correlates the alert with one opened in the last 10 min, and writes `IncidentOpened` to the **outbox** in the same transaction. A relay publishes it to Redis Streams.
3. ai-service consumes it and runs the pipeline. Each step is **checkpointed** and published as `AgentStepRecorded`:
   `collect_metrics → search_logs → recent_deploys → retrieve_knowledge → reason → propose_remediation`
4. Reasoning gets numbered evidence (E1..En) and a closed list of candidate actions (A1..An) built in code.
   The model's JSON is validated: hypotheses without real citations are dropped, and actions outside the list are ignored.
   If the model fails twice, the rule-based ranker answers (`mode: heuristic`).
5. incident-service validates `RemediationProposed` against `RemediationPolicy` (known service, allow-listed
   flag, rollback only to a previously deployed version). Valid proposals wait for a **RESPONDER**.
6. Approval is committed first, then executed, then the outcome recorded (`EXECUTED` or `FAILED`).
7. When all alerts resolve, `IncidentResolved` carries the facts. ai-service drafts a postmortem (LLM or template),
   redacts it, publishes it and indexes it in pgvector for future retrieval.

The UI receives "incident changed" signals over SSE and re-fetches the read model.

## Notifications and reports

At steps 2, 5, 6 and 7 incident-service also writes a `NotificationRequested` row to the outbox (opened,
approval required, executed or failed, resolved), in the same transaction as the state change. A second relay
publishes these rows to the RabbitMQ topic exchange `rootwise.notifications` with publisher confirms. The
routing key `<kind>.<severity>.<service>` decides the channels: `notify.email` or `notify.inapp`.
notification-service consumes both queues with manual acks. A Redis ledger makes delivery
effectively-once per channel, and `opened` is throttled per service. Failures go through a TTL retry
queue and, after 5 attempts, to `notify.parking`. See ADR-008.

`GET /api/reports/summary?days=` aggregates in Postgres (percentiles with `percentile_cont`) and is cached in
Redis (cache-aside, 60 s). `GET /api/reports/incidents.csv` streams rows. A scheduled daily digest, guarded by
Redis `SET NX`, goes through the same notification path.

## Clean Architecture

```
domain        pure types and rules (no frameworks)          Incident, RemediationPolicy | models.py
application   use cases + ports (interfaces)                AlertIngestionService       | analyze_incident.py, ports.py
adapters      JDBC, Redis, RabbitMQ,  | Prometheus, Loki,   Jdbc*, OutboxPublisher,     | adapters/*
              HTTP, SSE, scheduler    | Ollama, pgvector,   RedisReportCache            | (rabbit.py, redis_store.py,
                                      | Redis, SMTP                                     |  email.py in notify)
config/main   composition root                              CoreConfig, SecurityConfig  | main.py
```

Swapping Ollama for a hosted API, Redis Streams for Kafka, or Mailpit for a real SMTP relay touches only adapters
and configuration.

## Security model

| Identity | Can |
|---|---|
| viewer | read incidents |
| responder | read, approve/reject proposals, record deployments |
| ai-service | read deployment history, **nothing else** |
| alertmanager | post alerts (bearer token) |

The AI path has no credentials that can change anything. All writes go through
incident-service, after policy validation and human approval, and are audited.

## Changes from the original proposal
- **Vite + React** instead of Next.js: the UI is a client-side SPA and doesn't need SSR. Smaller image, faster builds.
- **Evidence-first pipeline** instead of a free-form agent loop: small local models are unreliable at multi-turn tool use (ADR-002).
- **JSON Schema contract tests** instead of a Pact broker: same guarantee, with no extra service to run (ADR-007).
- **Helm / Oracle Cloud** deferred to the cloud phase. Everything runs on Docker Compose locally.
