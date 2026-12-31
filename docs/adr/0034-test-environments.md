# VADR-0034: Run tests in the smallest suitable environment

**Status:** Proposed · **Origin:** Retrospective · **Implementation:** Implemented

## Context

When JVM-safe tests lived only under `androidTest`, ordinary PR checks
never executed them. Requiring Android for pure logic and JNI-free engine
tests also slowed feedback.

## Decision

Use `app/src/test` for JVM-safe Kotlin behavior, `app/src/androidTest` for
Android, UI, driver and JNI integration, and `app/native/tests` for native
code that can run on a host. Exercise production logic and use fakes where
the external system is outside the behavior being tested.

## Consequences

The JVM and model-free native suites can run without an emulator. Device
tests remain necessary: the connected CI workflow currently selects
`LeanmtTest`, so its success does not establish that the full device suite
passed. Run affected instrumentation tests explicitly.

**Evidence:** `281af95`, `5c2cec2`, [CI](../../.github/workflows/ci.yml),
[connected tests](../../.github/workflows/connected-device-tests.yml),
[host build](../../app/native/tests/CMakeLists.txt).
