# Versta Android decision records

Look up the decision for the area you are changing. Each record explains
the constraint, choice, trade-offs and evidence. See [technical debt](../technical-debt.md)
for concrete gaps between decisions and the code.

The initial series was recorded **2026-12-31** against `aaf01fd` on `develop`.
This is the recording date, not a claim about when an earlier choice was made.
**VADR-0001–0021** were confirmed by the maintainer. **VADR-0022–0037**
reconstruct existing practice from code, commits and project instructions;
their wording and rationale await review. Proposed records do not relax
existing requirements such as offline privacy. Each file is authoritative
for its current status.

## Application architecture

- [0001 · Wire dependencies explicitly](0001-manual-dependency-injection.md)
- [0003 · Use pragmatic ports and adapters](0003-ports-and-adapters.md)
- [0004 · Keep one Android application module](0004-single-module.md)
- [0005 · Scope ViewModels to their UI owners](0005-viewmodel-ownership.md)
- [0006 · Keep domain entities independent of Android](0006-domain-independence.md)
- [0009 · Expose ViewModel state as read-only StateFlow](0009-viewmodel-state.md)
- [0010 · Extract complex workflows from ViewModels](0010-workflow-orchestration.md)

## Storage, privacy and distribution

- [0007 · Own relational queries with SQLDelight](0007-sqldelight.md)
- [0008 · Separate user preferences from installed data](0008-preferences.md)
- [0022 · Keep inference and user content on the device](0022-offline-privacy.md)
- [0023 · Distribute model bundles separately from the app](0023-model-bundles.md)
- [0024 · Embed model catalogs at build time](0024-baked-catalogs.md)
- [0025 · Validate packaged catalogs strictly for release](0025-catalog-validation.md)
- [0028 · Separate schema upgrades from version-gated data migrations](0028-database-migrations.md)
- [0036 · Bound local diagnostics and require release opt-in](0036-local-diagnostics.md)
- [0037 · Isolate download requests and protect installation](0037-download-isolation.md)

## Translation, inference and native code

- [0002 · Use LeanMT with Firefox translation models](0002-leanmt.md)
- [0011 · Prefer MNN for general-purpose inference](0011-mnn.md)
- [0012 · Make CPU execution the inference baseline](0012-cpu-first.md)
- [0013 · Start in Kotlin and justify native work](0013-kotlin-first.md)
- [0014 · Allow specialized engines with demonstrated benefits](0014-specialized-engines.md)
- [0026 · Prefer direct translation and allow one pivot](0026-pivot-translation.md)
- [0027 · Omit a stop control for short text translations](0027-translation-cancellation.md)
- [0029 · Use one JNI bridge for native engines](0029-jni-bridge.md)
- [0030 · Protect native resources during concurrent calls and close](0030-native-lifetimes.md)
- [0031 · Pin third-party native dependencies as Git submodules](0031-native-submodules.md)
- [0032 · Composite the live overlay with its camera frame](0032-camera-compositing.md)
- [0033 · Isolate speech synthesis requests](0033-speech-requests.md)

## Interface

- [0015 · Build Versta's identity on Material 3 Expressive](0015-material-foundation.md)
- [0016 · Design for adaptive windows by default](0016-adaptive-layouts.md)
- [0017 · Extract reusable or independently meaningful components](0017-compose-components.md)

## Engineering and compatibility

- [0018 · Develop behavior test first](0018-test-driven-development.md)
- [0019 · Improve code directly affected by a change](0019-local-debt.md)
- [0020 · Prefer a small dependency set](0020-minimal-dependencies.md)
- [0021 · Preserve broad Android device support](0021-device-support.md)
- [0034 · Run tests in the smallest suitable environment](0034-test-environments.md)
- [0035 · Block new findings while tracking existing debt](0035-quality-gates.md)

## Reading legacy references

The original `ADR-0001` was not found in the repository history reviewed.
It is **not** `VADR-0001`. These links map surviving references, not the
entire earlier document:

| Legacy section | Evidence | Current record |
| --- | --- | --- |
| R0.1 | `1626b34` | [0024 · Incremental catalog fetch](0024-baked-catalogs.md) |
| R0.2 | `f234406` | [0028 · Migration boundaries](0028-database-migrations.md) |
| R1.5 | `d7843e7`, `TranslationEngineManager` | [0001 · Engine construction](0001-manual-dependency-injection.md) |
| R1.7 | `3ca467a`, `TranslationOrchestrator` | [0027 · Translation cancellation](0027-translation-cancellation.md) |

## Maintaining the log

1. For a durable choice that changes constraints across tasks, copy the
   [template](template.md), take the next unused four-digit number and link
   it in the appropriate section above. Keep routine style rules in the
   relevant `AGENTS.md`.
2. Record **status** (`Proposed`, `Accepted`, `Superseded`, `Deprecated`),
   **origin** (`New` or `Retrospective`) and **implementation** (`Pending`,
   `Partial`, `Implemented`) separately. For process decisions, implementation
   describes the adopted instructions, not proof of past compliance.
3. Cite a commit, test, source location or maintainer decision. Distinguish
   measured findings from recollections. If you cannot establish historical
   intent, say so. Use `git show <hash>` to inspect a cited change.
4. On acceptance, record the date and reconcile affected guidance. Update
   implementation status when evidence changes. To reverse an accepted
   decision, add a new record and link both directions rather than rewriting
   the original rationale. Deprecate a decision retired without replacement.
