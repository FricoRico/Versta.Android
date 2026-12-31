# VADR-0002: Use LeanMT with Firefox translation models

**Status:** Accepted · **Origin:** Retrospective · **Implementation:** Implemented

## Context

The maintainer observed better and more consistent translation quality and
speed with Firefox models than with the previous OpusMT pipeline. LeanMT was
developed to improve slimt performance on Android, particularly ARM64.
The recollection of roughly 1 s versus 100 ms per paragraph is anecdotal,
not a benchmark or latency guarantee.

## Decision

Run Firefox translation models through LeanMT behind `TranslationInference`.
Keep model selection and optional [pivot translation](0026-pivot-translation.md)
independent of the engine implementation.

## Consequences

We take on native builds, compatible model bundles and explicit engine
lifetimes. Compare replacement engines on the same devices, language pairs
and inputs; faster inference alone would not justify a drop in quality.

**Evidence:** `e3673e3`, `1fdda4d`,
[BergamotTinyInference](../../app/src/main/java/app/versta/translate/adapter/outbound/BergamotTinyInference.kt).
