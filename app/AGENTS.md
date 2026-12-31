# App Layer Conventions

This file describes conventions for the Kotlin Android application module
under `app/`. It complements the root `/AGENTS.md`; read both before writing
or modifying code here. See the [decision index](../docs/adr/README.md) for rationale.

## Package layout

All code lives under `app.versta.translate`. One file per top-level
declaration, named after it (companion objects and secondary types may live
in the same file when they are implementation details).

- `core/entity` — platform-independent domain values. Keep Android graphics, rendering, resource lookup and download scheduling at the boundaries. Existing exceptions are [migration debt](../docs/adr/0006-domain-independence.md).
- `core/model` — lifecycle-scoped ViewModels and independently testable workflow classes. Inject dependencies by constructor and expose UI state through read-only `StateFlow`.
- `adapter/inbound` — driving adapters: WorkManager `Worker`s, notification builders, Activity-registered helpers (`ModelFilePicker`, `TranslateBubble*`).
- `adapter/outbound` — driven adapters. Ports are Kotlin interfaces declared here; real and mock implementations sit beside them.
- `bridge` — Kotlin wrappers over the native `app_versta_translate_bridge` library, grouped by domain (`bridge/leanmt`, `bridge/whisper`, `bridge/tinyasr`, `bridge/speech`, `bridge/inference`, `bridge/tokenize`, `bridge/utils`).
- `database` — `DatabaseContainer`, SQLDelight schema (`database/sqldelight/*.sq`), manual migrations (`database/migrations/`).
- `ui/component`, `ui/screen`, `ui/theme` — Compose UI.
- `utils` — extension functions only. Never business logic.
- Top-level (`MainApplication.kt`, `MainActivity.kt`, `BubbleActivity.kt`) — composition root and entry points.

## Naming conventions

- **Ports** are bare interfaces: `DataRepository`, `TranslationInference`, `AudioPlayer`, `TextToSpeechTokenizer`, `ObjectCharacterRecognitionRepository`.
- **Implementations** carry the mechanism suffix:
  - `*DatabaseRepository` — SQLDelight-backed.
  - `*FileRepository` — raw-resource JSON-backed (model metadata).
  - `*DataStoreRepository` — DataStore Preferences-backed.
  - `*MemoryRepository` — in-memory mock for previews/tests.
  - `*MockInference`, `*MockTokenizer`, `AudioMockPlayer` — mock ports for previews/tests.
  - `*Inference`, `*Tokenizer`, `*PostProcessor`, `*Transliterator`, `*Player`, `*Capture`, `*Saver`, `*Extractor`, `*Validator` — real implementations of the corresponding port.
- Driver faking seams are capability-named interfaces (`TranslationEngine`, `SpeechRecognitionEngine`, `AudioCapture`) declared beside their implementation; they exist so drivers can be tested against fakes that never load native libraries.
- Defaults for a port are `internal const val DEFAULT_*` declared in the port's file (`TranslationPreferenceRepository.kt`).
- Entity-to-database mapping is done by private `mapXToY` functions inside the repository implementation.
- Logging tag: `companion object { private val TAG = ClassName::class.java.simpleName }`; log via `Timber.tag(TAG)`.
- Sealed class state: singular, meaningful names (`LoadingProgress.Idle/InProgress/Completed/Error`), never `Loading`/`Loaded`.

## Kotlin style

- Prefer `val`; only use `var` for `MutableStateFlow` backing fields or genuinely mutable state.
- `data class` for data containers, `sealed class` for restricted state hierarchies, `enum class` for closed value sets.
- Extension functions over static/util classes; they live in `utils/`.
- Coroutines and `Flow` for all asynchronous work; no callback APIs.
- Use null-safety idioms (`?.`, `?:`); avoid `!!`.
- Early returns to keep nesting shallow.
- KDoc on public interfaces, methods, and classes. Keep it concise; cover `@param` and `@return` only where they add information. Do not add comments that restate the code.
- Prefer single-word names for locals and parameters when the word is unambiguous in context (`tokens` not `tokenIds`, `path` not `filePath`). Multi-word names are fine where a single word would be ambiguous or where the name is part of a public API, a data class property, or maps to a DB column/JSON key.
- 4-space indentation; Kotlin official style (`kotlin.code.style=official`).

## Logging

- Timber only: `Timber.tag(TAG).v/d/i/w/e(...)`.
- Never use `android.util.Log` or `println`.
- Errors that cross a public boundary are logged with `Timber.tag(TAG).e(e, "message")`.

## State management

- ViewModel state: `private val _x = MutableStateFlow<T>(initial); val x = _x.asStateFlow()`.
- Expose derived UI state with `stateIn` and a meaningful initial value. Plain `Flow` is fine inside a pipeline or repository. Keep mutation private ([VADR-0009](../docs/adr/0009-viewmodel-state.md)).
- `CameraTranslationViewModel` still holds snapshot properties for the stills canvas. Move frame-sensitive work to the renderer when migrating; keep `liveFrameSink` synchronous so the [live overlay and camera frame stay together](../docs/adr/0032-camera-compositing.md).
- Keep presentation logic in ViewModels. Extract complex workflows as in `TranslationOrchestrator`.
- UI collects with `collectAsStateWithLifecycle()` (never `collectAsState()` unless there is no lifecycle).
- One-off events and dialog visibility are also modeled as state flows, not lambdas passed around.

