"""Postgres adapter for the `ai` schema: analysis checkpoints and the pgvector knowledge base."""
from __future__ import annotations

import json

import psycopg

from rootwise_ai.domain.models import KnowledgeHit


def _vector(values: list[float]) -> str:
    return "[" + ",".join(f"{v:.6f}" for v in values) + "]"


class PgStore:
    def __init__(self, dsn: str, embed_dim: int = 768):
        self.dsn = dsn
        self.embed_dim = embed_dim

    def _conn(self) -> psycopg.Connection:
        return psycopg.connect(self.dsn, autocommit=True, connect_timeout=5)

    def migrate(self) -> None:
        with self._conn() as c:
            c.execute("""
                CREATE TABLE IF NOT EXISTS ai.analysis_runs (
                    incident_id uuid PRIMARY KEY,
                    state       jsonb       NOT NULL,
                    updated_at  timestamptz NOT NULL DEFAULT now()
                )""")
            c.execute(f"""
                CREATE TABLE IF NOT EXISTS ai.documents (
                    id         bigserial PRIMARY KEY,
                    kind       text        NOT NULL,
                    title      text        NOT NULL,
                    content    text        NOT NULL,
                    embedding  vector({self.embed_dim}) NOT NULL,
                    created_at timestamptz NOT NULL DEFAULT now()
                )""")
            c.execute("CREATE INDEX IF NOT EXISTS documents_embedding ON ai.documents USING hnsw (embedding vector_cosine_ops)")

    # CheckpointPort
    def load(self, incident_id: str) -> dict | None:
        with self._conn() as c:
            row = c.execute("SELECT state FROM ai.analysis_runs WHERE incident_id = %s", (incident_id,)).fetchone()
        return row[0] if row else None

    def save(self, incident_id: str, state: dict) -> None:
        with self._conn() as c:
            c.execute("""
                INSERT INTO ai.analysis_runs (incident_id, state, updated_at) VALUES (%s, %s::jsonb, now())
                ON CONFLICT (incident_id) DO UPDATE SET state = EXCLUDED.state, updated_at = now()""",
                      (incident_id, json.dumps(state)))

    # KnowledgePort
    def count(self) -> int:
        with self._conn() as c:
            return c.execute("SELECT count(*) FROM ai.documents").fetchone()[0]

    def add(self, kind: str, title: str, content: str, embedding: list[float]) -> None:
        with self._conn() as c:
            c.execute("INSERT INTO ai.documents (kind, title, content, embedding) VALUES (%s, %s, %s, %s::vector)",
                      (kind, title, content, _vector(embedding)))

    def search(self, embedding: list[float], k: int) -> list[KnowledgeHit]:
        vec = _vector(embedding)
        with self._conn() as c:
            rows = c.execute("""
                SELECT kind, title, content, 1 - (embedding <=> %s::vector) AS similarity
                FROM ai.documents ORDER BY embedding <=> %s::vector LIMIT %s""", (vec, vec, k)).fetchall()
        return [KnowledgeHit(kind, title, content, float(sim)) for kind, title, content, sim in rows]
