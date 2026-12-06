# Runbook: checkout service

checkout orchestrates an order: it reserves stock in inventory, then charges via payment. It has no database of its own.

- If checkout is slow or failing, first check inventory and payment. checkout problems are usually downstream symptoms.
- Logs like "slow downstream call to payment" or "downstream inventory returned HTTP 500" identify the upstream culprit.
- A NullPointerException in checkout right after a checkout deploy means the release is bad: roll back checkout.
