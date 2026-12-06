# ADR-003: Transactional outbox + Redis Streams, at-least-once with idempotent consumers

**Status:** accepted (transport changed from Valkey to Redis 8 by ADR-008; the design is unchanged)

## Context
Incident state changes and the events announcing them must never diverge: an incident without its
`IncidentOpened` event would never be analysed. Kafka is the usual answer but needs about 1 GB of RAM, more than this
single-node budget allows.

## Decision
- incident-service writes events to an `outbox` table in the same transaction as the state change. A relay
  publishes them to **Redis Streams** and marks them published.
- Consumers use consumer groups, acknowledge only after processing, and replay their own pending entries on start.
- Delivery is at-least-once. Consumers de-duplicate on `eventId` (`processed_events` table). ai-service
  derives event ids deterministically (UUIDv5 of incident + step) and checkpoints each step, so redelivery
  resumes instead of repeating work.
- The same outbox also carries notification requests. Rows whose destination starts with `amqp:` go to
  RabbitMQ through a second relay (ADR-008), so a broker outage on one side never blocks the other.

## Consequences
- No lost or phantom events, including across crashes.
- Redis Streams have no partitioning or long retention. Fine for one node; replace the adapter with Kafka
  when scaling out (no domain or application code changes).
