# VADR-0014: Allow specialized engines with demonstrated benefits

**Status:** Accepted · **Origin:** Retrospective · **Implementation:** Implemented

## Context

Translation and speech recognition may benefit from task-specific decoding,
optimized kernels or model support outside a [general runtime](0011-mnn.md).
Each additional engine introduces dependencies, ABI work and maintenance.

## Decision

Use specialized engines when improvements in quality, latency, memory or
capability justify their cost. Keep them behind replaceable ports. Distinguish
an evaluation build from a production switch: LeanMT handles translation, and
TinyASR handles dictation and conversation, having replaced Whisper after the
comparison recorded under Evidence.

## Consequences

An engine comparison should use representative devices and equivalent inputs,
including the cost of packaging and loading. Linking a candidate or decoding
one sample does not select it for users.

**Evidence:** `e3673e3`, `05c258c`, `aaf01fd`,
[production wiring](../../app/src/main/java/app/versta/translate/MainApplication.kt),
[TinyASR bridge test](../../app/src/androidTest/java/app/versta/translate/bridge/tinyasr/TinyAsrTest.kt).
As a historical datapoint on `5c45b4f0` (Redroid ARM64 Android 13, the 11 s JFK
clip, four threads with Whisper's VAD capped at two, load excluded), the
TinyASR `en-es-it-pt` pack transcribed in a median 108.326 ms against Whisper
Small `small-q8_0` at 496.382 ms. It records one measured comparison, not a
guarantee for other devices or packs.
