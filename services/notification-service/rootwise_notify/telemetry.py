"""Prometheus metrics for notification delivery."""
from prometheus_client import Counter, Histogram

OUTCOMES = Counter("rootwise_notifications", "Notification deliveries by channel and outcome",
                   ["channel", "outcome"])  # sent | duplicate | throttled | retried | parked
DELIVERY_SECONDS = Histogram("rootwise_notification_delivery_seconds", "Time to deliver to a channel", ["channel"],
                             buckets=(0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10))
