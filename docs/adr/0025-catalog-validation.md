# VADR-0025: Validate packaged catalogs strictly for release

**Status:** Proposed · **Origin:** Retrospective · **Implementation:** Implemented

## Context

Malformed catalog data left the language picker empty. Rejecting every
unknown enum in every build also made unrelated pull requests depend on
when the registry published a new architecture, type or gender.

## Decision

Fail all builds on broken decode structure. Allow enum membership drift
with a warning during ordinary development. Require strict validation,
including enum membership, on release assembly, bundling and publication.

## Consequences

An ordinary debug build can pass before a registry transition is complete.
A release must support all entries in its packaged snapshot. Exercise both
outcomes with fixtures so registry timing cannot mask a broken gate.

**Evidence:** `d301963`, `d50f474`,
[catalog validators](../../app/build.gradle.kts), [CI fixtures](../../app/catalog-gate-fixtures),
[release procedure](../../RELEASE.md).
