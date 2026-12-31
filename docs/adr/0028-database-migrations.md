# VADR-0028: Separate schema upgrades from version-gated data migrations

**Status:** Proposed · **Origin:** Retrospective · **Implementation:** Implemented

## Context

Rerunning schema SQL on cold start and swallowing exceptions hid failed
data transforms. Opening the driver also advances the database version,
so reading that version afterwards loses the upgrade starting point.

## Decision

Read the stored version before first driver access. Let SQLDelight apply
the `.sqm` chain. Register Kotlin transforms in `DatabaseContainer` against
their `afterVersion` boundary and run those crossed by the upgrade. Skip
historical transforms on a fresh install. Log and propagate failures.

## Consequences

Normal restarts skip completed upgrades. Schema changes and file operations
do not form one atomic transaction. A transform cannot recover rows already
dropped by SQL; plan data retention before destructive changes. Test old
snapshots, fresh creation, repeat opens and failure paths. Add corrective
migrations rather than rewriting shipped history.

**Evidence:** `f234406` (legacy ADR-0001 R0.2), `4a8852f`,
[DatabaseContainer](../../app/src/main/java/app/versta/translate/database/DatabaseContainer.kt),
[upgrade tests](../../app/src/androidTest/java/app/versta/translate/database/DatabaseContainerTest.kt).
