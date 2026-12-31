# VADR-0001: Wire dependencies explicitly

**Status:** Accepted · **Origin:** Retrospective · **Implementation:** Implemented

## Context

The maintainer found the setup and concepts of a DI framework disproportionate
to the needs of a single Android app. Tests and Compose previews also need to
replace model engines and storage without loading JNI or opening a database.

## Decision

Pass dependencies through constructors. Assemble production implementations
in the application composition root and supply fakes directly in tests and
previews. Keep construction of LeanMT services in `TranslationEngineManager`;
translation callers receive the inference port and a factory for recreation.

## Consequences

Dependencies are visible at call sites. We maintain the wiring and ownership
rules ourselves. Split unwieldy wiring by feature before adopting a framework;
reconsider if scope errors or repeated construction logic persist. Manual
wiring does not imply [application-scoped ViewModels](0005-viewmodel-ownership.md).

**Evidence:** [ApplicationModule](../../app/src/main/java/app/versta/translate/MainApplication.kt),
[TranslationEngineManager](../../app/src/main/java/app/versta/translate/adapter/outbound/TranslationEngineManager.kt),
`d7843e7` (legacy ADR-0001 R1.5).
