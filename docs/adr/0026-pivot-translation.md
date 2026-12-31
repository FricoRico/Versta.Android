# VADR-0026: Prefer direct translation and allow one pivot

**Status:** Proposed · **Origin:** Retrospective · **Implementation:** Partial

## Context

A device may have models from A to B and B to C but none from A to C.
Chaining two translations expands coverage at the cost of memory, latency
and possible compounding errors.

## Decision

Use the direct installed model when available. Otherwise, when pivoting is
enabled, choose two installed directions with one common intermediate language.
Run the first translation into the second. Report the pair unavailable if
there is no permitted route.

## Consequences

Users can disable pivoting. Both legs must agree on the same intermediary;
two independent first-match searches can disagree when multiple routes
exist. Unload the intermediate model when returning to a direct pair.

**Evidence:** `979207c`, `39e5d3f`,
[route selection](../../app/src/main/java/app/versta/translate/adapter/outbound/LanguageDatabaseRepository.kt),
[execution](../../app/src/main/java/app/versta/translate/core/model/TranslationOrchestrator.kt).
