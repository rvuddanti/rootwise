# Postmortem: payment latency after 2.1.0 release (synthetic)

## Summary
payment p99 latency rose from 60 ms to 1.4 s within two minutes of deploying payment 2.1.0. checkout latency rose with it because checkout calls payment synchronously.

## Root cause
A new fraud-check step serialised the full risk payload on every charge. The extra CPU work added more than a second per request.

## Resolution
Rolled payment back to 2.0.9. Latency recovered within one minute.

## Lessons
- When latency rises on a service right after its own deploy, roll back first and investigate after.
- checkout latency alerts during payment incidents are a downstream symptom, not a second root cause.
