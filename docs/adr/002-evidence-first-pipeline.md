# ADR-002: Evidence-first pipeline instead of an open-ended agent loop

**Status:** accepted

## Context
A ReAct-style loop where the model chooses which tools to call is flexible, but small CPU-hosted models
(3B–7B) are unreliable at multi-turn tool use. Each extra turn also costs 20–60 s on CPU.

## Decision
Code runs the tools in a fixed order (metrics, logs, deploys, knowledge). The model gets **one** call to reason
over numbered evidence and pick from a **closed list of candidate actions** built in code. Its output is
schema-constrained and validated, with one retry. On failure, a rule-based ranker answers instead.

## Consequences
- Predictable latency and cost: one LLM call per incident, with budgets set via `num_ctx` / `num_predict`.
- The model cannot invent actions or call tools; it can only rank, explain and cite.
- The JSON Schema is built per request and **closed over the ids that exist**: evidence ids, service names and
  candidate action ids are enums, and arrays are bounded (at most 3 hypotheses and 4 citations each). Ollama compiles
  it into a decoding grammar, so the model cannot emit an unknown id. In testing, an unbounded `evidence` array made
  qwen2.5:3b loop ("E12", "E13", ... "E161") until the token limit and truncate its JSON. Closing the schema cut that
  call from 133 s, ending invalid, to 28 s, ending valid. Validation still re-checks everything, for providers that
  ignore the schema.
- Less flexible for novel failure modes. Adding a tool means adding a pipeline step.
- Revisit when running larger models or a hosted model with reliable tool calling. The ports already
  support a tool-calling loop.
