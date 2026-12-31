# VADR-0029: Use one JNI bridge for native engines

**Status:** Proposed · **Origin:** Retrospective · **Implementation:** Implemented

## Context

Different translation, speech and vision engines have different build systems
and APIs. Exposing every library directly to UI code would spread loading,
error handling and native lifetime rules throughout the app.

## Decision

Link native implementations into `app_versta_translate_bridge` per ABI.
Keep JNI bindings narrow, wrap private native calls in guarded Kotlin
classes and expose application capabilities through ports. Translate failure
signals at the boundary; never let C++ exceptions cross JNI.

## Consequences

Callers can substitute mocks without loading native code. A shared library
also couples link settings and symbol retention across features. Check release
shrinking when changing JNI names. Keep compute code independent of JNI where
practical so host tests can exercise it.

**Evidence:** `ae7092f`, `553f593`,
[native target](../../app/native/jni/CMakeLists.txt),
[Kotlin wrappers](../../app/src/main/java/app/versta/translate/bridge).
