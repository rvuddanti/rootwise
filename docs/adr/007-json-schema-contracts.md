# ADR-007: JSON Schema contracts validated by both test suites

**Status:** accepted

## Context
Two languages exchange events. Drift (a renamed field, a changed enum) would break the system silently at
runtime. Pact gives consumer-driven contracts but needs a broker.

## Decision
- Event shapes live in `contracts/events/*.schema.json` (JSON Schema 2020-12), with an AsyncAPI document over them.
- Java tests serialise every event incident-service publishes and validate it against the schema. They also parse
  sample events in `contracts/samples/`.
- Python tests run the pipeline on every eval fixture and validate every published event against the schema.

## Consequences
- A breaking change fails CI on whichever side broke it.
- No broker to run. Move to Pact if more consumers appear or teams need independent release cadences.
