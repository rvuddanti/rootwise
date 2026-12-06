# Rootwise

**From alert to verified fix: an event-driven microservices reference for AI-assisted incident response.**

## The problem
When a production alert fires, an on-call engineer has to answer three questions under pressure:
*what broke, why, and what is the safe fix?* That means correlating metrics, logs and recent
deploys across several services, often at 3 a.m. Mean time to resolve is mostly spent
**finding the root cause**, not applying the fix. Handing the whole job to an AI is unsafe: models
hallucinate, and logs can carry prompt injections.

## How Rootwise solves it
Rootwise splits the problem into services, each with one job and the right tool for it:

| Concern | Service | Why it is separate |
|---|---|---|
| **System of record**: incidents, approvals, audit, side effects | `incident-service` (Java 21, Spring Boot) | Transactions, RBAC and policy checks belong to one owner of state |
| **Reasoning**: gather evidence, rank root causes, propose a fix | `ai-service` (Python, FastAPI, Ollama, pgvector) | The AI/ML ecosystem is in Python; it can *propose* but never *act* |
| **Delivery**: email and in-app notifications, with retry | `notification-service` (Python, RabbitMQ consumer) | A slow mail server must never slow down incident handling |
| **Experience**: live incident view, approvals, reports | `web-ui` (React, TypeScript) | Reads APIs only |

They communicate through **events**, not shared tables:
- a **transactional outbox** feeds **Redis Streams** (domain events, replayable) and **RabbitMQ**
  (notifications, with routing, delayed retry and a parking lot);
- consumers are **idempotent**, so at-least-once delivery never means "done twice";
- **contracts** (JSON Schema + AsyncAPI) are tested on both sides of the language boundary.

The result: an alert becomes an incident in seconds and a cited root-cause hypothesis in 1–2 minutes on a
laptop CPU. A responder approves the remediation with one click. Rootwise checks the recovery, writes the
postmortem, and learns from fixes that worked. **Nothing changes in production until a human approves it.**

Everything is open source and runs locally on Docker at **$0**: no paid APIs, no
commercial licenses. The LLM is an open-weight model (Qwen2.5, Apache 2.0) served by Ollama.

```
 Prometheus ─► Alertmanager ─► incident-service (Java 21 / Spring Boot 3) ◄── web-ui (React/TS)
   ▲  ▲                          owns state, approvals, RBAC, audit, remediation        REST + SSE
   │  │                               │ transactional outbox ─────────────┐ reports cached
   │  │                               ▼                                   ▼ in Redis
   │  │                     Redis Streams (events)             RabbitMQ topic exchange (notifications)
   │  │                               │                         retry queue · parking lot
   │  │                               ▼                                   ▼
   │  └──── read-only tools ── ai-service (Python)        notification-service (Python)
   │        Loki, deploy API      evidence → reasoning      email (Mailpit) · in-app feed (Redis)
   │                              Ollama · pgvector         de-dup + throttle ledger (Redis)
   │
 checkout ─► inventory, payment   (demo system that breaks, Java)  ◄── loadgen + chaos
```

**Boundary rule:** Java owns all state and side effects. Python only reasons and
*proposes*. See [docs/architecture.md](docs/architecture.md) and the [ADRs](docs/adr).

## Build, run and shut down

