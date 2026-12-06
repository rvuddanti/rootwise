"""RabbitMQ adapter: topology, consumers, retry and parking.

Topology (declared here, idempotently; the consumer owns its queues):

  rootwise.notifications (topic, alternate-exchange -> .unrouted)
     |-- approval_required.#, failed.#, resolved.#, opened.critical.#, digest.#  -> notify.email
     |-- opened.#, approval_required.#, executed.#, failed.#, resolved.#         -> notify.inapp
  rootwise.notifications.unrouted (fanout) -> notify.unrouted   (nothing is ever silently dropped)

  notify.<ch> --reject--> rootwise.notifications.retry (direct) -> notify.<ch>.retry
  notify.<ch>.retry (x-message-ttl) --expire--> default exchange -> notify.<ch>   (delayed retry)
  after N attempts: republished to notify.parking (parking lot) and acked

Messages are acked only after the channel accepted them (manual acks, prefetch-bounded),
so a crash mid-delivery means redelivery, which the Redis ledger de-duplicates.
"""
from __future__ import annotations

import asyncio
import logging
from functools import partial

import aio_pika
from aio_pika import DeliveryMode, ExchangeType, Message
from aio_pika.abc import AbstractChannel, AbstractIncomingMessage

from rootwise_notify import telemetry
from rootwise_notify.application.deliver import DeliverNotification
from rootwise_notify.application.retry import previous_failures, should_park
from rootwise_notify.config import Settings
from rootwise_notify.domain import InvalidMessage, parse

log = logging.getLogger(__name__)

EXCHANGE = "rootwise.notifications"
UNROUTED_EXCHANGE = "rootwise.notifications.unrouted"
RETRY_EXCHANGE = "rootwise.notifications.retry"
UNROUTED_QUEUE = "notify.unrouted"
PARKING_QUEUE = "notify.parking"

BINDINGS: dict[str, list[str]] = {
    "email": ["approval_required.#", "failed.#", "resolved.#", "opened.critical.#", "digest.#"],
    "inapp": ["opened.#", "approval_required.#", "executed.#", "failed.#", "resolved.#"],
}


def queue_name(channel: str) -> str:
    return f"notify.{channel}"


async def declare_topology(ch: AbstractChannel, retry_delay_ms: int) -> dict:
    unrouted = await ch.declare_exchange(UNROUTED_EXCHANGE, ExchangeType.FANOUT, durable=True)
    exchange = await ch.declare_exchange(EXCHANGE, ExchangeType.TOPIC, durable=True,
                                         arguments={"alternate-exchange": UNROUTED_EXCHANGE})
    retry = await ch.declare_exchange(RETRY_EXCHANGE, ExchangeType.DIRECT, durable=True)
    await (await ch.declare_queue(UNROUTED_QUEUE, durable=True)).bind(unrouted)
    await ch.declare_queue(PARKING_QUEUE, durable=True)
    queues = {}
    for name, patterns in BINDINGS.items():
        qn = queue_name(name)
        q = await ch.declare_queue(qn, durable=True, arguments={
            "x-dead-letter-exchange": RETRY_EXCHANGE, "x-dead-letter-routing-key": qn})
        for pattern in patterns:
            await q.bind(exchange, routing_key=pattern)
        delay = await ch.declare_queue(f"{qn}.retry", durable=True, arguments={
            "x-message-ttl": retry_delay_ms, "x-dead-letter-exchange": "", "x-dead-letter-routing-key": qn})
        await delay.bind(retry, routing_key=qn)
        queues[name] = q
    return queues


class NotificationConsumer:
    def __init__(self, settings: Settings, deliver: DeliverNotification):
        self.settings = settings
        self.deliver = deliver
        self.connected = False

    async def run(self) -> None:
        """Connects, declares the topology and consumes until cancelled; reconnects on failure."""
        while True:
            try:
                connection = await aio_pika.connect_robust(self.settings.rabbitmq_url, timeout=10)
                async with connection:
                    ch = await connection.channel(publisher_confirms=True)
                    await ch.set_qos(prefetch_count=self.settings.prefetch)
                    queues = await declare_topology(ch, self.settings.retry_delay_ms)
                    for name, q in queues.items():
                        await q.consume(partial(self._handle, ch, name))
                    self.connected = True
                    log.info("consuming %s", ", ".join(queue_name(n) for n in queues))
                    await asyncio.Future()  # until cancelled; the robust connection reconnects by itself
            except asyncio.CancelledError:
                self.connected = False
                raise
            except Exception as e:  # noqa: BLE001 - broker not up yet, or connection lost before robust mode
                self.connected = False
                log.warning("RabbitMQ unavailable (%s), retrying in 5s", e)
                await asyncio.sleep(5)

    async def _handle(self, ch: AbstractChannel, name: str, message: AbstractIncomingMessage) -> None:
        try:
            n = parse(message.body)
        except InvalidMessage as e:
            await self._park(ch, message, name, f"poison: {e}", attempt=1)
            return
        attempt = previous_failures(message.headers, queue_name(name)) + 1
        try:
            with telemetry.DELIVERY_SECONDS.labels(name).time():
                outcome = await asyncio.to_thread(self.deliver, name, n)
            await message.ack()
            telemetry.OUTCOMES.labels(name, outcome.value).inc()
        except Exception as e:  # noqa: BLE001 - any channel failure is retried, then parked
            if should_park(attempt, self.settings.max_attempts):
                await self._park(ch, message, name, f"{type(e).__name__}: {e}", attempt)
            else:
                log.warning("%s delivery of %s failed (attempt %d/%d), retrying in %ds: %s", name, n.event_id, attempt,
                            self.settings.max_attempts, self.settings.retry_delay_ms // 1000, e)
                await message.reject(requeue=False)  # -> retry exchange -> delay queue -> back
                telemetry.OUTCOMES.labels(name, "retried").inc()

    async def _park(self, ch: AbstractChannel, message: AbstractIncomingMessage, name: str, reason: str,
                    attempt: int) -> None:
        log.error("parking %s message %s after %d attempt(s): %s", name, message.message_id, attempt, reason)
        await ch.default_exchange.publish(Message(
            message.body, content_type=message.content_type, message_id=message.message_id,
            delivery_mode=DeliveryMode.PERSISTENT,
            headers={"x-rootwise-channel": name, "x-rootwise-reason": reason[:500], "x-rootwise-attempts": attempt,
                     "x-rootwise-routing-key": message.routing_key or ""}), routing_key=PARKING_QUEUE)
        await message.ack()  # only after the parking lot confirmed it (publisher confirms)
        telemetry.OUTCOMES.labels(name, "parked").inc()
