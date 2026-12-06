# ADR-008: Redis 8 for streams, cache and ledgers; RabbitMQ for notifications

**Status:** accepted

## Context
Rootwise needed reports (aggregates over months of incidents) and notifications (email to on-call, an in-app
feed). Each puts a different load on the infrastructure:

- Reports are read-heavy, identical for every viewer and take hundreds of milliseconds over 5,000 incidents.
  They tolerate being up to a minute stale.
- Notifications fan out to channels with different reliability. SMTP fails, and must be retried with a delay
  and not in a hot loop. A message that can never be delivered must go somewhere a human can see it. One
  event may go to several channels, and which ones depends on its kind and severity.

Domain events (ADR-003) already flow through Redis-protocol Streams.

## Decision
1. **Redis 8 replaces Valkey**, used unmodified under its AGPLv3 license option. It keeps the
   $0 / OSI-licensed constraint. One Redis serves four roles, each with its own key prefix:
   - domain event streams (`rootwise.incidents`, `rootwise.analysis`);
   - report cache, cache-aside with a 60 s TTL (`rootwise:reports:summary:v1:<days>`); a Redis outage is a cache miss, never an error;
   - run-once guards: the daily digest takes `SET NX EX` on `rootwise:reports:digest:<date>`, so it is sent once even with several replicas;
   - the notification ledger and feed: `SET` per (channel, event) for idempotency, `SET NX` throttle keys
     owned by the event id, a capped `LPUSH`/`LTRIM` list for the in-app feed.
   `maxmemory-policy volatile-lru` evicts only keys with a TTL (cache, ledger), never the streams.
2. **RabbitMQ carries notifications**, not Redis Streams. RabbitMQ provides what this flow needs: topic
   routing (`<kind>.<severity>.<service>` bound per channel queue), dead-lettering, per-queue TTL for
   delayed retry, an alternate exchange for unroutable messages, publisher confirms and per-consumer
   prefetch. Building these on Streams would mean writing a broker.
3. Notification requests use the **same transactional outbox** as domain events. A second relay, a bulkhead,
   publishes rows with an `amqp:` destination and marks them only after the broker confirms them.
4. notification-service (Python) acks after delivery. On failure it rejects, and the message is
   dead-lettered to `notify.<ch>.retry` (TTL) and back. After N attempts (counted from `x-death`) the
   service republishes it to `notify.parking` and acks it. A malformed message is parked at once.

## Consequences
- Two brokers to run. The split follows the semantics: Streams carry replayable domain facts
  consumed by services, while RabbitMQ carries commands to deliver something to people, with routing and retry.
- Delivery is at-least-once end to end and effectively-once per channel through the Redis ledger. If the
  ledger key is evicted under memory pressure, a redelivered message can be sent again; this is preferred
  over losing it.
- The in-app feed endpoint has no user store. nginx authenticates each request against incident-service
  (`auth_request`), so one identity provider serves both services.
- Redis 8 is AGPLv3 here. Running it unmodified as a separate process places no obligation on Rootwise's code.
  Valkey (BSD) is a drop-in replacement if a permissive license is required: change the image only.
