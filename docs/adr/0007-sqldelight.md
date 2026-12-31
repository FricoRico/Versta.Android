# VADR-0007: Own relational queries with SQLDelight

**Status:** Accepted · **Origin:** Retrospective · **Implementation:** Implemented

## Context

Language pairs, installed models and voices have relationships and must
sometimes change together. The reason for choosing SQLDelight over Room
was direct control over SQL and schema evolution.

## Decision

Write named queries in `.sq` files. Use SQLDelight's generated APIs through
`DatabaseContainer` and map rows to domain values in repository implementations.
Group dependent writes in transactions.

## Consequences

SQL remains reviewable and generated query types catch mismatches at build
time. We own query performance, [upgrades](0028-database-migrations.md)
and real-driver tests. User preferences have a [separate store](0008-preferences.md).

**Evidence:** [schema and queries](../../app/src/main/java/app/versta/translate/database/sqldelight),
[LanguageDatabaseRepository](../../app/src/main/java/app/versta/translate/adapter/outbound/LanguageDatabaseRepository.kt).
