#!/bin/bash
# Creates one database role and one schema per service. Each service owns its
# schema and cannot read the other's tables (see docs/adr/004).
set -euo pipefail

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<SQL
CREATE EXTENSION IF NOT EXISTS vector;

CREATE ROLE incident_svc LOGIN PASSWORD '${INCIDENT_DB_PASSWORD}';
CREATE ROLE ai_svc LOGIN PASSWORD '${AI_DB_PASSWORD}';

CREATE SCHEMA incident AUTHORIZATION incident_svc;
CREATE SCHEMA ai AUTHORIZATION ai_svc;

ALTER ROLE incident_svc SET search_path = incident;
ALTER ROLE ai_svc SET search_path = ai, public;

REVOKE ALL ON SCHEMA incident FROM PUBLIC;
REVOKE ALL ON SCHEMA ai FROM PUBLIC;
SQL
