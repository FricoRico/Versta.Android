# VADR-0027: Omit a stop control for short text translations

**Status:** Proposed · **Origin:** Retrospective · **Implementation:** Implemented

## Context

The earlier translation stop action invoked a no-op. At the sub-200 ms
latency cited in the removal decision, users could rarely press it before
the result appeared. This was a workload observation, not an SLA.

## Decision

Keep the interactive text translation port and orchestrator free of a
user-facing cancel operation for these short requests. Remove controls
that suggest the engine can interrupt work it cannot stop.

## Consequences

UI lifetimes and superseded results still need handling. The decision does
not cover downloads, speech playback or camera sessions. Revisit for long
documents, slower devices or evidence of sustained user-visible waits.

**Evidence:** `3ca467a` (legacy ADR-0001 R1.7),
[translation port](../../app/src/main/java/app/versta/translate/adapter/outbound/TranslationInference.kt),
[orchestrator](../../app/src/main/java/app/versta/translate/core/model/TranslationOrchestrator.kt).
