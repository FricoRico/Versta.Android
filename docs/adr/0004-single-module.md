# VADR-0004: Keep one Android application module

**Status:** Accepted · **Origin:** Retrospective · **Implementation:** Implemented

## Context

The app ships as one product. Separate Gradle modules would require more
plugin configuration, dependency declarations and decisions about public APIs.
The maintainer prefers the simpler build.

## Decision

Keep application code in `:app`. Express the [architecture](0003-ports-and-adapters.md)
through packages. Native CMake targets and ABI variants do not require
separate Android modules.

## Consequences

Features can share code with little build overhead, but Gradle cannot stop
cross-package dependencies. Revisit when build measurements, independent
reuse or recurring boundary violations justify a specific module split.

**Evidence:** [Gradle settings](../../settings.gradle.kts), [app build](../../app/build.gradle.kts).
