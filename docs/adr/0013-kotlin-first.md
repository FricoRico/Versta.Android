# VADR-0013: Start in Kotlin and justify native work

**Status:** Accepted · **Origin:** Retrospective · **Implementation:** Implemented

## Context

Kotlin integrates with Android lifecycles, coroutines and JVM tests. Inference
libraries, pixel processing and tight compute loops may benefit from native
implementations, at the cost of more toolchains and manual resource lifetimes.

## Decision

Use Kotlin for application logic and orchestration. Use native code to
integrate native libraries or address a concrete performance constraint.
Cross JNI at the level of a meaningful unit of work. For example, Kotlin
tokenizes Supertonic input and native code runs the four stages for a chunk.

## Consequences

Coarse calls reduce marshalling overhead. A blocking call can outlive its
request, so run it off the main thread and handle [late results](0033-speech-requests.md).
Measure the whole path before moving more logic across JNI.

**Evidence:** `14315eb`, `ae7092f`,
[Supertonic adapter](../../app/src/main/java/app/versta/translate/adapter/outbound/Supertonic3Inference.kt),
[engine](../../app/native/jni/src/supertonic_engine.cc).
