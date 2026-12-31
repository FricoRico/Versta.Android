# VADR-0035: Block new findings while tracking existing debt

**Status:** Proposed · **Origin:** Retrospective · **Implementation:** Implemented

## Context

Adding static analysis to an existing app uncovered findings unrelated to
individual changes. Fixing every legacy issue before enforcing checks would
delay protection for new code.

## Decision

Run ktlint for formatting, detekt for Kotlin analysis and Android lint for
platform issues. Track known detekt and Android lint findings in explicit
baselines. Fix new findings. Never regenerate a baseline to silence a failing
change.

## Consequences

Passing checks mean the configured gates passed, not that the app is free
of debt. Review baseline changes deliberately and remove resolved findings
as [affected code improves](0019-local-debt.md).

**Evidence:** `b4f55c6`, `f0ab380`, [CI checks](../../.github/workflows/ci.yml),
[detekt baseline](../../detekt-baseline.xml), [lint baseline](../../lint-baseline.xml).
