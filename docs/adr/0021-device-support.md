# VADR-0021: Preserve broad Android device support

**Status:** Accepted · **Origin:** Retrospective · **Implementation:** Implemented

## Context

Offline translation should remain useful on older and lower-powered devices.
New Android APIs and optimized native kernels can raise hardware requirements
even without changing the app's declared minimum SDK.

## Decision

Treat broad support as a product goal. At recording time the app targets a
minimum API of 28 and builds for `arm64-v8a`, `armeabi-v7a`, `x86` and
`x86_64`. Check affected ABIs and provide compatible fallbacks where practical.
Explain the trade-off before raising an API or instruction-set requirement
or removing an ABI.

## Consequences

This adds build and test work. A successful arm64 build does not establish
32-bit compatibility. Revisit the support matrix explicitly when platform
or toolchain requirements change.

**Evidence:** `dc716b7`, `5a5b1a3`,
[app flavors](../../app/build.gradle.kts), [native build](../../app/native/jni/CMakeLists.txt).
