CREATE TABLE incidents (
    id              uuid PRIMARY KEY,
    title           text        NOT NULL,
    primary_service text        NOT NULL,
    severity        text        NOT NULL,
    status          text        NOT NULL,
    opened_at       timestamptz NOT NULL,
    updated_at      timestamptz NOT NULL,
    resolved_at     timestamptz,
    analysis        jsonb,
    postmortem      text
);
CREATE INDEX incidents_opened_at ON incidents (opened_at DESC);

CREATE TABLE alerts (
    incident_id uuid        NOT NULL REFERENCES incidents (id),
    fingerprint text        NOT NULL,
    alertname   text        NOT NULL,
    service     text        NOT NULL,
    severity    text,
    summary     text,
    status      text        NOT NULL,
    starts_at   timestamptz NOT NULL,
    ends_at     timestamptz,
    PRIMARY KEY (incident_id, fingerprint)
);
CREATE INDEX alerts_firing ON alerts (fingerprint) WHERE status = 'FIRING';

CREATE TABLE agent_steps (
    id          bigserial PRIMARY KEY,
    incident_id uuid        NOT NULL REFERENCES incidents (id),
    step        text        NOT NULL,
    status      text        NOT NULL,
    summary     text        NOT NULL,
    duration_ms bigint,
    recorded_at timestamptz NOT NULL
);
CREATE INDEX agent_steps_incident ON agent_steps (incident_id, id);

CREATE TABLE remediation_proposals (
    id             uuid PRIMARY KEY,
    incident_id    uuid        NOT NULL REFERENCES incidents (id),
    action         text        NOT NULL,
    target_service text        NOT NULL,
    parameter      text,
    rationale      text,
    status         text        NOT NULL,
    status_reason  text,
    decided_by     text,
    decided_at     timestamptz,
    created_at     timestamptz NOT NULL
);
CREATE INDEX proposals_incident ON remediation_proposals (incident_id, created_at);

CREATE TABLE deployments (
    id               bigserial PRIMARY KEY,
    service          text        NOT NULL,
    version          text        NOT NULL,
    previous_version text,
    deployed_by      text        NOT NULL,
    deployed_at      timestamptz NOT NULL
);
CREATE INDEX deployments_service ON deployments (service, deployed_at DESC);

CREATE TABLE outbox (
    id           uuid PRIMARY KEY,
    stream       text        NOT NULL,
    event_type   text        NOT NULL,
    payload      jsonb       NOT NULL,
    created_at   timestamptz NOT NULL,
    published_at timestamptz
);
CREATE INDEX outbox_unpublished ON outbox (created_at) WHERE published_at IS NULL;

CREATE TABLE processed_events (
    event_id     uuid PRIMARY KEY,
    processed_at timestamptz NOT NULL
);

CREATE TABLE audit_log (
    id          bigserial PRIMARY KEY,
    at          timestamptz NOT NULL,
    actor       text        NOT NULL,
    action      text        NOT NULL,
    incident_id uuid,
    detail      text
);

-- Baseline versions currently running in the demo system (so rollbacks have history).
INSERT INTO deployments (service, version, previous_version, deployed_by, deployed_at) VALUES
    ('checkout',  '1.8.0', '1.7.9', 'ci-pipeline', now() - interval '1 day'),
    ('payment',   '2.3.0', '2.2.7', 'ci-pipeline', now() - interval '1 day'),
    ('inventory', '3.1.4', '3.1.3', 'ci-pipeline', now() - interval '1 day');
