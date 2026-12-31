# VADR-0023: Distribute model bundles separately from the app

**Status:** Proposed · **Origin:** Retrospective · **Implementation:** Implemented

## Context

Users need different languages and capabilities. Bundling all weights would
make every installation pay the storage cost of the full catalog. Conversion
and quantization have different tooling requirements from Android inference.

## Decision

Prepare versioned bundles in Versta.Models. Ship metadata with the app,
obtain selected bundles through download or supported local import, and
register installed models in the local database. Match catalog and bundle
identities using the same normalized language codes and bundle versions.

## Consequences

Installed models work offline. An app and a bundle can be released separately,
but their contracts must remain compatible. For example, collapsing `zh-Hant`
to `zh` could match the wrong package even if both files load correctly.

**Evidence:** `0ec05a6`, `d94b190`, `b6d11a2`,
[language normalization](../../app/src/main/java/app/versta/translate/core/entity/LanguageCode.kt),
[bundle tests](../../app/src/test/java/app/versta/translate/core/entity/LanguageBundleDataTest.kt).