**Prerequisites:** Docker with Compose v2 (on Windows: Docker Engine inside WSL2 Ubuntu), about 7 GB of RAM for
Docker and 15 GB of disk. Nothing else: Java, Gradle, Node and Python all run inside the build containers.
Works with the classic Docker builder; buildx is not required. On WSL, keep a WSL terminal open while the
stack runs (see [Keep WSL running](#keep-wsl-running)).

```bash
git clone https://github.com/rvuddanti/rootwise.git && cd rootwise
```

### Build / compile
| Command | What it does |
|---|---|
| `scripts/build.sh` | Compiles and packages every service into images: Java via Gradle, Python, React via Vite |
| `scripts/test.sh` | All tests: Java unit, security and contract; Python unit and contract; rule-based eval gate; UI typecheck and build |
| `scripts/test.sh java` · `python` · `ui` | One group only |

### Run
| Command | What it does |
|---|---|
| `scripts/up.sh` | Builds, then starts all 16 containers. The first run downloads the LLM (~2.3 GB) once |
| `scripts/up.sh --with-grafana` | Same, plus Grafana dashboards |
| `docker compose ps` | Status of every container |
| `docker compose logs -f ai-service` | Follow one service's logs (or `incident-service`, `notification-service`, ...) |

The UI is ready about a minute after `up.sh`. Sign in as `responder / responder`, or `viewer / viewer` for read-only.

| URL | What |
|---|---|
| http://localhost:8080 | Rootwise UI: incidents, **Reports** tab, notification bell |
| http://localhost:8025 | Mailpit: the on-call inbox (email notifications and the daily digest) |
| http://localhost:15672 | RabbitMQ management (`rootwise / rootwise`): exchange `rootwise.notifications`, queues `notify.*` |
| http://localhost:9090 | Prometheus |
| http://localhost:3000 | Grafana (only with `--with-grafana`) |
| http://localhost:8081 | incident-service API, direct (the UI proxies `/api` through nginx) |

### Demo: break something
```bash
scripts/chaos.sh bad-deploy        # payment 2.3.1 adds ~1.3 s latency
scripts/chaos.sh pool-leak         # inventory exhausts its DB connection pool
scripts/chaos.sh gateway-latency   # payment's external card gateway slows down (no deploy)
scripts/chaos.sh inject-log        # plants a prompt-injection line in checkout's logs
scripts/chaos.sh reset             # back to baseline
```

About 45 s after a fault, the alert fires and the incident appears in the UI. The agent's
steps stream in live, then hypotheses with cited evidence, then a proposal to approve.
An analysis takes 1–3 minutes on a laptop CPU.

### Check it
| Command | What it does |
|---|---|
| `scripts/e2e.sh [bad-deploy\|pool-leak\|gateway-latency]` | Full loop against the running stack: fault → incident → AI → approval → recovery → postmortem, plus RBAC and notification checks (feed, emails, 401 without credentials) |
| `scripts/eval.sh` | Offline eval, LLM vs rule-based, on 8 replayed incidents → `docs/eval-report.md` (~10 min) |
| `scripts/seed.sh [--incidents N] [--days D] [--docs M]` | Seed history for reports and load tests (default 5,000 incidents over 90 days, 2,000 vector docs) |
| `scripts/seed.sh --purge` | Remove the seeded history |

### Shut down
| Command | What it does |
|---|---|
| `scripts/down.sh` | Stops and removes the containers. **Data is kept** (database, model, queues) |
| `scripts/down.sh --wipe` | Also deletes the data volumes. The downloaded model is kept, so the next start does not download it again |

### After changing code
```bash
scripts/build.sh && docker compose up -d --no-build      # rebuild everything; only changed containers restart
# or a single service, e.g. the AI service:
docker build --target runtime -f services/ai-service/Dockerfile -t rootwise/ai-service:local . \
  && docker compose up -d --no-build ai-service
```

### Reports and notifications (Redis + RabbitMQ)
**Reports** (`#/reports`): MTTR p50/p90, time to AI proposal and to human decision, approval and
verified-fix rates, incidents per day, and breakdowns by service, root-cause category and remediation
outcome, for the last 7/30/90 days. Postgres computes it; **Redis caches it** (cache-aside, 60 s TTL,
`X-Cache: HIT|MISS`, shown in the UI). "Recompute" bypasses the cache. "Export CSV" streams one row per
incident (with a guard against spreadsheet formula injection). With `scripts/seed.sh` loaded, compare a
miss (hundreds of ms over 5,000 incidents) with a hit.

**Notifications**: incident-service writes `NotificationRequested` events to the same transactional
outbox as its domain events. A separate relay publishes them to the RabbitMQ topic exchange
`rootwise.notifications` with publisher confirms, routing key `<kind>.<severity>.<service>`:

| Queue | Bindings | Delivers to |
|---|---|---|
| `notify.email` | `approval_required.#`, `failed.#`, `resolved.#`, `opened.critical.#`, `digest.#` | SMTP (Mailpit) |
| `notify.inapp` | `opened.#`, `approval_required.#`, `executed.#`, `failed.#`, `resolved.#` | Redis list, shown by the bell |
| `notify.unrouted` | alternate exchange | nothing is dropped silently |
| `notify.<ch>.retry` | dead-letter target, 15 s TTL | back to `notify.<ch>` |
| `notify.parking` | after 5 attempts (~1 min), or malformed | a human |

notification-service (Python, aio-pika) acks only after delivery. Redis gives it an idempotency
ledger, so redeliveries never send twice, and a throttle so a flapping alert does not page every
minute. Try it: `docker compose stop mailpit`, trigger a fault, and watch `notify.email.retry`
cycle in the RabbitMQ UI. Start it again within a minute (`docker compose start mailpit`) and the
email arrives once. Wait longer and the message lands in `notify.parking`. A daily digest goes out at 08:00 UTC (once per day across replicas, guarded by Redis
`SET NX`); responders can also send it from the Reports page.

### Keep WSL running
WSL stops the Ubuntu VM, and with it Docker and every container, shortly after the last WSL
session closes. **Keep a WSL terminal open while the stack runs** (or run `wsl -d Ubuntu -- sleep infinity`
in a spare PowerShell window). Containers restart automatically when WSL comes back. An interrupted
model download resumes on its own.

### Seed data for load testing
`scripts/seed.sh` loads realistic history through Postgres `COPY`, in seconds. It covers the four failure modes, LLM and
rule-based analyses with cited evidence, proposals with a mix of outcomes (executed, rejected, failed,
policy-invalid, none), step timelines, audit trail, postmortems, deploy history and pgvector documents.
It is safe next to a live demo:
- all seeded incidents are resolved, so alert correlation never attaches to them;
- seeded deploys predate the baseline, so the current versions and the rollback policy are unchanged;
- seeded vectors are random, so they load the HNSW index but never pass the RAG similarity cut-off.

Re-running it replaces the previous seed (use `--rng` for different data), and `--purge` removes it.

### Resources
Sized for a **7 GB WSL VM** with no GPU. CPU inference is slow (expect 1–3 min to a
hypothesis with `qwen2.5:3b`). The UI streams each step so the wait is visible. With
more memory, raise the WSL limit in `%UserProfile%\.wslconfig` (`[wsl2] memory=12GB`) and set
`LLM_MODEL=qwen2.5:7b` in `.env`. To try a hosted free tier instead, see `.env.example`.

## What to look at

| Concern | Where |
|---|---|
| Clean Architecture (Java) | `services/incident-service/src/main/java/dev/rootwise/incident/{domain,application,adapters,config}` |
| Clean Architecture (Python) | `services/ai-service/rootwise_ai/{domain,application,adapters}`, `services/notification-service/rootwise_notify/...` |
| Messaging | Redis Streams for domain events (ADR-003); RabbitMQ for notifications with retry/parking (ADR-008, `adapters/rabbit.py`) |
| Caching | `ReportService` + `RedisReportCache` (cache-aside, outage = miss, never an error) |
| Safety boundary | `RemediationPolicy.java`, `SecurityConfig.java`, `SecurityRulesTest.java`, `evidence.build_candidates` |
| Hallucination control | `reasoning.validate` (citations must exist, actions must be candidates) |
| Prompt-injection defence | evidence fenced as untrusted data + closed action list + policy; fixture `05-prompt-injection` |
| Reliability | transactional outbox, idempotent consumers, checkpointed analysis, heuristic fallback |
| Contracts between languages | `contracts/` (JSON Schema + AsyncAPI); both test suites validate against them |
| Evaluation | `services/ai-service/evals` (8 replayed incidents; CI gate in rule-based mode) |
| Cost & latency | `rootwise_llm_tokens_total`, `rootwise_analysis_duration_seconds` in Prometheus |

## Licenses
Rootwise itself is released under the [MIT License](LICENSE). All components are open source: Spring Boot, FastAPI, React (Apache-2.0/MIT); PostgreSQL +
pgvector (PostgreSQL); Redis 8 (AGPL-3.0 option, used unmodified); RabbitMQ (MPL-2.0); Mailpit (MIT);
aio-pika (Apache-2.0); Prometheus, Alertmanager (Apache-2.0); Loki, Grafana (AGPL-3.0, used unmodified);
Ollama (MIT); Qwen2.5 and nomic-embed-text (Apache-2.0).
All demo data, logs and past incidents are synthetic.
