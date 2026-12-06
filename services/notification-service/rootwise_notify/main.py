"""notification-service: consumes notification events from RabbitMQ and delivers them
to email (SMTP) and the in-app feed (Redis). Serves the feed for the web UI's bell.
The feed endpoint sits behind nginx, which authenticates each request against
incident-service (auth_request), so this service holds no credentials of its own."""
from __future__ import annotations

import asyncio
import contextlib
import logging
from contextlib import asynccontextmanager

import redis
from fastapi import FastAPI, Query, Response
from prometheus_client import CONTENT_TYPE_LATEST, generate_latest

from rootwise_notify.adapters.email import EmailChannel
from rootwise_notify.adapters.rabbit import NotificationConsumer
from rootwise_notify.adapters.redis_store import InAppChannel, RedisLedger
from rootwise_notify.application.deliver import DeliverNotification
from rootwise_notify.config import load_settings

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s - %(message)s")
logging.getLogger("aio_pika").setLevel(logging.WARNING)
logging.getLogger("aiormq").setLevel(logging.WARNING)

settings = load_settings()
state: dict = {}


@asynccontextmanager
async def lifespan(_app: FastAPI):
    client = redis.Redis.from_url(settings.redis_url, decode_responses=True, socket_timeout=5)
    inapp = InAppChannel(client, settings.feed_size)
    email = EmailChannel(settings.smtp_host, settings.smtp_port, settings.mail_from, settings.mail_to)
    deliver = DeliverNotification({"email": email, "inapp": inapp}, RedisLedger(client),
                                  settings.throttle_seconds, settings.dedup_ttl_seconds)
    consumer = NotificationConsumer(settings, deliver)
    task = asyncio.create_task(consumer.run())
    state.update(feed=inapp, consumer=consumer)
    yield
    task.cancel()
    with contextlib.suppress(asyncio.CancelledError):
        await task
    client.close()


app = FastAPI(title="Rootwise notification-service", lifespan=lifespan)


@app.get("/api/notifications")
def recent(limit: int = Query(30, ge=1, le=200)) -> dict:
    return {"items": state["feed"].recent(limit)}


@app.get("/health")
def health() -> dict:
    return {"status": "ok", "rabbitmq": "connected" if state["consumer"].connected else "connecting"}


@app.get("/metrics")
def metrics() -> Response:
    return Response(generate_latest(), media_type=CONTENT_TYPE_LATEST)
