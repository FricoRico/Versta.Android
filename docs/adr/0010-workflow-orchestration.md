# VADR-0010: Extract complex workflows from ViewModels

**Status:** Accepted · **Origin:** Retrospective · **Implementation:** Partial

## Context

Pivot translation, changing engine cache sizes and loading the right pair
must work together. Testing those rules through Android UI state obscures
which part failed.

## Decision

Keep presentation decisions and straightforward calls in ViewModels. Extract
multi-stage workflows with their own ordering, recovery or concurrency rules
into independently testable classes, preferably pure Kotlin. Use ports for
effects. Do not require a use-case class per repository method.

## Consequences

`TranslationOrchestrator` handles chaining and engine recreation while the
ViewModel exposes progress. Additional classes earn their place when they
can be tested for behavior independently, as with request replacement in
[speech synthesis](0033-speech-requests.md).

**Evidence:** `4c2b069`, `39e5d3f`,
[orchestrator](../../app/src/main/java/app/versta/translate/core/model/TranslationOrchestrator.kt),
[JVM tests](../../app/src/test/java/app/versta/translate/core/model/TranslationOrchestratorTest.kt).
