# VADR-0031: Pin third-party native dependencies as Git submodules

**Status:** Proposed · **Origin:** Retrospective · **Implementation:** Partial

## Context

Copying third-party source into the app obscures upstream revisions and
makes local changes difficult to distinguish from upstream changes.
The SentencePiece migration is an early example of replacing a copied tree.

## Decision

Pin native dependencies under `app/native/jni/third_party` using Git
submodules. Keep build integration and wrappers in the parent repository.
Update a pin or use a maintained fork for source changes. Preserve licenses.

## Consequences

Builds need recursive checkout, but dependency changes have reviewable commit
identities. The existing `opencv-mobile/sdk` tree is tracked as ordinary
files, unlike the gitlinks for LeanMT, MNN and the other submodules. Treat
that packaging discrepancy as a separate migration.

**Evidence:** `2c6d898`, `aaf01fd`, [submodule manifest](../../.gitmodules),
[native dependencies](../../app/native/jni/third_party).
