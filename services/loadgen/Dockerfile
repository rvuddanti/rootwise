FROM python:3.12-slim
RUN useradd --system --uid 10001 app
WORKDIR /app
COPY loadgen.py chaos.py ./
USER 10001
ENV PYTHONUNBUFFERED=1
CMD ["python", "/app/loadgen.py"]
