# VADR-0024: Embed model catalogs at build time

**Status:** Proposed · **Origin:** Retrospective · **Implementation:** Implemented

## Context

The app must list available models without contacting a registry at startup.
Fetching metadata on every Gradle invocation would also make a local rebuild
depend on registry availability.

## Decision

`getRemoteData` populates generated raw resources when catalog outputs are
missing. Package the [validated catalogs](0025-catalog-validation.md) and
read them through file-backed repositories. Exclude generated JSON from Git.
Use `-Pmodels.catalog.override` for a controlled registry source.

## Consequences

Catalog discovery works offline. A checkout with all outputs present reuses
them; changing the registry alone does not refresh them. A clean fetch can
return newer content for the same Git commit. Release checks must consider
the actual packaged snapshot.

**Evidence:** `1626b34` (legacy ADR-0001 R0.1),
[Gradle tasks](../../app/build.gradle.kts), [resource wiring](../../app/src/main/java/app/versta/translate/MainApplication.kt).
