# ADR-005: Local open-weight LLM behind a provider-agnostic port

**Status:** accepted

## Context
The PoC must run at $0 with no commercial licenses. Incident data (logs, hostnames) is sensitive and should
not leave the environment by default.

## Decision
- Default: **Ollama** serving **Qwen2.5-3B-Instruct** (Apache-2.0) for reasoning and **nomic-embed-text**
  (Apache-2.0) for embeddings, on CPU.
- The application depends only on `LLMPort` / `EmbeddingPort`. An `OpenAICompatibleLLM` adapter lets you use a
  hosted free tier or a larger self-hosted model through configuration only.
- All text is redacted (secrets, tokens, emails, card numbers) before it reaches any model.

## Consequences
- Zero cost and no data egress. Slower: 1–3 min to a hypothesis on a laptop CPU.
- Smaller models are less accurate. The eval harness (`scripts/eval.sh`) measures this against the rule-based
  baseline so the trade-off is quantified, not assumed.
- Moving to `qwen2.5:7b` needs about 10 GB of WSL memory; it is a one-line `.env` change.
