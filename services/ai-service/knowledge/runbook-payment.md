# Runbook: payment service

payment charges cards through the external card gateway.

- Latency right after a payment deploy: roll back payment to the previous version.
- "card-gateway: read timeout" without a recent deploy: enable flag `fallback-gateway` on payment.
- Never restart payment to fix gateway latency; the gateway is external.
