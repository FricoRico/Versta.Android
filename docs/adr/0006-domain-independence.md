# VADR-0006: Keep domain entities independent of Android

**Status:** Accepted · **Origin:** New · **Implementation:** Partial

## Context

Language identity and OCR geometry should be usable without an application
context, UI toolkit or device. Today `AutoDetectLanguage` resolves a string
via `MainApplication`, rendering helpers use Android graphics in `core/entity`,
and download task classes in the entity package implement `DownloadTask`
from `core/model`.

## Decision

Keep domain values and rules independent of Android, Compose, ViewModels and
the composition root. Resolve labels and drawables at the UI boundary.
Keep rendering objects and download scheduling in their respective adapters;
pass domain data across those boundaries.

## Consequences

Domain tests can run on the JVM. Conversion code belongs at boundaries;
moving rendering code need not copy frame buffers. Existing dependencies
are migration work, not precedents for new entities.

**Evidence:** [Language](../../app/src/main/java/app/versta/translate/core/entity/Language.kt),
[OcrBlockRender](../../app/src/main/java/app/versta/translate/core/entity/OcrBlockRender.kt),
[ExternalLanguageModel](../../app/src/main/java/app/versta/translate/core/entity/ExternalLanguageModel.kt).
