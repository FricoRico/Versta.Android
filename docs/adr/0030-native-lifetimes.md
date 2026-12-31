# VADR-0030: Protect native resources during concurrent calls and close

**Status:** Proposed · **Origin:** Retrospective · **Implementation:** Partial

## Context

Language detection could look up a handle on a worker while another thread
modified the registry. The original implementation crashed during stress
testing. Model swaps and closing a screen can also overlap blocking calls.

## Decision

Use opaque handles with zero reserved for invalid state. Synchronize registry
operations and reject unknown handles without inserting entries. Keep the
resource alive through the last call, either by serializing teardown with
use or retaining a strong reference for the call. Protect mutable engine
state separately. End dependent sessions before releasing their models.

## Consequences

Removing a handle can prevent new work before an existing call finishes.
A lookup lock alone does not extend an object's lifetime after unlocking.
Test repeated close, use after close and overlapping calls. Kotlin ownership
must also guarantee cleanup; see [ViewModel ownership](0005-viewmodel-ownership.md).

**Evidence:** `1773976`,
[language detection](../../app/native/jni/src/language_detect.cc),
[Supertonic registry](../../app/native/jni/src/supertonic.cc),
[device stress tests](../../app/src/androidTest/java/app/versta/translate/bridge/utils/LanguageDetectTest.kt).
