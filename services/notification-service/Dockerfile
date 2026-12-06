# Build context: repository root (tests need ../../contracts).
# Stage order matters for the classic (non-BuildKit) builder: `runtime` comes before
# `test` so that `--target runtime` never runs the test suite.
FROM python:3.12-slim AS base
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 PIP_DISABLE_PIP_VERSION_CHECK=1
WORKDIR /app
COPY services/notification-service/requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY services/notification-service/rootwise_notify ./rootwise_notify

FROM base AS runtime
RUN useradd --system --uid 10001 app
USER 10001
EXPOSE 8000
CMD ["uvicorn", "rootwise_notify.main:app", "--host", "0.0.0.0", "--port", "8000", "--no-access-log"]

FROM base AS test
COPY services/notification-service/requirements-dev.txt services/notification-service/pyproject.toml ./
RUN pip install --no-cache-dir -r requirements-dev.txt
COPY contracts /contracts
COPY services/notification-service/tests ./tests
ENV CONTRACTS_DIR=/contracts
RUN python -m pytest -q
