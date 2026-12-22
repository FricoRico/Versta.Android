# Release & beta checklist

Owner: QA & release engineering. This is the boring path from `develop` to a
Play testing track. If a step needs judgement, stop and ask.

## Prerequisites

One-time wiring (GCP Workload Identity Federation, Play Console invite,
repo variables/secrets) lives on the NEU-7 issue as the
`play-ci-setup-runbook` document — one-time setup is deliberately not kept
in this repo. Until it's done, every `Release (beta)` run fails fast at the
`preflight` job with a pointer there. Auth is keyless by design: no
service-account JSON key exists anywhere (the GCP org policy
`iam.disableServiceAccountKeyCreation` blocks them, and nothing weaker
should be minted).

## Quality gates (agreed, do not widen mid-flight)

| Gate | Threshold | Where |
|---|---|---|
| CI on the commit | `static-analysis`, `android-lint`, `assemble` all green | Actions → CI |
| Smoke pass on the exact AAB | all steps in *Smoke pass* below | manual until NEU-8 automates it |
| Crash-free sessions | ≥ 99.5 % per cohort before promoting further | Play Console → Android vitals |
| ANR rate | < 0.5 % daily sessions | Android vitals |
| Version | `versionCode` > every code already in Play; `versionName` carries `-beta.N` | `app/build.gradle.kts` (GPP auto-resolves conflicts) |

Promotion rule: a cohort may only be promoted (internal → closed → open →
staged %) after it has held the crash-free + ANR gates for **7 days**.
Regression on any gate = halt rollout in Play Console, file an issue, triage.

## Baked catalog gate (live registry content vs. app builds)

`validateBakedCatalogs` runs on every build via `preBuild` and checks catalogs
fetched at build time — **live registry state**, not repo content — so
strictness is split by lane (NEU-177):

- **PR/debug/local lanes are tolerant.** Decode-contract breakage
  (unparseable JSON, empty body, missing required fields, mistyped fields,
  empty roots/groups) fails the build in every lane. *Enum-membership drift* —
  the registry advertising an architecture/gender/type entry the branch does
  not know yet, e.g. while a registry transition is mid-flight — demotes to a
  build-log warning (`catalog gate WARNING`). Same commit, same PR-lane
  verdict, independent of publish timing.
- **The release lane is strict.** Every Release assemble/bundle/publish task —
  including `publishUniversalReleaseBundle`, the beta dispatch path — runs
  `validateBakedCatalogsStrict` and fails on drift too. The shipped artifact
  must decode cleanly against the live registry at publish time.

**Ordering rule for catalog/registry transitions:** app-side support for a new
enum entry must reach `develop` *before* any Release build runs against a
registry that advertises the entry. If the strict gate fails on unknown enum
entries at publish time, the registry is ahead of the app — halt the release,
land the app-side support, then re-run. PR lanes stay green through the entire
transition; only the release decision is gated.

**Testing the gate hermetically:** `app/catalog-gate-fixtures/` mirrors the
registry layout and deliberately carries an unknown TTS architecture.
`-Pmodels.catalog.override=<dir-or-url>` points the fetch at it (relative dirs
resolve against the repo root); the `catalog-gate` CI job re-runs both lanes
against it on every commit. The fetched JSONs cache in `app/src/main/res/raw` —
delete that directory (or use a clean checkout) to force a re-fetch.

## Shipping a beta build (one click)

1. Confirm the develop HEAD commit is green on the CI workflow (all 3 gates).
2. Actions → **Release (beta)** → *Run workflow* → branch `develop` (or
   `main`; `preflight` rejects any other starting ref) → track `internal`
   (or `alpha`/`beta` per rollout phase) → optional release name.
3. `preflight` verifies secrets; `publish` builds the universal AAB and
   uploads via Gradle Play Publisher. The AAB is also attached to the run.
4. Success = release visible in Play Console under the chosen track.
   Upload failures (auth, size, version) come back here with owner + ETA —
   do not retry blindly.

## Nightly internal build

The nightly is active only once the default branch's
`.github/workflows/release-beta.yml` carries a `schedule` trigger (02:00 UTC;
GitHub may start it late). Until then it is dormant and only manual runs
happen. A scheduled run publishes the current `develop` HEAD to the `internal`
track, with release name `versionName` + short SHA. The workflow and
`tools/nightly-gate/check.sh` must be on the default branch before it can
fire; the gate always comes from that trusted revision, and no `develop` code
runs before approval. GitHub pauses schedules in public repositories after
60 days without activity.

The `publish` job decides first, before checking out `develop`:

- **Skip (green).** A `nightly-published-<full-sha>` record for the resolved
  SHA means it was already published: the run ends successfully without
  building. A recorded SHA stays skipped even if it becomes reachable again
  (A → B → A is skipped for A). Use the manual run to republish a recorded
  SHA.
- **Fail (no publish).** The newest `push` run of `ci.yml` on `develop` for
  exactly that SHA must have concluded `success`. Missing, pending, cancelled
  and failed all fail the run without publishing.
- **Publish.** Only then is that exact SHA checked out with recursive
  submodules, built, and published.

The record is a GitHub Actions artifact on the nightly run, named after the
full commit SHA, with 90-day retention. Nothing is committed. It is uploaded
immediately after the Play step, before the AAB upload, so an AAB upload
failure keeps the record and a re-run does not publish the same SHA again.
That no-republish guarantee on re-run holds only while `develop` HEAD is
unchanged; when HEAD moves, the new SHA is evaluated on its own.

Records expire after 90 days and are lost if the upload fails. Either case can
publish a commit once more, which is harmless on the internal track. Manual
`workflow_dispatch` runs keep their track choice (default `internal`) and
optional release name and neither read nor write the nightly record.

## Smoke pass (run on a device installed from the internal track)

Until NEU-8 puts this suite on an emulator in CI, run by hand on one
mid-range device (e.g. Pixel 6a):

- [ ] Cold install → onboarding completes, no permission traps
- [ ] Download one translation model on Wi‑Fi; progress + completion clean
- [ ] Airplane mode → text translation works (offline promise)
- [ ] Airplane mode → voice translation works (model present)
- [ ] Image translation basic pass (camera → overlay)
- [ ] Conversation screen opens, languages switch, no layout blowups
- [ ] Rotate / background / resume during an active translation
- [ ] No crash dialogs; logcat error burst check

## Crash triage loop (Android vitals as the sink)

- Sink: Play Console → *Android vitals → Crashes and ANRs*. Native C++
  crashes symbolicate because the AAB embeds `SYMBOL_TABLE` debug symbols
  (see `debugSymbolLevel` in `app/build.gradle.kts`). R8 is on for release
  builds, so stack traces are obfuscated; the mapping file is written to
  `app/build/outputs/mapping/universalRelease/mapping.txt` and GPP uploads it
  with the bundle.
- Deliberate choice: **no Firebase/Sentry SDK**. Android vitals is zero-code
  and matches the app's no-telemetry license stance. Revisit only with a
  founder decision and an opt-in switch.
- Cadence during beta: I check vitals daily; new crash clusters get an issue
  with repro + affected device/ABI within 24 h. Founder sees a weekly digest
  while a beta cohort is open.

## Rollback

1. Play Console → the track → *halt rollout* (internal/closed: remove the
   release). Immediate.
2. File an issue tagging the smoke/vitals signal that triggered it.
3. Previous good build stays installable; Play serves it to new testers once
   the bad release is pulled.
