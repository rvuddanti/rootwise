# Build context: repository root (tests need ../../contracts).
# Stage order matters for the classic (non-BuildKit) builder: `runtime` comes before
# `test` so that `--target runtime` never runs the test suite.
FROM python:3.12-slim AS base
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 PIP_DISABLE_PIP_VERSION_CHECK=1
WORKDIR /app
COPY services/ai-service/requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY services/ai-service/rootwise_ai ./rootwise_ai
COPY services/ai-service/knowledge ./knowledge
COPY services/ai-service/evals ./evals

FROM base AS runtime
RUN useradd --system --uid 10001 app
USER 10001
EXPOSE 8000
CMD ["uvicorn", "rootwise_ai.main:app", "--host", "0.0.0.0", "--port", "8000", "--no-access-log"]

FROM base AS test
COPY services/ai-service/requirements-dev.txt services/ai-service/pyproject.toml ./
RUN pip install --no-cache-dir -r requirements-dev.txt
COPY contracts /contracts
COPY services/ai-service/tests ./tests
ENV CONTRACTS_DIR=/contracts
# Unit + contract tests, then the offline eval gate in no-LLM mode (CI has no model).
RUN python -m pytest -q && python -m evals.run_evals --mode heuristic --min-top1 0.8 --min-action 0.8
