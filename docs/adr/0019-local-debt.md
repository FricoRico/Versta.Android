# VADR-0019: Improve code directly affected by a change

**Status:** Accepted · **Origin:** New · **Implementation:** Implemented

## Context

Deferring every cleanup allows old patterns to spread. Broad rewrites in
feature changes make review and regression diagnosis harder.

## Decision

Address debt in the code path being changed when it supports the task:
remove dead branches, clarify ownership or bring the affected API into
line with accepted decisions. Split unrelated or cross-cutting migrations
into independently reviewable work.

## Consequences

The scope follows the behavior touched, not every warning in an opened file.
Protect existing behavior before refactoring and keep [quality gates](0035-quality-gates.md)
intact. Record a concrete follow-up when a wider fix is necessary.

**Evidence:** Maintainer decision for future changes; [debt tickets](../technical-debt.md).
