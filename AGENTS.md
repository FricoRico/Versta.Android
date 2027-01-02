# Versta.Android

This file describes the project's conventions. Read it before writing or
modifying code. More specific conventions live in the nested AGENTS.md files:

- `/app/AGENTS.md` — Kotlin app-layer conventions (architecture, naming, Kotlin style, storage, inference, UI).
- `/app/native/AGENTS.md` — C++/JNI bridge conventions.

Consult the relevant [architecture decisions](docs/adr/README.md) before
changing a subsystem. Follow accepted decisions even when implementation
is partial. Proposed records do not relax existing requirements. See
[technical debt](docs/technical-debt.md) for known gaps.

## Project identity

Versta is an offline-first translation app for Android. It translates text,
camera/OCR, speech, and text-to-speech entirely on-device.

- Everything must work fully offline after the required model files are downloaded. Never send user data off-device.
- Privacy-first: no telemetry, no analytics, no network calls except explicit user-triggered model downloads.
- Source-available under the Source First license. Attribution must be preserved.
- Android only. Kotlin is the primary language; native inference lives in C++ via JNI.

## Repo map

- `app/` — the single Android application module (Kotlin + Compose). See `/app/AGENTS.md`.
- `app/native/` — C++/JNI bridge library `app_versta_translate_bridge`. See `/app/native/AGENTS.md`.
- `app/native/jni/third_party/` — pinned submodules (leanmt, tinyasr, cld2, MNN, neon-sse) and the existing tracked opencv-mobile SDK. Never edit vendored code in place.
- `gradle/libs.versions.toml` — single source of truth for dependency versions (version catalog).
- The sibling repo `Versta.Models` (separate project) contains the Python tooling that exports/quantizes the model bundles consumed by this app. It is out of scope here.

## Architecture

Inspired by ports and adapters within a single module, keyed by package under
`app.versta.translate`:

- `core/entity` — pure domain models and value objects. No Android framework types, no ViewModel, no access to the composition root.
- `core/model` — ViewModels expose read-only `StateFlow` to the UI. Extract complex workflows into independently testable classes.
- `adapter/inbound` — driving adapters: WorkManager workers, notifications, Activity-registered helpers.
- `adapter/outbound` — driven adapters. Kotlin interfaces (the ports) are declared here together with their real and mock implementations.
- `bridge` — Kotlin wrappers over the native C++ library.
- `database` — SQLDelight `DatabaseContainer`, `.sq` schemas, manual migrations.
- `ui/component`, `ui/screen`, `ui/theme` — Compose Material 3 Expressive UI.
- `utils` — extension functions only.

Dependency direction: `ui` → `core/model` → outbound ports. Implementations use `bridge` and `database`. `adapter/inbound` may use `core` and the outbound ports. Keep `core/entity` independent of infrastructure and UI.

## Dependency injection

Manual, constructor-based. No Hilt/Koin.

- Composition root: `MainApplication.module : ApplicationModuleInterface`, a lazy-singleton `ApplicationModule` built in `MainApplication.onCreate`.
- Every repository/inference/tokenizer dependency is declared on `ApplicationModuleInterface` and wired by constructor.
- Share engines and repositories, not presentation state. Obtain ViewModels from their UI owner's store using `viewModelFactory { }` (see `MainActivity`'s license ViewModel). Existing application-held ViewModels are [migration debt](docs/adr/0005-viewmodel-ownership.md).
- Previews and isolated unit tests construct their dependencies by hand using `*Memory`/`*Mock` implementations.
- Prefer existing APIs and simple local solutions. Justify new dependencies by their benefit and maintenance cost.

## Testing

- [Strict TDD](docs/adr/0018-test-driven-development.md) for features, behavior changes and fixes: run a failing behavior test first, confirm why it fails, implement the minimum to pass, then refactor with green tests.
- Use `app/src/test` for JVM-safe Kotlin, `app/src/androidTest` for UI, platform, real-driver and JNI tests, and `app/native/tests` for native host tests. Mirror the package under test in Kotlin.
- Improve directly affected code; keep unrelated migrations separate ([VADR-0019](docs/adr/0019-local-debt.md)).
- Every new feature must ship with unit tests for its core logic. Tests assert behavior, not implementation details.
- Tests must exercise live production code only: when a class is removed or its behavior changes, remove or update its tests in the same change. No placeholder or template tests.
- Mocks must never perform real I/O or load native libraries.

## Build & verification

