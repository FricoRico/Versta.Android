# VADR-0014: Allow specialized engines with demonstrated benefits

**Status:** Accepted · **Origin:** Retrospective · **Implementation:** Implemented

## Context

Translation and speech recognition may benefit from task-specific decoding,
optimized kernels or model support outside a [general runtime](0011-mnn.md).
Each additional engine introduces dependencies, ABI work and maintenance.

## Decision

Use specialized engines when improvements in quality, latency, memory or
capability justify their cost. Keep them behind replaceable ports. Distinguish
an evaluation build from a production switch: LeanMT handles translation,
Whisper handles dictation and conversation, and TinyASR is evaluation-only.

## Consequences

An engine comparison should use representative devices and equivalent inputs,
including the cost of packaging and loading. Linking a candidate or decoding
one sample does not select it for users.

**Evidence:** `e3673e3`, `05c258c`, `aaf01fd`,
[production wiring](../../app/src/main/java/app/versta/translate/MainApplication.kt),
[speech benchmark](../../app/src/androidTest/java/app/versta/translate/bridge/tinyasr/SpeechBenchmarkTest.kt).
