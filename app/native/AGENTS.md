# Native Bridge Conventions

This file describes conventions for the C++/JNI bridge library
`app_versta_translate_bridge` under `app/native/`. It complements the root
`/AGENTS.md`; read both before writing or modifying native code.
Consult the [native decisions](../../docs/adr/README.md#translation-inference-and-native-code).
Keep application logic in Kotlin. Prefer CPU inference and justify an accelerated backend or a specialized engine with measurements.

## Layout

- `app/native/jni/CMakeLists.txt` — top-level build. Adds `src` and `third_party`, defines the shared library, include dirs, and links the vendored libs.
- `app/native/jni/src/*.cc` — one JNI binding file per native component (`whisper.cc`, `tinyasr.cc`, `leanmt.cc`, `language_detect.cc`, `vocabulary.cc`, `supertonic.cc`). The Supertonic 3 TTS engine itself is the JNI-free `supertonic_engine.{h,cc}`, so the host tests can build it without a JVM. The OCR pipeline is split across `engine.cc` (JNI entry points, model/session wiring, orchestration) and per-stage translation units `detect.cc` (DB text detection), `dewarp.cc` (baseline-profile dewarp), `recognize.cc` (CTC decode, script routing), `glyphmatte.cc` (style matte, fg color from the F channel, bg = paper sampled from strip pixels masked by the matte), `erase.cc` (text erasure + background field fill, erased-strip patches), `homography.cc` (DLT/affine/similarity fits + 3x3 math), `anchor.cc` (FAST-9, oriented BRIEF-256, PROSAC RANSAC, homography EKF), `blocks.cc` (paragraph-block union-find grouping), and `track.cc` (anchor acquire/relocalize/KLT coarse tracking for the live preview).
- `app/native/jni/src/include/` — shared headers (`Log.h`, `config.h`, `ocr_pipeline.h` with the OCR `Engine` state shared by the stage units, `tinyjson.h` for `tts.json`/voice-style parsing).
- `app/native/jni/third_party/` — pinned submodules and the existing tracked opencv-mobile SDK. Per-ABI SIMD flags live here where `ANDROID_ABI` is reliable. `tinyasr.cmake` owns the Rust target mapping and the build-time Cargo invocation (`tinyasr_build.cmake`); it is never part of the host test build.
- `app/native/tests/` — host-side (no device, no JVM) tests for the Supertonic 3 engine, run by the CI `native-tests` job: `cmake -S app/native/tests -B build/native-tests && cmake --build build/native-tests && ./build/native-tests/supertonic_test`. Model-dependent tiers run only when `SUPERTONIC_TEST_MODELS` points at an extracted bundle.

## JNI binding shape

- Native methods are declared on Kotlin bridge classes as instance `private external fun`s (never `@JvmStatic` companion statics); the class wraps them with public guarded methods. See `bridge/whisper/Whisper.kt` for the canonical Kotlin shape.
- The JNI symbol for a method is `Java_app_versta_translate_bridge_<package>_<Class>_<method>`. Keep the JNI name in sync with the Kotlin class (`bridge.whisper.WhisperModel` → `Java_app_versta_translate_bridge_whisper_WhisperModel_create`).
- JNI entry points are declared inside `extern "C" { }` blocks. Export with `JNIEXPORT` / `JNICALL`, first two parameters always `JNIEnv *env, jobject` (or `jclass` for statics).
- Convert strings with the local `jstr(JNIEnv*, jstring)` helper; release all `GetStringUTFChars`/`GetStringUTFRegion` buffers and local references before returning.
- Do not throw across the JNI boundary. Return `0`/`nullptr`/`0L` to signal failure; the Kotlin side decides how to surface it.

## Opaque handle pattern

- One native struct per component (`WhisperModelHandle`, etc.). Kotlin holds a `Long` handle; the native side packs all state into the struct.
- Use a synchronized registry keyed by monotonically increasing `jlong` handles; `0` is invalid. Use `unique_ptr` when teardown is serialized with use, or retain a `shared_ptr` during calls that may overlap close.
- `create` registers the instance. `destroy`/`close` removes the handle; release the instance only after its last in-flight call finishes.
- Guard every entry point with a null/bounds check on the handle; a destroyed or unknown handle must be handled gracefully, not dereferenced.

## Ownership & threading

- Native calls are blocking. The Kotlin side must invoke them from a background coroutine dispatcher, never the main thread; there is no async native API.
- Protect shared native state with `std::mutex` (see the process-loop mutex in `whisper.cc`). The JNI calls from multiple threads — one lock per critical section, not one global lock.
- The model file handle outlives the recognizer/session; the session must not outlive the model (Kotlin `teardownSession` mirrors this ordering).
- Memory maps (mmap) are used for model files; document the lifetime contract between model, recognizer, and the byte buffer in the owning class.

## C++ style & build

- C++17 (`CMAKE_CXX_STANDARD 17`). Use `//` or `/* */` comments for non-obvious design decisions; keep them with the component's design notes at the top of the file.
- Prefer single-word names for locals and parameters when the word is unambiguous in context (`tokens` not `token_ids`). Multi-word names are fine where a single word would be ambiguous or where the name is part of the public JNI surface.
- Release build only: `-O3 -DNDEBUG`. For `arm64-v8a` add `-march=armv8.2-a+dotprod+fp16`.
- Keep the 16 KB ELF page-size link flag (`-Wl,-z,max-page-size=16384`).
- Log through the shared `Log.h` helper; never `printf` into production.
- Standard library and vendored APIs only — no new third-party C++ code checked in directly.

## MNN

- MNN is the inference runtime for both OCR and Supertonic 3 TTS. `third_party/mnn.cmake` is the **single owner** of every MNN option: static build linked into the one bridge `.so`, CPU-only, converter/tools/protobuf/train OFF, `MNN_ARM82` on arm64, `MNN_USE_SSE=OFF` on 32-bit x86 (its SSE path emits 64-bit AVX objects that fail the elf_i386 link). The host test build includes the same file. Never add a second `add_subdirectory(mnn)` or MNN option block anywhere else.
- PR CI assembles one ABI; when touching MNN options, build every ABI flavour locally (`assembleX86Debug` is the one that catches the SSE link failure).

## Supertonic 3 TTS engine (MNN)

- Four stages per sentence chunk, all in C++ (one JNI call per chunk): `duration_predictor` → `text_encoder` → `vector_estimator` × steps (default 5) → `vocoder`, PCM f32 at the `tts.json` sample rate (44.1 kHz).
- Lifetime: construct → `load` → (`setStyle`/`synthesize`)* → `close`. `load` on a live handle frees the previous engine, which drops the bound voice style; the Kotlin adapter (`Supertonic3Inference`) re-binds the selected style after every load. `synthesize` without a bound style fails.
- Contexts live behind `shared_ptr` in the handle map with a short map lock and a per-context mutex, so `close()` during an in-flight call is safe (the last reference frees the engine). Nothing crosses JNI as an exception; failures return `false`/`null`.
- Latent noise comes from a seeded `std::mt19937` so a fixed binary + seed + threads is bit-identical — the golden-audio hash gate depends on it. `synthesizeWithLatent` injects a caller latent for reference-vector comparison.
- Token ids < 0 wrap as `id + vocab_size` (ONNX Gather semantics, matching the reference); ids ≥ vocab clamp; input over `kMaxTokens` (1000, the exported `vector_estimator`'s limit) truncates with a warning.

## OCR pipeline (MNN)

- Detection strides must be probed on a throwaway interpreter — never on the live session.
- The `OcrEngine` registry is the exception to the unique_ptr handle map: entries are `shared_ptr` behind a registry mutex. The GL loop ticks and the acquire worker analyzes while bundle swaps call `close()` from a coroutine, so an erased handle keeps its `Engine` alive until the in-flight call returns (deferred destruction on the last ref's thread, never mid-call).
- Never cache MNN `Tensor*` across `resizeSession`; refetch session input/output inside every run. Never `assign(t.shape().begin(), t.shape().end())` — MNN `shape()` returns a fresh vector per call and the double-temporary iterator pair corrupts. Copy the whole `shape()` result instead.
- PP-OCR CTC has blank at class 0; dictionary index is `argmax - 1` and blank-separated repeated characters survive the collapse.
- PP-OCR's DB detector outputs its *kernel* — the x-height core of a line, not the full glyph band. Strips must dewarp the band p05–p95 spine spread inflated ×2.4 with a descender slice below the baseline (see `dewarpContour`), or the recognizer sees 12px glyph-core slivers and hallucinates case-confused text. Bands/strips are dewarped once per box per pass and shared by duel/routing/recognize/matte (`DewarpedStrip` cache built in `runFullPipeline`).
- Multi-output MNN models: fetch outputs by name, never by "largest float tensor" (that heuristic in `Model::run` exists for the single-useful-output det/rec models; it once silently picked a colour head over the matte). The glyph-matte model emits four named tensors: `matte` (alpha), `weight` (stroke boldness), `foreground` (ink RGB), `background` (paper RGB), each `[1,C,48,W]`.
- The glyph-matte model's `background` head is a *prediction*, never paint it. Paper comes from the strip's own pixels clear of the matte (p75 of the eroded paper mask); foreground comes from `foreground` α²-weighted over the matte's stroke core, guarded against the measured ink's polarity (white-on-dark reads bright — swap to the measurement when the sign flips). `foreground`/`background` together drive the closed-form alpha kill-switch that pulls matte texels back off paper.
- No `measure_line` recentring onto the matte's x-height interval: our renderer centres the baseline in the render band, and the matte band excludes the descender allowance the inflate already bakes in — recentring offsets text ~half a band off its own paper.
- Docaligner outputs regressed `[1,8]` TL/TR/BR/BL corners (not heatmaps); auto-scale by 256 when values look normalized.
- Erasure strips cover the *render* quad (tight band + unclip/border) plus reference pads (0.15w / 0.75h, min 4/8 px), not the raw oriented box — the latter is the kernel band and leaves glyph tops/bottoms unerased. The tall vertical pad deliberately overlaps neighbouring lines; the strip mask samples the frame-space union of ALL lines' ink (`unionMask`), so a neighbour's glyphs inside the pad are erased here too and never peek out — do not shrink the pad "to avoid touching the neighbour", the union makes the overlap safe by construction. Erased strip pixels cross JNI only on the acquire that built them (epoch check); tracked frames re-pose corners only and the Kotlin `OcrStripStore` reuses the cached bitmap — frame-level reset once, not per block.
- The union ink mask binds to frame space by a PER-PIXEL walk of each band region (`projectMaskIntoUnion`, reference `project_box_ink`), never `warpAffine`: the Matx23f affine warp path silently sampled empty/uncorrelated coordinates in this pipeline (coverage 0% with ink visibly present). The same failure hit strip RGB sampling — it is likewise an explicit per-pixel loop (clamped bilinear taps = border-replicate), so NO `warpAffine` remains anywhere in the erase path. Mask sampling out of the union is also the explicit per-pixel loop with nearest center-pixel mapping, and out-of-frame strip pixels are *masked* (field-filled), never border-replicated. Field-measured coverage sanity is ≈30–40% of strip px on dense scenes, glyph-shaped, never flat walls.
- Strip bitmap bytes are packed **memory-order R,G,B,A** — device-probed on emulator + phone: packing the "canonical" little-endian-ARGB order (B,G,R,A) renders all strip content R/B-swapped (brown desk shows as blue, blue emblem as brown). Bytes are **premultiplied** (RGB × A/255 at pack): Canvas composites Bitmaps premultiplied, and straight-alpha feather rims add full-strength RGB at A≈0 — a white halo around every strip.
- Every strip mask (union-sampled or matte-less distance) passes the **graphics kill-switch before the rim dilate**: a masked pixel whose scene colour is far from BOTH the line's paper and ink AND saturated (max-min channel spread) is artwork, not typography — the matte fires on crisp illustration strokes (emblem guilloche, plaques) exactly like on glyphs, and without the switch saturated artwork gets wiped to the paper median. Dropped pixels stay visible in the composite and are field-eligible, so glyphs printed ON artwork fill artwork-coloured locally. Killing before the dilate keeps antialiased glyph rims on artwork covered: the dilate regrows only from surviving glyph cores.
- opencv-mobile links only `core`, `imgproc`, `video` — no `calib3d` (no `findHomography`/`estimateAffine2D`/`RANSAC`) and no `imgcodecs`. All fitter/RANSAC geometry lives in `homography.cc`; KLT uses `cv::calcOpticalFlowPyrLK` (video module) with a manual forward-backward consistency check.
- Relocalize matches GUIDED (reference `match_descriptors_guided`): anchor keypoints project through the `hView` prior, frame candidates limited to a 30 px disk, windowed Lowe 0.85, exactly-one-candidate windows fall back to an absolute 60-bit Hamming gate; brute Lowe fallback only fires under 75 guided matches (prior went stale).
- The relocalize path runs on a DEDICATED WORKER THREAD (reference TrackerCompute): single pending slot, drop-if-busy, epoch-keyed (anchor swaps invalidate in-flight work), owning the correction-side filter state (homography EKF, inlier-EMA freeze gate, sanity gates). The presenter (JNI) thread per locked tick: apply the newest correction — snap, or WEAVE with the KLT motion since the frame the worker consumed via the 16-entry pose ring (`poseRing` on the anchor) — then coarse KLT, ring push, re-dispatch. The coarse pose is emitted RAW (never filtered): filtering lives exclusively on the correction path, and the weave absorbs its one-frame lag.
- Suspicious-fit freeze (inlier EMA drop 0.3 vs EMA ≥ 60, budget 3) and rejected fits travel as typed `RelocResult`s; only the presenter counts failures toward Lost (3 consecutive) or touches KLT state — frozen frames touch neither seeds nor prevGray, keeping them consistent with each other.
- Dropped anchors go into a 3-entry LRU (`_anchorCache`) with their features AND canonical overlay lines (erase strips ride along via shared_ptr); while anchorless, each analyze tick brute-matches the cache first (reference `try_cached_anchors`) so a returning scene re-locks in ~one tick with no stillness wait. Re-lock skips the delta gate (the scene legitimately moved while unlocked); the cache dies with the engine instance (engines are never reused across bundle swaps).
- A successful re-lock RESTORES strips the Kotlin patch store has long overwritten: rebadge the restored lines' `erase->epoch` into the fresh `_eraseEpoch` AND mark the frame strip-fresh, or the overlay renders text with no erased background for the anchor's whole life (rotation away-and-back is the everyday trigger).
- The canonical block snap (`snapBlockTightRects`) shares ONLY reading angle + perpendicular stack alignment (each line keeps its own along-axis position — centering short lines sideways ghosts their start ink) — never width: own widths keep erase envelopes per-line-sized (a union width slabs narrow lines) and keep the legal perspective foreshortening of far lines on an oblique page (the reference's width union is only valid in its rectified surface space, not in our camera-frame canonical space).

## TinyASR (Rust)

- Source: `github.com/dkaraush/tinyasr`, submodule pinned at `c2e03f26442ab2e4b9e14c3919a85eede2f86d84`. It is linked but **not used for dictation**; Whisper still drives speech recognition.
- Build: `third_party/tinyasr.cmake` maps `ANDROID_ABI` to the Rust triple (`armeabi-v7a` is `thumbv7neon-linux-androideabi` with the NDK `armv7a-linux-androideabi` triple) and runs `tinyasr_build.cmake` from an always-run target, so no source change is missed. The crate's own `Cargo.toml` declares `crate-type = ["rlib", "staticlib"]`, the `c-api` feature, and zero dependencies; the build resolves `--offline` from that empty dependency set. Cargo writes a generated, upstream-ignored `Cargo.lock` into the submodule working tree, but no lock is ever added to the submodule or the repository.
- Toolchain: Rust `1.101.0` via rustup, channel and Android targets pinned once in `app/native/rust-toolchain.toml`; `tinyasr.cmake` reads that channel. Workflows install it plus `aarch64-linux-android` (ci assemble), `x86_64-linux-android` (connected tests), and all four Android targets (release beta). A missing toolchain/target fails the native build with a clear message; it never downloads, skips or stubs.
- Configure-time lookup: Cargo is resolved in `tinyasr.cmake` (with a `~/.cargo/bin` hint) and its version checked against the pin at CMake configure time, from `app/native` so `rust-toolchain.toml` applies. `tinyasr_build.cmake` only invokes the already-verified Cargo.
- API: `include/tinyasr.h`. One language per recognition; the Kotlin bridge's `load` uses the pack's first declared language unless an explicit code is passed. The file pass (`tinyasr_file_*`) is used for clips; Silero VAD is parsed from the `.onnx` file by TinyASR itself, with no ONNX Runtime.
- Licence: Apache-2.0 (`third_party/tinyasr/LICENSE`). The README in that submodule also records the MIT-licensed Silero VAD and the model-data attribution. Keep both files intact.
- JNI: `src/tinyasr.cc` owns the `shared_ptr` handle map, per-context mutex and the `0`-invalid contract; nothing throws across the boundary.

## Vendored libraries

- Add native dependencies as Git submodules. Never edit vendored source in place; patch by forking/replacing the submodule, or by wrapping in `src/`.
- On clone, initialize submodules with `git submodule update --init --recursive`.
- Per-ABI optimization flags go in the submodule's own `CMakeLists.txt`, not in Gradle flavor arguments (AGP 9 leaks flavor arguments between ABI flavors). For the Rust staticlib the mapping lives in `third_party/tinyasr.cmake`, which compiles TinyASR with the same per-ABI baseline as the bridge: `+dotprod,+fp16` on arm64, `+avx2,+fma,+f16c` on x86_64, and baseline flags on armeabi-v7a and x86.
