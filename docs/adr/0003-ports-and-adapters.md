# VADR-0003: Use pragmatic ports and adapters

**Status:** Accepted · **Origin:** Retrospective · **Implementation:** Partial

## Context

The same translation behavior serves activities, the bubble and camera.
Android entry points, SQL drivers and native engines change independently
and make isolated tests costly when coupled to business logic.

## Decision

Use hexagonal architecture as a guide. Inbound adapters initiate work;
outbound ports describe capabilities. Keep interfaces beside their adapters
in `adapter/outbound` and inject them into consumers. Introduce a boundary
when it isolates an external dependency, varying behavior or meaningful test
substitute. Avoid layers that only forward arguments.

## Consequences

Core logic can run with memory-backed or fake implementations. Package
placement alone cannot enforce the boundary: [domain dependencies](0006-domain-independence.md)
and [workflow ownership](0010-workflow-orchestration.md) still need review.

**Evidence:** [TranslationInference](../../app/src/main/java/app/versta/translate/adapter/outbound/TranslationInference.kt),
[TranslationMockInference](../../app/src/main/java/app/versta/translate/adapter/outbound/TranslationMockInference.kt),
`4c2b069`.
