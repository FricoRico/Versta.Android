# VADR-0036: Bound local diagnostics and require release opt-in

**Status:** Proposed · **Origin:** Retrospective · **Implementation:** Implemented

## Context

Unconditional file logging grew without bound. Reporting a failed write
through the same logging tree could recurse on a full disk. Production
troubleshooting must also respect [offline privacy](0022-offline-privacy.md).

## Decision

Allow file diagnostics in debug builds. In release builds enable them
only while the user opts in. Keep logs local, exclude user content and
provide deliberate export and clear actions. Rotate one bounded backup;
disable a failed writer without logging recursively through it.

## Consequences

The current rotation threshold is 1 MiB per file. Older entries expire,
and release incidents before opt-in may have no file trace. Disabling
logging stops future writes; clearing removes stored generations.

**Evidence:** `7afb1af`, `cb81604`,
[file logger](../../app/src/main/java/app/versta/translate/utils/FileLoggingTree.kt),
[policy and rotation tests](../../app/src/test/java/app/versta/translate/utils/FileLoggingTreeTest.kt).
