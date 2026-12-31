# VADR-0020: Prefer a small dependency set

**Status:** Accepted · **Origin:** New · **Implementation:** Implemented

## Context

Each library can add transitive dependencies, binary size, build work and
upgrade obligations. Native libraries multiply some costs across ABIs.
Reimplementing substantial library functionality also has a maintenance cost.

## Decision

Check Android APIs, Kotlin's standard library and existing dependencies first.
Prefer a simple local implementation for a small, well-understood need.
For a new library, explain the capability or measurable benefit and the
cost of supporting it. Centralize Gradle versions; [pin native sources](0031-native-submodules.md).

## Consequences

Review dependencies when a consumer disappears, particularly when removing
an inference pipeline. A purpose-built library can still be the smaller
maintenance commitment.

**Evidence:** [version catalog](../../gradle/libs.versions.toml), `e619b78`, `73e5cbe`.
