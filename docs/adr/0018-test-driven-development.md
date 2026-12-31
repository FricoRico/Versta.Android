# VADR-0018: Develop behavior test first

**Status:** Accepted · **Origin:** New · **Implementation:** Implemented

## Context

Adding tests only after implementation makes it hard to tell whether a test
can detect the original defect. A passing coverage threshold cannot answer
that question.

## Decision

Apply strict red–green–refactor to features, behavior changes and bug fixes.
Write a test for an observable outcome, run it and confirm the expected
failure before changing production behavior. For a bug, reproduce the defect.
Make the smallest change that passes, then refactor with the tests green.

## Consequences

Choose the [lowest suitable test environment](0034-test-environments.md).
Use fakes at external boundaries and exercise real production logic. Keep
tests with the behavior they protect. A failing build due to a missing SDK
does not demonstrate a regression. CI can verify passing tests; the author
must verify the initial failure.

**Evidence:** Maintainer decision for future changes; [testing instructions](../../AGENTS.md#testing).