- Gradle Kotlin DSL (wrapper 9.5.0). Dependencies and versions come from `gradle/libs.versions.toml`. `androidx.compose.ui` `ui`/`ui-graphics` are pinned to `1.12.0-rc01` ahead of the BOM (for `MeshGradientPainter`); drop the pin once a BOM ships 1.12+.
- AGP 9.3.1, Kotlin 2.3.10, JDK 17 target, compile/target SDK 36, min SDK 28. The `check*AarMetadata` tasks are disabled because the Compose 1.12.0-rc01 AARs declare compileSdk 37 while the SDK channel tops out at 36; re-enable when compileSdk moves to 37.
- Native code is built via CMake (`app/native/jni/CMakeLists.txt`, C++17, NDK 28.1). See `/app/native/AGENTS.md`.
- TinyASR contributes a Rust static library built at native-build time by Cargo from the `dkaraush/tinyasr` submodule pinned at `c2e03f26442ab2e4b9e14c3919a85eede2f86d84`. The toolchain channel and Android targets are pinned in `app/native/rust-toolchain.toml` (Rust `1.101.0`); `app/native/jni/third_party/tinyasr.cmake` reads that channel and the workflows mirror it. TinyASR drives dictation and conversation, with Kotlin endpointing in `app/src/main/java/app/versta/translate/bridge/tinyasr/TinyAsrEngine.kt`.
- ABI product flavors: `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`.
- Useful commands (ABI-flavor scoped — replace `<Flavor>` with `X86`, `X86_64`, `Arm64-v8a`, or `Armeabi-v7a`):
  - `./gradlew :app:compile<Flavor>DebugKotlin` — fast Kotlin compile check.
  - `./gradlew :app:assemble<Flavor>Debug` — full debug build including the native library.
  - `./gradlew :app:lint<Flavor>Debug` — Android lint.
  - `./gradlew :app:test<Flavor>DebugUnitTest` — JVM tests; CI uses `Arm64-v8a`.
  - `./gradlew :app:connected<Flavor>DebugAndroidTest` — instrumentation tests (matching device/emulator required).
- Quality gates (also enforced by `.github/workflows/ci.yml` on every push to `develop`/`main` and on every pull request):
  - `./gradlew :app:ktlintCheck` — formatting (ktlint 1.8.0, rules in `.editorconfig`). Auto-fix with `./gradlew :app:ktlintFormat`.
  - `./gradlew :app:detekt` — static analysis (config `detekt.yml`; pre-existing findings pinned in `detekt-baseline.xml`, new findings fail).
  - `./gradlew :app:lintArm64-v8aDebug` — Android lint (config `lint.xml`; pre-existing findings pinned in `lint-baseline.xml`, new findings fail).
  - Baseline refresh is an explicit act only: `./gradlew :app:detektBaseline` / `./gradlew :app:updateLintBaseline`. Never rebaseline to hide new debt.
- `keystore.properties` (gitignored) provides release signing credentials; `keystore.properties.example` documents the keys. When the file is absent, release signing is skipped so fresh clones and CI can run every Gradle task; debug builds sign with the debug keystore. Never commit secrets.
- Local toolchain paths on this machine (not on PATH in sandboxed shells): JDK `~/.local/lib/jdk17`, adb `~/Android/Sdk/platform-tools`, Cargo/rustup `~/.cargo/bin`.
- The `getRemoteData` Gradle task fetches the model-metadata JSON files into `app/src/main/res/raw/` and runs as a `preBuild` dependency. It needs network access on the first build per checkout (the JSONs are gitignored); once the files exist, the task's declared outputs + `onlyIf` skip it, so subsequent builds are incremental and fully offline.
- Emulator loop for visual checks: AVD `Medium_Phone_API_36.1` (x86_64), launched windowed — `-no-window` segfaults during virtual-scene init on this host. Steps: `assembleX86_64Debug` → `adb install -r` → `am force-stop` → `am start -n app.versta.translate/.MainActivity`. Theme flip without UI: `adb shell cmd uimode night yes|no`.
- The emulator's `/data` (5.8G) trips the package manager's ~10% low-storage threshold quickly; if installs fail with `INSTALL_FAILED_INSUFFICIENT_STORAGE`, free space or cold-boot first.

## Documentation

- Propose durable architectural changes with the [ADR template](docs/adr/template.md) and update the index. Supersede accepted decisions with linked records; retain their original rationale. Update implementation status as migrations land.
- Keep `README.md` current. Update it in the same commit as any change to the app's description, features, roadmap, language models, build, or license.

## Git conventions

- Commit summaries are sentence-case and imperative, capitalized, with no trailing period. Examples: `Implementing LeanMT instead of OpusMT for Firefox models`, `Adding back feedback sections`.
- Keep commits small and focused; squash feature work before merge.
- Never commit build artifacts, `.cxx`, keystores, or generated model JSON.
- Third-party native code arrives exclusively through git submodules under `app/native/jni/third_party/` — never vendor it by copying files in.
