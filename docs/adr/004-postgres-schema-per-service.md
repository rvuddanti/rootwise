# ADR-004: One PostgreSQL, one schema and one role per service; pgvector for retrieval

**Status:** accepted

## Context
Separate databases per service are the textbook choice but cost memory. A dedicated vector database
(Qdrant, Weaviate) adds another service for a corpus of tens of documents.

## Decision
- One PostgreSQL 17 instance with `pgvector`.
- Schema `incident` is owned by role `incident_svc`; schema `ai` is owned by role `ai_svc`. Neither role can read the other's schema.
- The knowledge base uses an HNSW cosine index on 768-dimension `nomic-embed-text` embeddings.

## Consequences
- Data ownership is enforced by the database, not by convention.
- Splitting into separate instances later is a connection-string change.
- pgvector is sufficient into the millions of vectors; a dedicated vector store is not justified here.
