"""Composition root and HTTP surface (health + metrics). The work happens in a
background stream worker."""
from __future__ import annotations

import logging
import threading
from contextlib import asynccontextmanager
from pathlib import Path

import httpx
import redis
from fastapi import FastAPI, Response
from prometheus_client import CONTENT_TYPE_LATEST, generate_latest

from rootwise_ai.adapters.incident_api import IncidentApiDeployments
from rootwise_ai.adapters.llm import OllamaEmbedder, OllamaLLM, OpenAICompatibleLLM
from rootwise_ai.adapters.loki import LokiLogs
from rootwise_ai.adapters.postgres import PgStore
from rootwise_ai.adapters.prometheus import PrometheusMetrics
from rootwise_ai.adapters.redis_streams import INCIDENTS, StreamPublisher, StreamWorker
from rootwise_ai.application.analyze_incident import AnalysisSettings, AnalyzeIncident, event_id
from rootwise_ai.application.postmortem import DraftPostmortem
from rootwise_ai.application.reasoning import LLMReasoner
from rootwise_ai.config import Settings, load_settings

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s - %(message)s")
log = logging.getLogger("rootwise_ai")

state: dict = {"worker": None, "seeded": False, "settings": None}


def seed_knowledge(store: PgStore, embedder: OllamaEmbedder, directory: str, stop: threading.Event) -> None:
    """Index runbooks and past postmortems once the embedding model is available."""
    while not stop.is_set():
        try:
            if store.count() > 0:
                state["seeded"] = True
                return
            docs = sorted(Path(directory).glob("*.md"))
            for path in docs:
                text = path.read_text(encoding="utf-8")
                title = next((line.lstrip("# ").strip() for line in text.splitlines() if line.startswith("#")), path.stem)
                kind = "runbook" if path.stem.startswith("runbook") else "postmortem"
                store.add(kind, title, text, embedder.embed([text], "document")[0])
            state["seeded"] = True
            log.info("seeded knowledge base with %d documents", len(docs))
            return
        except Exception as e:  # noqa: BLE001 - Ollama may still be pulling the model
            log.info("knowledge seeding not possible yet (%s), retrying in 20s", e)
            stop.wait(20)


def build_and_run(settings: Settings, stop: threading.Event) -> None:
    http = httpx.Client()
    store = PgStore(settings.db_dsn, settings.embed_dim)
    while not stop.is_set():
        try:
            store.migrate()
            break
        except Exception as e:  # noqa: BLE001
            log.info("waiting for Postgres (%s)", e)
            stop.wait(3)

    embedder = OllamaEmbedder(settings.ollama_url, settings.embed_model, http)
    if settings.llm_provider == "openai" and settings.openai_base_url:
        llm = OpenAICompatibleLLM(settings.openai_base_url, settings.openai_api_key, settings.openai_model, http)
    else:
        llm = OllamaLLM(settings.ollama_url, settings.llm_model, http, settings.num_ctx, settings.llm_timeout_s)

    client = redis.Redis.from_url(settings.redis_url, decode_responses=True, socket_timeout=15)
    publisher = StreamPublisher(client)
    analyze = AnalyzeIncident(
        metrics=PrometheusMetrics(settings.prometheus_url, settings.services, http),
        logs=LokiLogs(settings.loki_url, settings.services, http),
        deployments=IncidentApiDeployments(settings.incident_api_url, settings.incident_api_user,
                                           settings.incident_api_password, http),
        knowledge=store,
        embedder=embedder,
        reasoner=LLMReasoner(llm, settings.services),
        checkpoints=store,
        publisher=publisher,
        settings=AnalysisSettings(settings.services, settings.flags, settings.analysis_mode),
    )
    postmortem = DraftPostmortem(llm=llm, embedder=embedder, knowledge=store, checkpoints=store,
                                 publisher=publisher, use_llm=settings.analysis_mode == "llm")

    def poison(incident_id: str, reason: str) -> None:
        if incident_id:
            publisher.publish("AnalysisFailed", incident_id, {"reason": reason}, event_id(incident_id, "failed"))

    threading.Thread(target=seed_knowledge, args=(store, embedder, settings.knowledge_dir, stop), daemon=True).start()
    worker = StreamWorker(client, INCIDENTS, "ai-service", settings.consumer_name, {
        "IncidentOpened": analyze.run,
        "IncidentResolved": postmortem.run,
    }, poison)
    state["worker"] = worker
    worker.run(stop)


@asynccontextmanager
async def lifespan(_app: FastAPI):
    settings = load_settings()
    state["settings"] = settings
    stop = threading.Event()
    threading.Thread(target=build_and_run, args=(settings, stop), daemon=True, name="stream-worker").start()
    yield
    stop.set()


app = FastAPI(title="Rootwise ai-service", lifespan=lifespan)


@app.get("/health")
def health() -> dict:
    worker = state["worker"]
    settings: Settings | None = state["settings"]
    return {
        "status": "ok",
        "consumer": bool(worker and worker.alive),
        "knowledgeSeeded": state["seeded"],
        "mode": settings.analysis_mode if settings else None,
        "model": settings.llm_model if settings else None,
    }


@app.get("/metrics")
def metrics() -> Response:
    return Response(generate_latest(), media_type=CONTENT_TYPE_LATEST)
