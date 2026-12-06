# Postmortem: inventory connection pool exhaustion (synthetic)

## Summary
inventory returned HTTP 500 for 12 minutes. Logs showed "HikariPool-1 - Connection is not available, request timed out". checkout failed orders because reservations failed.

## Root cause
A batch job leaked database connections by not closing them on an error path. The pool of 10 connections was exhausted.

## Resolution
Restarted inventory to reset the pool, then disabled the batch job and shipped a fix.

## Lessons
- Pool exhaustion shows as "Connection is not available" and "Connection leak detection" warnings.
- A restart is a safe short-term mitigation; the leak must still be fixed.