## Storage

- **SQLDelight** for app data (language pairs, models, voices, OCR/speech models). Schema in `database/sqldelight/*.sq` with named queries; generate queries by convention. Database access goes through `DatabaseContainer`.
- SQLDelight applies `.sqm` schema migrations. Register accompanying version-gated Kotlin data transforms (`MigrationN` in `database/migrations/N.kt`) in `DatabaseContainer`. Never edit a shipped migration.
- **DataStore Preferences** (`Context.dataStore`) for user settings and preferences. Reads are `Flow`s with `DEFAULT_*` fallbacks; writes go through `edit { }`. Keys are `stringPreferencesKey`s in the repository's companion.
- Never use SharedPreferences.

## Inference

- Native C++/Rust via JNI (`bridge/`) for: translation (LeanMT), speech recognition (whisper.cpp, and the linked-but-unused TinyASR evaluation bridge), language detection (cld2), text-to-speech (Supertonic 3 on MNN), and OCR (PP-OCR models on MNN). See `/app/native/AGENTS.md`.
- No ONNX Runtime: all on-device inference is native (MNN, LeanMT, whisper.cpp, cld2, TinyASR). Models arrive pre-converted from Versta.Models; never add an ORT/TFLite runtime back for a new model, convert it to MNN instead. TinyASR reads its Silero VAD `.onnx` file with its own parser, not ONNX Runtime.
- TinyASR is built from the `dkaraush/tinyasr` Rust submodule pinned at `c2e03f26442ab2e4b9e14c3919a85eede2f86d84` with Rust `1.101.0` (channel and Android targets pinned in `app/native/rust-toolchain.toml`). It is linked into the bridge for evaluation only: dictation and conversation stay on Whisper until a follow-up switches them.
- Bridge classes own a native handle: private `external fun`s, guards against `handle == 0L`, `AutoCloseable`, and `System.loadLibrary("app_versta_translate_bridge")` in the companion. See `bridge/whisper/Whisper.kt` for the canonical shape.
- Blocking native calls run on a background dispatcher (`Dispatchers.Default`/`Dispatchers.IO`) from the calling coroutine; never call the native bridge on the main thread.
- Ports wrap bridge classes so the rest of the app depends on the port, not the JNI wrapper.

## UI (Compose, Material 3 Expressive)

- Screens are top-level `@Composable` functions that receive their ViewModels and `innerPadding` as parameters; registered in `ui/component/Router.kt` with Navigation3 `ListDetailSceneStrategy` panes.
- Design for compact and expanded windows from the start. Extract reusable or independently meaningful components into `ui/component`; keep simple screen-local composition together.
- Theming in `ui/theme`: `TranslateTheme`, custom color schemes (`ObsidianTheme`), `Spacing`/`Easing` composition locals consumed as `MaterialTheme.spacing` / `MaterialTheme.easing`, `Typography`.
- Every screen gets a `@Preview` composable wired with `*Memory`/`*Mock` implementations — no real drivers, no native libraries, no file I/O in previews.
- Use `Modifier`, `PaddingValues`, and `WindowInsets` for layout; prefer `MaterialTheme.spacing.*` over hard-coded `.dp` values.
- Strings via `stringResource(R.string.…)`; icons via `ImageVector.vectorResource(R.drawable.…)`. Never hard-code user-visible strings.
- Mark experimental APIs with `@OptIn(...)` at the composable or function scope, not at file scope.

## Testing

- Tests mirror the package of the class under test; one test file per class, named `XTest`.
- Pure JVM tests (no `android.*`/`androidx.*` runtime calls) live in `app/src/test` and run in the CI `test` job via `./gradlew :app:testArm64-v8aDebugUnitTest`.
- Tests that need an Android runtime live in `app/src/androidTest` and run via `./gradlew :app:connectedX86_64DebugAndroidTest` on a matching emulator (adjust the flavor for a device).
- Write unit-style tests against `*Memory`/`*Mock` implementations only — never real drivers, native libraries, file I/O, or the network.
- One behavior per test; assert observable outcomes, not implementation details.
- Every new feature ships with unit tests for its core logic.
- When production code is removed or its behavior changes, remove or update its tests in the same change.

## Don'ts

- No composition-root access from `core/entity` (no `MainApplication.module`, no `MainApplication.context`).
- No `android.util.Log` or `println` — Timber only.
- No SharedPreferences — DataStore or SQLDelight.
- No callbacks where coroutines/Flows exist.
- No `!!` where `?.`/`?:` works.
- Don't add new dependencies without updating `gradle/libs.versions.toml`.
- Don't write tests or previews against real drivers, native libraries, or the network.
- Don't keep tests that cover removed or unused code — delete them with the dead code.
- Don't keep template or placeholder tests (e.g. Android Studio `ExampleInstrumentedTest`).
