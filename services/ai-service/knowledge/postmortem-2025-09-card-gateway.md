# Postmortem: card gateway latency (synthetic)

## Summary
payment latency rose to 2.3 s and about 25% of charges timed out. No deployment had happened. Logs showed "card-gateway: read timeout after 2000ms".

## Root cause
The external card gateway provider had a regional degradation.

## Resolution
Enabled the payment feature flag `fallback-gateway`, which routes authorisations to the secondary provider. Latency recovered immediately.

## Lessons
- Timeouts to an external dependency with no recent deploy point at the dependency, not our code.
- Rolling back an unrelated, healthy service does not help.
