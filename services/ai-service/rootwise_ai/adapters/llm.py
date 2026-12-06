"""LLM gateway adapters. The application depends only on LLMPort / EmbeddingPort, so the
provider is a configuration choice (see docs/adr/005)."""
from __future__ import annotations

from typing import Literal

import httpx

from rootwise_ai.application.ports import Completion


class OllamaLLM:
    """Local open-weight models served by Ollama."""

    def __init__(self, base_url: str, model: str, http: httpx.Client, num_ctx: int = 8192, timeout_s: float = 420):
        self.base_url = base_url.rstrip("/")
        self.model_name = model
        self.http = http
        self.num_ctx = num_ctx
        self.timeout_s = timeout_s

    def _chat(self, system: str, user: str, fmt: dict | None, num_predict: int) -> Completion:
        body: dict = {
            "model": self.model_name,
            "messages": [{"role": "system", "content": system}, {"role": "user", "content": user}],
            "stream": False,
            "options": {"temperature": 0.1, "num_ctx": self.num_ctx, "num_predict": num_predict},
        }
        if fmt is not None:
            body["format"] = fmt
        resp = self.http.post(f"{self.base_url}/api/chat", json=body, timeout=self.timeout_s)
        resp.raise_for_status()
        data = resp.json()
        return Completion(data["message"]["content"], data.get("prompt_eval_count", 0), data.get("eval_count", 0))

    def complete_json(self, system: str, user: str, schema: dict) -> Completion:
        return self._chat(system, user, schema, num_predict=900)

    def complete_text(self, system: str, user: str) -> Completion:
        return self._chat(system, user, None, num_predict=700)


class OpenAICompatibleLLM:
    """Any OpenAI-compatible endpoint (e.g. a free hosted tier). Optional; off by default."""

    def __init__(self, base_url: str, api_key: str, model: str, http: httpx.Client, timeout_s: float = 120):
        self.base_url = base_url.rstrip("/")
        self.api_key = api_key
        self.model_name = model
        self.http = http
        self.timeout_s = timeout_s

    def _chat(self, system: str, user: str, json_mode: bool) -> Completion:
        body: dict = {
            "model": self.model_name,
            "messages": [{"role": "system", "content": system}, {"role": "user", "content": user}],
            "temperature": 0.1,
        }
        if json_mode:
            body["response_format"] = {"type": "json_object"}
        resp = self.http.post(f"{self.base_url}/chat/completions", json=body,
                              headers={"Authorization": f"Bearer {self.api_key}"}, timeout=self.timeout_s)
        resp.raise_for_status()
        data = resp.json()
        usage = data.get("usage", {})
        return Completion(data["choices"][0]["message"]["content"], usage.get("prompt_tokens", 0), usage.get("completion_tokens", 0))

    def complete_json(self, system: str, user: str, schema: dict) -> Completion:
        return self._chat(system, user, json_mode=True)

    def complete_text(self, system: str, user: str) -> Completion:
        return self._chat(system, user, json_mode=False)


class OllamaEmbedder:
    def __init__(self, base_url: str, model: str, http: httpx.Client):
        self.base_url = base_url.rstrip("/")
        self.model = model
        self.http = http

    def embed(self, texts: list[str], kind: Literal["query", "document"]) -> list[list[float]]:
        prefix = "search_query: " if kind == "query" else "search_document: "
        resp = self.http.post(f"{self.base_url}/api/embed",
                              json={"model": self.model, "input": [prefix + t[:6000] for t in texts]}, timeout=120)
        resp.raise_for_status()
        return resp.json()["embeddings"]
